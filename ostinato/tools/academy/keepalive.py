#!/usr/bin/env python3
"""Keep a long academy run alive on one machine. Safe to run again at any time.

Each call, in order:
  1. Java: the configured JDK must exist (on Debian/Ubuntu it is installed with apt when missing).
  2. Paper: started if no server answers RCON; the world rules are set every time (idempotent). Skipped when the
     config says "server": "inprocess": the fleet then runs the vanilla 26.3 server in its own JVM, in lockstep,
     with the "arena" section's dir, rules and server.properties (see docs/fast-lane-design.md).
  3. Fleet: started if its control port does not answer (java -cp <classpath file>, no Gradle daemon).
  4. Academy: if no run is going and the master plan has unfinished cells, a new part is posted.

Resuming. The master plan is written one cell per stage (one format and one kit or matchup per stage), so every
cell of a part maps back to exactly one master stage through the part's `_stage` keys. A master stage is finished
once some part's matrix.jsonl lists its cell as "done". A new part gets the unfinished stages in master order, the
learner of the newest part (its tune/autotune.txt), the dataset tags of every earlier part for its train cells, and,
for an `@trained` eval with no train cell before it in the part, the newest gate.bin of an earlier part.

The RCON password is never written by this script: it is read from OSTINATO_RCON_PASSWORD or the first line of
~/.ostinato-center/rcon-password, and handed to the fleet through its environment only.

Usage: keepalive.py <config.json> [--status] [--no-start]
Prints one status line per check and, at the end, a short progress summary.
"""
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import time
import urllib.request


def log(msg):
    print(time.strftime("%H:%M:%S ") + msg, flush=True)


def password():
    p = os.environ.get("OSTINATO_RCON_PASSWORD")
    if p:
        return p
    with open(os.path.expanduser("~/.ostinato-center/rcon-password")) as f:
        return f.readline().strip()


# ------------------------------------------------------------------ RCON

def rcon(cmds, port, host="127.0.0.1", timeout=10):
    s = socket.create_connection((host, port), timeout=timeout)

    def send(rid, typ, body):
        b = body.encode() + b"\0\0"
        s.sendall(struct.pack("<iii", len(b) + 8, rid, typ) + b)

    def recvn(n):
        b = b""
        while len(b) < n:
            c = s.recv(n - len(b))
            if not c:
                raise EOFError("rcon closed")
            b += c
        return b

    def read():
        n = struct.unpack("<i", recvn(4))[0]
        d = recvn(n)
        return struct.unpack("<i", d[:4])[0], d[8:-2].decode(errors="replace")

    try:
        send(1, 3, password())
        if read()[0] == -1:
            raise RuntimeError("rcon auth failed")
        out = []
        for i, c in enumerate(cmds, 2):
            send(i, 2, c)
            out.append(read()[1])
        return out
    finally:
        s.close()


def rcon_up(port):
    try:
        rcon(["list"], port, timeout=3)
        return True
    except Exception:
        return False


# ------------------------------------------------------------------ HTTP

def http(port, path, body=None, timeout=10):
    url = "http://127.0.0.1:%d%s" % (port, path)
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method="GET" if body is None else "POST",
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode() or "{}")


def fleet_up(port):
    try:
        http(port, "/health", timeout=3)
        return True
    except Exception:
        return False


def wait(pred, secs, what):
    end = time.time() + secs
    while time.time() < end:
        if pred():
            return True
        time.sleep(3)
    log("timed out waiting for " + what)
    return False


# ------------------------------------------------------------------ pieces

def ensure_java(cfg):
    java = cfg["java"]
    if os.path.exists(java):
        return True
    log("java missing at %s: installing %s" % (java, cfg.get("javaPackage", "openjdk-25-jdk-headless")))
    if shutil.which("apt-get") is None:
        log("no apt-get: install Java 25 by hand")
        return False
    subprocess.run(["apt-get", "update", "-qq"], check=False)
    subprocess.run(["apt-get", "install", "-y", "-qq", cfg.get("javaPackage", "openjdk-25-jdk-headless")],
                   check=False, env=dict(os.environ, DEBIAN_FRONTEND="noninteractive"))
    return os.path.exists(java)


