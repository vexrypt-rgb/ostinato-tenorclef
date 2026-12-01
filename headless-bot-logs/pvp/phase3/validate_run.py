#!/usr/bin/env python3
"""tune_run.py RUNDIR N SECONDS: N fleet bots, 1v1 arena on N/2 pads with the fleet's shared spsa learner (head-to-head
pairs), for SECONDS; samples the arena, the learner and server tick time every 60 s into RUNDIR/tune.jsonl."""
import json, re, subprocess, sys, time, urllib.request
S = '/tmp/claude-0/-home-user/78ccebbe-a5e8-5e7e-a209-df015ae5016d/scratchpad'
RUN, N, SECS = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])


def rcon(*c):
    return subprocess.run(['python3', S + '/rcon.py', '127.0.0.1', '25575', 'pvpfleet', *c], capture_output=True, text=True).stdout


def post(path, body):
    req = urllib.request.Request('http://127.0.0.1:18085' + path, data=json.dumps(body).encode(), method='POST')
    return json.loads(urllib.request.urlopen(req, timeout=10).read())


def get(path):
    return json.load(urllib.request.urlopen('http://127.0.0.1:18085' + path, timeout=10))


print(json.dumps(post('/arena/start', {
    'format': '1v1', 'pads': N // 2, 'origin': [1000, -60, 1000], 'padSpacing': 128, 'wallRadius': 16,
    'results': RUN + '/arena.jsonl', 'rcon': {'host': '127.0.0.1', 'port': 25575, 'password': 'pvpfleet'},
    'tune': {'dir': RUN + '/tune', 'seed': 20261202, 'maxOpen': N, 'deltaH2H': 0.16, 'validate': True, 'load': '/home/user/ostinato-tenorclef/headless-bot-logs/pvp/phase3/tune3/tune/autotune.txt'}}))[:200], flush=True)
t0 = time.time()
out = open(RUN + '/tune.jsonl', 'w')
while time.time() - t0 < SECS:
    time.sleep(60)
    a = get('/arena')
    m = re.search(r'Average time per tick: ([\d.]+)ms', rcon('tick query'))
    s = {'t': round(time.time() - t0), 'finished': a.get('finished'), 'timeouts': a.get('timeouts'),
         'mspt': float(m.group(1)) if m else None, 'tuning': a.get('tuning')}
    out.write(json.dumps(s) + '\n')
    out.flush()
    print(s['t'], s['finished'], s['mspt'], (s['tuning'] or [''])[0][:330], flush=True)
post('/arena/stop', {'abort': True})
time.sleep(2)
print('FINAL', json.dumps(get('/arena').get('tuning')))
