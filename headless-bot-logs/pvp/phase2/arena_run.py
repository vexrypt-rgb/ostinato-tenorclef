#!/usr/bin/env python3
"""arena_run.py RUNDIR FORMAT PADS MATCHES [TIMEOUT_S]: start the fleet arena over the control port and wait for MATCHES to finish."""
import json, sys, time, urllib.request
RUN, FMT, PADS, N = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
LIMIT = float(sys.argv[5]) if len(sys.argv) > 5 else 900
def post(path, body):
    req = urllib.request.Request('http://127.0.0.1:18085' + path, data=json.dumps(body).encode(), method='POST')
    try:
        return json.loads(urllib.request.urlopen(req, timeout=10).read())
    except urllib.error.HTTPError as e:
        return {'http': e.code, 'body': e.read().decode()}
def get(path):
    return json.load(urllib.request.urlopen('http://127.0.0.1:18085' + path, timeout=10))
cfg = {'format': FMT, 'pads': PADS, 'maxMatches': N, 'origin': [1000, -60, 1000], 'padSpacing': 128,
       'results': RUN + '/arena-%s.jsonl' % FMT, 'rcon': {'host': '127.0.0.1', 'port': 25575, 'password': 'pvpfleet'}}
print('start', json.dumps(post('/arena/start', cfg))[:200], flush=True)
t0 = time.time()
while time.time() - t0 < LIMIT:
    time.sleep(2)
    st = get('/arena')
    if st.get('finished', 0) >= N:
        break
st = get('/arena')
print(json.dumps({k: st[k] for k in ('format', 'started', 'finished', 'timeouts', 'record') if k in st}), 'matchesPerHour=%.0f' % st.get('matchesPerHour', 0), 'wall=%.0fs' % (time.time() - t0), flush=True)
post('/arena/stop', {'abort': True})
time.sleep(1)