def ensure_paper(cfg, start=True):
    p = cfg["paper"]
    port = p["rconPort"]
    if not rcon_up(port):
        if not start:
            log("paper: down")
            return False
        log("paper: not answering on rcon %d, starting" % port)
        logf = open(os.path.join(p["dir"], "console.log"), "ab")
        subprocess.Popen([cfg["java"], "-Xms%s" % p.get("xms", "3G"), "-Xmx%s" % p.get("xmx", "4G"), "-XX:+UseG1GC",
                          "-XX:MaxGCPauseMillis=50", "-jar", p.get("jar", "paper.jar"), "--nogui"],
                         cwd=p["dir"], stdin=subprocess.DEVNULL, stdout=logf, stderr=subprocess.STDOUT,
                         start_new_session=True)
        if not wait(lambda: rcon_up(port), 240, "paper rcon"):
            return False
    rcon(p.get("rules", []), port)
    tick = rcon(["tick query"], port)[0].replace("\n", " ")
    log("paper: up; " + tick[tick.find("Average"):][:120])
    return True


def inprocess(cfg):
    """True when the fleet runs the vanilla server in its own JVM ("server": "inprocess"): no Paper, no RCON."""
    mode = cfg.get("server", "paper")
    if mode not in ("paper", "inprocess"):
        raise ValueError("server is paper or inprocess, not %r" % mode)
    return mode == "inprocess"


def fleet_command(cfg, cp, port):
    """The fleet's java command and the environment it needs on top of ours. In-process runs get no RCON password:
    the arena admin runs inside the fleet, so none exists."""
    f = cfg["fleet"]
    props = ["-D%s=%s" % (k, v) for k, v in f.get("props", {}).items()]
    args = ["--bots", str(f["bots"]), "--prefix", f.get("prefix", "G"), "--control-port", str(port), "--no-stdin",
            "--seconds", str(f.get("seconds", 86400)), "--tick-threads", str(f.get("tickThreads", 4)),
            "--stagger-ms", str(f.get("staggerMs", 200)), "--config-root", f["configRoot"]]
    env = {}
    if inprocess(cfg):
        a = cfg.get("arena", {})
        args += ["--server", "inprocess", "--arena-dir", a.get("dir", "arena-server")]
        for rule in a.get("rules", []):
            args += ["--arena-rule", rule]
        for k, v in a.get("properties", {}).items():
            args += ["--arena-prop", "%s=%s" % (k, v)]
    else:
        args += ["--host", "127.0.0.1", "--port", str(cfg["paper"]["serverPort"])]
        env["OSTINATO_RCON_PASSWORD"] = password()
    jvm = [cfg["java"], "-Xms1g", "-Xmx%s" % f["xmx"], "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=20",
           "-XX:+UseStringDeduplication", "-XX:MaxDirectMemorySize=512m", "-Dio.netty.allocator.numHeapArenas=2",
           "-Dio.netty.allocator.numDirectArenas=2", "-Dio.netty.allocator.maxOrder=9", "-Djava.awt.headless=true",
           "-Dostinato.runMode=headless", "-Dostinato.headless.chunkRadius=6", "--enable-native-access=ALL-UNNAMED"]
    return jvm + props + ["-cp", cp, "baritone.headless.HeadlessMultiLauncher"] + args, env


def connected(bots):
    """How many of the fleet's bots are on the server."""
    return sum(1 for b in bots if isinstance(b, dict) and b.get("connected"))


def stranded(bots, since, now, grace=60):
    """(restart?, new since): a fleet whose bots are all off the server (the server went down under them) is restarted
    once it has stayed so for `grace` seconds; `since` is when it was first seen so (None while some are on)."""
    if not bots or connected(bots) > 0:
        return False, None
    since = now if since is None else since
    return now - since >= grace, since


