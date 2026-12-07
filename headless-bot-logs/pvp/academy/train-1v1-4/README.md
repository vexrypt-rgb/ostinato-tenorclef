# train-1v1-4

Fourth long 1v1 academy run on local Paper (no anticheat), 104/104 cells done, 0 failed.

## How it was run

Fleet (20 bots):

    ./gradlew runHeadlessMulti -PmultiXmx=6g -PmultiArgs="--bots 20 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 43200 --config-root $S/acad/config" -Dostinato.pvp.logdir=$S/acad/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=pvpfleet -Dostinato.spsa.batch=40

Learner seeded from train-1v1-3 (`cp runs/train-1v1-3/tune/* runs/train-1v1-4/tune/` before the start), then:

    curl -X POST -H 'Content-Type: application/json' --data-binary @plan.json localhost:18085/academy/start

`plan.json` is 4 rounds of: shared tune cells (sword/axe 64, uhc 40, smp 24, mace 16, pot/nethpot 10, crystal 2),
train the gate on train-1v1-1..4, validate cells, then model-vs-bot eval (10 matches for the short kits, 6 for pot,
nethpot and mace, 4 per crystal kit). `rounds.md` is `roundreport.py matrix.jsonl`.

## Results

Model vs bot (W-L-D per round, 1..4):

| kit | r1 | r2 | r3 | r4 | total |
|---|---|---|---|---|---|
| sword | 4-5-1 | 7-3-0 | 2-8-0 | 5-5-0 | 18-21-1 |
| axe | 7-3-0 | 4-6-0 | 7-3-0 | 7-3-0 | 25-15-0 |
| uhc | 4-5-1 | 5-4-1 | 6-4-0 | 7-3-0 | 22-16-2 |
| ranked:smp | 5-4-1 | 3-7-0 | 5-5-0 | 4-6-0 | 17-22-1 |
| ranked:pot | 5-0-1 | 3-3-0 | 1-4-1 | 4-2-0 | 13-9-2 |
| ranked:nethpot | 1-2-3 | 1-2-3 | 3-1-2 | 0-2-4 | 5-7-12 |
| ranked:mace | 1-1-4 | 0-0-6 | 1-1-4 | 0-0-6 | 2-2-20 |
| ranked:crystal.lt | 0-0-4 | 0-0-4 | 0-0-4 | 0-0-4 | 0-0-16 |
| ranked:crystal.ht | 0-0-4 | 0-0-4 | 0-0-4 | 0-0-4 | 0-0-16 |

Axe 25-15 is the only total away from even (binomial two-sided p about 0.15 over 40 decided), so no kit shows a
significant edge either way. Mace and crystal eval fights are nearly all draws at the time limit.

Gate model (train.log of each train cell): 3038 -> 3174 training fights, val accuracy 0.917 -> 0.919.

Autotune (`tune-final/`): sword 5 tests (4 dropped), sword+axe+shield 5 tests (3 dropped), axe 3 tests
(2 dropped); nothing kept, the bot still plays its baselines. All 36 tune cells finished before the
eval cells (tune cells run ahead), so the tuner was idle for the last third of the run, and a sword test
that led at llr 1.65 (bound 2.08) was still open at the end; open tests are not carried over by design.
Crystal tune cells decided 0 of 16 fights all run, which is why run 5 drops them (`next-plan-train-1v1-5.json`).
