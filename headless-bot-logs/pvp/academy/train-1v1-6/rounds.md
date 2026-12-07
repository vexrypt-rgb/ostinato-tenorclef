# train-1v1-6: rounds

Model (`@trained`) vs heuristic bot, W-L-D per round (round n is the n-th eval cell of each kit, after the n-th train cell):

| kit | r1 | r2 | total |
|---|---|---|---|
| sword.diamond@iron | 4-6-0 | 4-6-0 | 8-12-0 |
| axe.diamond@iron | 5-5-0 | 5-5-0 | 10-10-0 |
| uhc@iron | 7-3-0 |  | 7-3-0 |
| ranked:smp | 4-6-0 |  | 4-6-0 |
| ranked:pot | 4-2-0 |  | 4-2-0 |
| ranked:nethpot | 1-4-1 |  | 1-4-1 |
| ranked:mace | 2-4-0 |  | 2-4-0 |
| ranked:crystal.lt | 0-0-4 |  | 0-0-4 |
| ranked:crystal.ht | 0-0-4 |  | 0-0-4 |
| **all** | 27-30-9 | 9-11-0 | |

Tuned (trusted) values vs baselines, head to head, W-L per round (learner in brackets):

| kit | r1 | r2 |
|---|---|---|
| sword.diamond@iron | 6-4 (sword/player) | 5-5 (sword/player) |
| axe.diamond@iron | 6-4 (axe/player) | 7-3 (axe/player) |
| uhc@iron | 6-2 (sword+axe+shield/player) | 6-4 (sword+axe+shield/player) |
| ranked:smp | 6-4 (sword+axe+shield/player) | 5-5 (sword+axe+shield/player) |
| ranked:pot | 5-1 (sword/player) | 4-2 (sword/player) |
| ranked:nethpot | 4-1 (sword/player) |  |
| ranked:mace | 3-2 (sword+axe+mace+shield/player) |  |
