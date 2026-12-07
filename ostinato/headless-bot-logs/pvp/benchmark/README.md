# Machine benchmark and training shortcut: live checks

## smoke-1: the benchmark on Paper 26.3 (2026-12-07)

A second, small fleet was built from the benchmark commit and started next to the running 90-bot training fleet
(run `train-1v1-7-p2`). The benchmark ran on its own pads at x, z = -3000.

```
./gradlew --offline runHeadlessMulti -PmultiXmx=2g \
  -PmultiArgs="--bots 2 --prefix BM --host 127.0.0.1 --port 25566 --control-port 18086 --no-stdin --seconds 3600 --config-root $S/bench/config" \
  -Dostinato.pvp.logdir=$S/bench/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=...
curl -XPOST 127.0.0.1:18086/benchmark/start -d '{"from":4,"to":12,"stepBy":4,"warmupMs":15000,"sampleMs":30000,"refine":false,"kits":"ranked:smp,ranked:mace"}'
curl -XPOST 127.0.0.1:18086/academy/start -d '{}'   # refused: {"error":"a machine benchmark is already running; stop it first"}
```

`smoke-1/result.json` is `GET /benchmark` at the end, and `smoke-1/step-N/` holds each step's academy plan and report.

| Step | Fights (seen) | Host CPU | Server avg / P95 | Fleet late ticks | Fleet tick work | Heap after GC | Verdict |
|---|---|---|---|---|---|---|---|
| 4 bots | 2 (2.0) | 52.5% | 22.8 / 34.6 ms | 0% | 4.3 ms | 6% | pass |
| 8 bots | 4 (3.8) | 66.4% | 24.0 / 35.2 ms | 0% | 5.0 ms | 7% | pass |
| 12 bots | 6 (6.0) | 62.9% | 23.1 / 33.4 ms | 0% | 5.3 ms | 10% | pass |

Answer: "recommended: 12 bots, 6 fights at once (the top of the ladder: the machine may take more); fleet heap live
set 0.2 GB". After the last step, the fleet went back to its 2 bots (`/health`: managedBots 2).

What this shows:

- Each step's fights came up: every 1v1 was seated, and fights finished and were written in each step's cells.
- Each reading was taken: CPU from the JVM, P95 from `tick query` over RCON, and late ticks and tick work from the
  scheduler counters.
- The academy refuses to start while the benchmark runs.

The CPU and server numbers include the 90-bot training fleet on the same 4-core machine. They show that the
measurements work, not this machine's capacity.

## shortcut-e2e: a generated training launcher, run against stubs

`TrainingShortcutBuilder.create` wrote `ostinato-training.sh` (Linux) for 20 bots, 3 tick threads, 5 GB, 10 fights at
once, benchmark first. It ran with:

- the repository's own `scripts/start-headless-multi.sh`;
- a stub `java` on `PATH` (with `HEADLESS_CP` set) that records its arguments and environment and answers the control
  port;
- a stub `gradlew` that records its arguments;
- the password only in `center/rcon-password`.

| File | Shows |
|---|---|
| `java-args.txt` | `-Xmx5g`, the four `-Dostinato.*` settings through `OSTINATO_JVM_PROPS`, `--bots 20`, `--tick-threads 3` |
| `java-env.txt` | the fleet got the password in `OSTINATO_RCON_PASSWORD` (from the file), started in `ostinato/` |
| `posts.txt` | `/benchmark/start {"from":10,"to":20,"stepBy":2}` |
| `gradlew-args.txt` | without `HEADLESS_CP`: the same settings reach `runHeadlessMulti` (`-PmultiXmx=5g`, the `-D` entries) |
| `launcher.out` | the benchmark message; exit 124 is the `timeout` ending the launcher's `wait` on the fleet |
| `launcher-already-running.out` | with something already on the control port, the launcher only opens the Command Center |

The test password appears in neither the launcher nor the fleet's arguments: `grep -c` gives 0 for both.

The first run found that `scripts/start-headless-multi.sh` is checked out without its execute bit ("Permission
denied" when a launcher calls it directly, as the City shortcut does). The training launcher now runs it through
`bash`, and the file's mode is fixed in its own commit.
