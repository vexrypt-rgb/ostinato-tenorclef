# train-1v1-7: rounds

Model (`@trained`) vs heuristic bot, W-L-D per round (round n is the n-th eval cell of each kit, after the n-th train cell):

| kit | r1 | r2 | r3 | r4 | total |
|---|---|---|---|---|---|
| sword.diamond@iron | 5-5-0 | 6-4-0 | 1-9-0 | 6-4-0 | 18-22-0 |
| axe.diamond@iron | 3-7-0 | 4-6-0 | 5-5-0 | 7-3-0 | 19-21-0 |
| uhc@iron | 4-5-1 | 2-8-0 | 4-3-3 | 6-4-0 | 16-20-4 |
| ranked:smp | 6-4-0 | 3-7-0 | 7-3-0 | 4-6-0 | 20-20-0 |
| ranked:pot | 4-2-0 | 4-2-0 | 2-4-0 | 5-1-0 | 15-9-0 |
| ranked:nethpot | 0-2-4 | 0-4-2 | 0-3-3 | 3-3-0 | 3-12-9 |
| ranked:mace | 3-3-0 | 1-5-0 | 2-4-0 | 2-4-0 | 8-16-0 |
| ranked:crystal.lt | 0-4-0 | 1-2-1 | 0-4-0 | 3-1-0 | 4-11-1 |
| ranked:crystal.ht | 2-2-0 | 1-3-0 | 0-4-0 | 0-4-0 | 3-13-0 |
| **all** | 27-34-5 | 22-41-3 | 21-39-6 | 36-30-0 | |

Tuned (trusted) values vs baselines, head to head, W-L per round (learner in brackets):

| kit | r1 | r2 | r3 | r4 |
|---|---|---|---|---|
| sword.diamond@iron | 4-5 (sword/player) | 6-4 (sword/player) | 6-4 (sword/player) | 4-6 (sword/player) |
| axe.diamond@iron | 8-2 (axe/player) | 5-5 (axe/player) | 3-7 (axe/player) | 7-3 (axe/player) |
| uhc@iron | 7-3 (sword+axe+shield/player) | 5-4 (sword+axe+shield/player) | 6-3 (sword+axe+shield/player) | 2-6 (sword+axe+shield/player) |
| ranked:smp | 7-3 (sword+axe+shield/player) | 8-2 (sword+axe+shield/player) | 6-4 (sword+axe+shield/player) | 7-3 (sword+axe+shield/player) |
| ranked:pot | 4-2 (sword/player) | 3-3 (sword/player) | 3-3 (sword/player) | 3-3 (sword/player) |
| ranked:nethpot | 2-4 (sword/player) | 2-3 (sword/player) | 2-2 (sword/player) | 2-2 (sword/player) |
| ranked:mace | 1-5 (sword+axe+mace+shield/player) | 4-2 (sword+axe+mace+shield/player) | 3-3 (sword+axe+mace+shield/player) | 2-4 (sword+axe+mace+shield/player) |
