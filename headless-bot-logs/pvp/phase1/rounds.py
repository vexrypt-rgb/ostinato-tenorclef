#!/usr/bin/env python3
"""rounds.py N RUNDIR: N scripted 1v1 rounds between Pvp1 and Pvp2 on the local server (RCON + fleet control port)."""
import json, subprocess, sys, time, urllib.request
S = '/tmp/claude-0/-home-user/78ccebbe-a5e8-5e7e-a209-df015ae5016d/scratchpad'
SERVER_OUT = S + '/mcserver/server.out'
N, RUN = int(sys.argv[1]), sys.argv[2]

def rcon(*cmds):
    return subprocess.run(['python3', S + '/rcon.py', '127.0.0.1', '25575', 'pvpfleet', *cmds], capture_output=True, text=True).stdout

def bot(name, cmd):
    req = urllib.request.Request('http://127.0.0.1:18085/bots/%s/command' % name, data=json.dumps({'command': cmd}).encode(), method='POST')
    return urllib.request.urlopen(req, timeout=10).read().decode()

def bots():
    return json.load(urllib.request.urlopen('http://127.0.0.1:18085/bots', timeout=10))['bots']

def slain_lines():
    with open(SERVER_OUT, errors='replace') as f:
        return [l for l in f if 'was slain by' in l or 'died' in l and 'Pvp' in l]

log = open(RUN + '/rounds.log', 'a')
for r in range(1, N + 1):
    bot('Pvp1', 'pvp stop'); bot('Pvp2', 'pvp stop')
    time.sleep(2.5)  # both respawned and idle
    cmds = ['kill @e[type=item]']
    for b in ('Pvp1', 'Pvp2'):
        cmds += ['clear ' + b, 'effect clear ' + b, 'effect give %s instant_health 1 10' % b, 'effect give %s saturation 1 10' % b,
                 'item replace entity %s hotbar.0 with diamond_sword' % b]
        cmds += ['item replace entity %s armor.%s with iron_%s' % (b, s, p) for s, p in
                 (('head', 'helmet'), ('chest', 'chestplate'), ('legs', 'leggings'), ('feet', 'boots'))]
    cmds += ['tp Pvp1 0.5 -60 0.5 0 0', 'tp Pvp2 0.5 -60 6.5 180 0']
    rcon(*cmds)
    time.sleep(1.5)
    before = len(slain_lines())
    t0 = time.time()
    bot('Pvp1', 'pvp Pvp2'); bot('Pvp2', 'pvp Pvp1')
    result = 'timeout'
    while time.time() - t0 < 60:
        time.sleep(0.5)
        lines = slain_lines()
        if len(lines) > before:
            result = lines[before].strip().split(': ', 1)[-1]
            break
    hp = {b['id']: round(b['health'], 1) for b in bots()}
    msg = 'round %d %.1fs %s hp=%s' % (r, time.time() - t0, result, hp)
    print(msg, flush=True); log.write(msg + '\n'); log.flush()
bot('Pvp1', 'pvp stop'); bot('Pvp2', 'pvp stop')