def ensure_fleet(cfg, start=True):
    f = cfg["fleet"]
    port = f["controlPort"]
    if fleet_up(port):
        b = http(port, "/bots")
        bots = b if isinstance(b, list) else b.get("bots", []) if isinstance(b, dict) else []
        log("fleet: up, %s bots, %d connected" % (len(bots), connected(bots)))
        # Paper OOM-killed and restarted at 06:06 on run 10: the fleet stayed up with every bot disconnected and the
        # academy ran 17 minutes of matches that all timed out. Seen so on two checks a minute apart: restart it.
        mark = os.path.join(os.path.dirname(f["log"]), "stranded-%d" % port)
        prev = float(open(mark).read()) if os.path.exists(mark) else None
        restart, since = stranded(bots, prev, time.time())
        if since is None:
            if os.path.exists(mark):
                os.remove(mark)
            return True
        if not restart or not start:
            open(mark, "w").write(str(since))
            log("fleet: every bot is off the server; restarting it if still so in a minute")
            return True
        os.remove(mark)
        log("fleet: every bot has been off the server since %s; restarting the fleet" % time.strftime("%H:%M:%S", time.localtime(since)))
        subprocess.run(["pkill", "-f", "control-port %d" % port])
        wait(lambda: not fleet_up(port), 60, "fleet to stop")
    if not start:
        log("fleet: down")
        return False
    cp_file = f["classpathFile"]
    if not os.path.exists(cp_file):
        log("fleet: no classpath file %s; build it first (see the run README)" % cp_file)
        return False
    cp = open(cp_file).read().strip()
    cmd, extra_env = fleet_command(cfg, cp, port)
    log("fleet: starting %d bots on control port %d" % (f["bots"], port))
    logf = open(f["log"], "ab")
    env = dict(os.environ)
    env.update(extra_env)
    subprocess.Popen(cmd, cwd=f["cwd"], stdin=subprocess.DEVNULL, stdout=logf, stderr=subprocess.STDOUT, env=env,
                     start_new_session=True)
    return wait(lambda: fleet_up(port), 300, "fleet control port")


# ------------------------------------------------------------------ plan

def read_jsonl(path):
    out = []
    if os.path.exists(path):
        for line in open(path):
            line = line.strip()
            if line:
                try:
                    out.append(json.loads(line))
                except ValueError:
                    pass
    return out


def parts(run):
    """The posted parts of the run, oldest first: [(runId, dir)]."""
    base = run["runId"]
    found = []
    for name in sorted(os.listdir(run["dir"])) if os.path.isdir(run["dir"]) else []:
        if name == base or name.startswith(base + "-p"):
            d = os.path.join(run["dir"], name)
            if os.path.exists(os.path.join(d, "plan.json")):
                n = 1 if name == base else int(name[len(base) + 2:])
                found.append((n, name, d))
    return [(name, d) for _, name, d in sorted(found)]


def done_stages(run):
    """Master stage index -> the part that finished it."""
    done = {}
    for name, d in parts(run):
        plan = json.load(open(os.path.join(d, "plan.json")))
        stages = plan["stages"]
        for row in read_jsonl(os.path.join(d, "matrix.jsonl")):
            if row.get("filler") or row.get("state") != "done":
                continue
            i = row.get("index")
            if i is not None and i < len(stages) and "_stage" in stages[i]:
                done.setdefault(stages[i]["_stage"], name)
    return done


def latest_tune(run):
    for name, d in reversed(parts(run)):
        f = os.path.join(d, "tune", "autotune.txt")
        if os.path.exists(f):
            return f
    return run.get("seedTune")


def latest_model(run):
    best = None
    for name, d in parts(run):
        for row in read_jsonl(os.path.join(d, "matrix.jsonl")):
            if row.get("mode") == "train" and row.get("state") == "done" and row.get("model"):
                if os.path.exists(row["model"]):
                    best = row["model"]
    return best


