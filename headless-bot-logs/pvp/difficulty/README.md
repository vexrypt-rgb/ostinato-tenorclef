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
