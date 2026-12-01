#!/usr/bin/env python3
"""collect_run.py RUNDIR N SECONDS KIT: 1v1 arena with the fight dataset on; KIT is 'sword' (sword, shield, iron, apples,
healing potions) or 'axe' (axe, iron, apples). Prints the arena's progress each minute."""
import json, sys, time, urllib.request
RUN, N, SECS, KIT = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
base = ["clear {p}", "effect clear {p}", "effect give {p} instant_health 1 10", "effect give {p} saturation 1 10",
        "item replace entity {p} armor.head with iron_helmet", "item replace entity {p} armor.chest with iron_chestplate",
        "item replace entity {p} armor.legs with iron_leggings", "item replace entity {p} armor.feet with iron_boots"]
kits = {
    "sword": base + ["item replace entity {p} hotbar.0 with diamond_sword", "item replace entity {p} weapon.offhand with shield",
                     "item replace entity {p} hotbar.1 with golden_apple 6",
                     "item replace entity {p} hotbar.2 with splash_potion[potion_contents={potion:\"minecraft:strong_healing\"}] 2"],
    "axe": base + ["item replace entity {p} hotbar.0 with diamond_axe", "item replace entity {p} hotbar.1 with golden_apple 6"],
}
def post(path, body):
    req = urllib.request.Request('http://127.0.0.1:18085' + path, data=json.dumps(body).encode(), method='POST')
    return json.loads(urllib.request.urlopen(req, timeout=10).read())
def get(path):
    return json.load(urllib.request.urlopen('http://127.0.0.1:18085' + path, timeout=10))
print(json.dumps(post('/arena/start', {'format': '1v1', 'pads': N // 2, 'origin': [1000, -60, 1000], 'padSpacing': 128, 'wallRadius': 16,
      'kit': kits[KIT], 'model': sys.argv[6] if len(sys.argv) > 6 else '/home/user/ostinato-tenorclef/headless-bot-logs/pvp/phase4/model/gate.bin', 'dataset': True, 'modelThreshold': float(sys.argv[5]) if len(sys.argv) > 5 else None, 'results': RUN + '/arena-' + KIT + '.jsonl',
      'rcon': {'host': '127.0.0.1', 'port': 25575, 'password': 'pvpfleet'}}))[:150], flush=True)
t0 = time.time()
while time.time() - t0 < SECS:
    time.sleep(60)
    a = get('/arena')
    print(round(time.time() - t0), a.get('finished'), a.get('timeouts'), json.dumps(a.get('modelEval')), flush=True)
post('/arena/stop', {'abort': True})
time.sleep(3)
