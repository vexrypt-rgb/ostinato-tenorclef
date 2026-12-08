# Training on every difficulty but peaceful

In 26.3 the difficulty changes explosion damage only (theory A7): on Easy a crystal deals about a third of its Normal
damage, so crystal mirrors on Easy mostly time out (82 of 150 `.lt` fights in `ab-cryeat-1`). Run 9 keeps run 8's
four rounds on Easy (the comparison with runs 7 and 8) and follows each with a Normal and a Hard block for the crystal
kits: tune (dataset, shared learner), fights against sword, and evaluation of the latest model.

- Plan: `train-1v1-9.json`, made by `make-run9.py` from run 8's master plan. 180 stages; keepalive splits it into
  parts by difficulty: Easy 33, Normal 6, Hard 6, four times.
- `"kitContexts": true, "difficultyContexts": true`: crystal kits tune under `<kit>.<difficulty>`, other kits under
  their kit name (`docs/combat-academy.md`, Difficulty).
- Learner seeded from run 8's last part.
- Training runs at the lowest CPU priority (`"python": ".../python-nice"`, a copy is here): in run 8 each train cell took
  all 4 cores for a few minutes and the server tick P95 went over 40 ms (52.7 and 41.5 ms). From run 9's first part
  (where a loop reniced the trainer) no train cell has raised a health alert.

Results: `../academy/train-1v1-9/README.md`. In short, crystal mirrors end at every difficulty (faster on Hard), but
sword against crystal on Normal and Hard is a one-shot from the first respawn anchor (iron armour, no Blast Protection),
so those fight cells measure nothing; leave them out of later Normal and Hard blocks.

## Run 10

`train-1v1-10.json` (from `make-run10.py`): run 9's plan again, with crystal.lt against crystal.ht in place of sword
against crystal in the Normal and Hard blocks. Same build (`4898683`). The learner is seeded from run 9's last part, and
each train cell also reads run 9's recorded fights (keepalive `extraTags`), so the model keeps learning from both runs.
