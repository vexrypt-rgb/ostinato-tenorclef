"""Run 10: run 9 again (Easy rounds plus Normal and Hard crystal blocks), crystal vs crystal fights instead of sword vs crystal on Normal and Hard."""
import json, sys
m = json.load(open('plans/train-1v1-8.json'))
rounds = [m['stages'][i:i+33] for i in range(0, len(m['stages']), 33)]
def explosive_block(diff):
    out = []
    for kit in ('ranked:crystal.lt', 'ranked:crystal.ht'):
        out.append({"mode": "tune", "formats": ["1v1"], "kits": kit, "matches": 16, "timeoutMs": 600000,
                    "dataset": True, "shared": True, "difficulty": diff})
    for kit in ('ranked:crystal.lt', 'ranked:crystal.ht'):
        out.append({"mode": "fight", "formats": ["1v1"], "matchups": [["ranked:crystal.lt" if kit.endswith("ht") else "ranked:crystal.ht", kit]], "matches": 4,
                    "timeoutMs": 600000, "record": True, "difficulty": diff})
    for kit in ('ranked:crystal.lt', 'ranked:crystal.ht'):
        out.append({"mode": "eval", "formats": ["1v1"], "kits": kit, "matches": 4, "timeoutMs": 600000,
                    "model": "@trained", "difficulty": diff})
    return out
stages = []
for r in rounds:
    stages += [dict(s, difficulty="easy") for s in r]
    stages += explosive_block("normal") + explosive_block("hard")
plan = {k: v for k, v in m.items() if k != 'stages'}
plan.update(runId='train-1v1-10', python='/home/user/pvp-train/bin/python-nice', kitContexts=True, difficultyContexts=True, stages=stages)
json.dump(plan, open('plans/train-1v1-10.json', 'w'), indent=1)
print(len(stages), 'stages')
