#!/usr/bin/env python3
"""throughput.py RUNDIR N SECONDS: with N fleet bots connected, run 1v1 arena on N/2 pads for SECONDS, sampling server tick
time (RCON tick query) and the fleet scheduler every 10 s. Writes RUNDIR/throughput.json."""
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
def tick():
    out = rcon('tick query')
    m = re.search(r'Average time per tick: ([\d.]+)ms.*P50: ([\d.]+)ms P95: ([\d.]+)ms P99: ([\d.]+)ms', out.replace('\n', ' '))
    return dict(zip(('avg', 'p50', 'p95', 'p99'), map(float, m.groups()))) if m else {'raw': out}
post('/arena/start', {'format': '1v1', 'pads': N // 2, 'origin': [1000, -60, 1000], 'padSpacing': 128,
                      'results': RUN + '/arena-throughput.jsonl', 'wallRadius': 16, 'rcon': {'host': '127.0.0.1', 'port': 25575, 'password': 'pvpfleet'}})
samples = []
t0 = time.time()
while time.time() - t0 < SECS:
    time.sleep(10)
    h = get('/health'); a = get('/arena')
    s = {'t': round(time.time() - t0), 'server': tick(), 'scheduler': h['scheduler'], 'connected': h['connectedBots'],
         'finished': a.get('finished'), 'timeouts': a.get('timeouts')}
    samples.append(s)
    print(json.dumps({'t': s['t'], 'mspt': s['server'].get('avg'), 'p99': s['server'].get('p99'), 'conn': s['connected'],
                      'fleetTickMs': round(h['scheduler'].get('avgTickWorkMs', 0), 2), 'overruns': h['scheduler'].get('overruns'),
                      'finished': s['finished']}), flush=True)
a = get('/arena')
post('/arena/stop', {'abort': True})
mspt = [x['server']['avg'] for x in samples if 'avg' in x['server']]
summary = {'bots': N, 'pads': N // 2, 'seconds': SECS, 'finished': a.get('finished'), 'timeouts': a.get('timeouts'),
           'matchesPerHour': a.get('finished', 0) * 3600.0 / SECS, 'mspt_mean': sum(mspt) / len(mspt) if mspt else None,
           'mspt_max': max(mspt) if mspt else None, 'tps_estimate': min(20.0, 1000.0 / max(50.0, max(mspt))) if mspt else None,
           'samples': samples}
json.dump(summary, open(RUN + '/throughput.json', 'w'), indent=1)
print('SUMMARY', json.dumps({k: v for k, v in summary.items() if k != 'samples'}))