def next_part(run):
    master = json.load(open(run["masterPlan"]))
    stages = master["stages"]
    done = done_stages(run)
    left = [dict(s, _stage=i) for i, s in enumerate(stages) if i not in done]
    if not left:
        return None, len(done), len(stages)
    left, difficulty = difficulty_block(left, master.get("difficulty"))
    have = parts(run)
    n = len(have) + 1
    run_id = run["runId"] if n == 1 else "%s-p%d" % (run["runId"], n)
    earlier = [name for name, _ in have]
    model = latest_model(run)
    trained_before = False
    for s in left:
        if s.get("mode") == "train":
            args = list(s.get("args", []))
            for t in earlier + run.get("extraTags", []):
                args += ["--tag", t]
            s["args"] = args
            trained_before = True
        if s.get("mode") == "eval" and s.get("model") == "@trained" and not trained_before:
            if model is None:
                continue  # stays @trained: the cell fails and is retried after a train cell
            s["model"] = model
    plan = {k: v for k, v in master.items() if k != "stages"}
    plan["runId"] = run_id
    plan["dir"] = run["dir"]
    plan["stages"] = left
    if difficulty is not None:
        plan["difficulty"] = difficulty
    return plan, len(done), len(stages)


def difficulty_block(left, default=None):
    """The server difficulty is server-wide, so a part runs on one: the leading stages that share the first one's
    difficulty (a stage's "difficulty", else the master plan's). Returns (stages without the key, difficulty or None)."""
    first = left[0].get("difficulty", default)
    block = []
    for s in left:
        if s.get("difficulty", default) != first:
            break
        block.append({k: v for k, v in s.items() if k != "difficulty"})
    return block, first


def ensure_academy(cfg, start=True):
    run = cfg["run"]
    port = cfg["fleet"]["controlPort"]
    try:
        a = http(port, "/academy")
    except Exception as e:
        log("academy: no answer (%s)" % e)
        return
    try:
        bench = http(port, "/benchmark")
        if bench.get("phase") in ("running", "climbing", "refining", "starting"):
            log("academy: benchmark is running (%s); not starting a part" % bench.get("phase"))
            return
    except Exception:
        pass
    if a.get("running"):
        log("academy: running %s, cells %s/%s done, %s failed, fill %s cells / %s matches" % (
            a.get("runId"), a.get("cellsDone"), a.get("cellsTotal"), a.get("cellsFailed"), a.get("fillCells"),
            a.get("fillMatches")))
        return
    plan, ndone, ntotal = next_part(run)
    log("academy: idle; master plan %d/%d stages done" % (ndone, ntotal))
    if plan is None:
        log("RUN COMPLETE: every stage of %s is done" % run["runId"])
        return
    if not start:
        return
    tune = latest_tune(run)
    part_dir = os.path.join(run["dir"], plan["runId"])
    os.makedirs(os.path.join(part_dir, "tune"), exist_ok=True)
    dst = os.path.join(part_dir, "tune", "autotune.txt")
    if tune and os.path.exists(tune) and not os.path.exists(dst):
        shutil.copyfile(tune, dst)
        log("academy: learner seeded from " + tune)
    r = http(port, "/academy/start", plan, timeout=30)
    log("academy: started %s with %d stages: %s" % (plan["runId"], len(plan["stages"]), json.dumps(r)[:200]))


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    cfg = json.load(open(sys.argv[1]))
    start = "--no-start" not in sys.argv and "--status" not in sys.argv
    if not ensure_java(cfg):
        sys.exit(1)
    if inprocess(cfg):
        log("paper: not used (server: inprocess; the fleet runs the vanilla server itself)")
    elif not ensure_paper(cfg, start):
        sys.exit(1)
    if not ensure_fleet(cfg, start):
        sys.exit(1)
    if cfg.get("run"):
        ensure_academy(cfg, start)


if __name__ == "__main__":
    main()
