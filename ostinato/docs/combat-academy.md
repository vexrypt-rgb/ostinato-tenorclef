# Combat academy

The combat academy trains and tests the headless fleet's fighters the way the Living City runs its build plan. You
give it a plan of cells; it runs them one arena at a time on the fleet's bots and writes a matrix of results. Each cell
is a combination of:

- a **fight format**: how many teams, and how many fighters on each;
- a **kit**, or a matchup with one kit per side;
- a **mode**: kit check, plain fights, dataset recording, model training, model evaluation or tuning.

| Piece | Where |
|---|---|
| Formats: any team count and size, uneven sides; kits per side; kit check; pad reset; team-aware model evaluation | `src/headless/java/baritone/headless/HeadlessArena.java` |
| Every kit, by name | `src/headless/java/baritone/headless/KitCatalogue.java` |
| The curriculum runner | `src/headless/java/baritone/headless/CombatAcademy.java`, `AcademyRunner.java` |
| Control endpoints | `HeadlessControlServer`: `POST /academy/start`, `POST /academy/stop`, `GET /academy`, and `"academy"` in `/center/snapshot` |
| Command Center layout | `--layout academy`: `src/main/java/baritone/swarm/center/app/AcademyView.java`, `feed/AcademyTelemetryFeed.java` |
| Dataset tags for the AI | setting `pvpDatasetTag`: `CombatDataset` writes tagged fights to `dataset/<tag>/`; `tools/train/train_gate.py --tag` |
| Tests | `HeadlessArenaTest`, `KitCatalogueTest`, `CombatAcademyTest`, `CombatDatasetTagTest`, `HeadlessPvpTest.theDatasetTagIsPerBot...`, center-app `AcademyViewTest`, `tools/train/test_train_gate.py` |

## Formats

| Written | Means |
|---|---|
| `1v1`, `2v2`, ... `8v8` | two teams of N |
| `2v2v2`, `3v3v3v3` | three, four (up to 16) teams of the same size |
| `3x4` | 3 teams of 4 (the same as `4v4v4`) |
| `ffa4`, `5x1` | a free-for-all of 4 (5) |
| `uneven:1v2`, `uneven:2v3v3` | sides of different sizes; it must be written with `uneven:`, so that a mistyped `2v3` is still refused |
| `pve` | one bot against one mob the server summons on the pad (see [Mobs](#mobs)) |

The rules for a match:

- **Teams.** Any side with more than one fighter makes every side a scoreboard team with friendly fire off. The bots
  read the team packets and never target a teammate.
- **Fight orders.** A duel gets `pvp <foe>`; every other format gets `pvp`, which fights every player in range.
- **Positions.** The sides stand round the pad, each side abreast with 1.5 blocks between fighters. The radius grows
  with the team count and size so that neighbouring sides keep 3 blocks apart (`Format.spawnRadius`).
- **Walls.** A format too wide for the walls is refused. The walls are barrier, 64 high (over any wind-charge hop and Wind Burst bounce) and two thick: a pearl into a wall leaves the thrower's box in the first layer, and a sprint away walks out through one block faster than vanilla's push-out (0.1 a tick) brings it back.
- **Limits.** At most 32 players, 16 sides, and 8 fighters per side.

### Mobs

A `pve` match puts one bot on one side of the pad and summons a mob on the other. The mob is named after the match
and the pad (`m12x1384z9000`), and the bot gets `pvp mob <that name>`, so it fights its own pad's mob and no other.
The mob is kept from despawning. Mobs that burn in daylight get a leather helmet, since the arena's time is frozen at
noon. Natural spawning stays off; only the academy puts mobs in the world.

- **The mobs.** A match takes the next mob from the plan's `"mobs"` list, in turn. Without one, it uses
  `HeadlessArena.DEFAULT_MOBS`: zombie, husk, skeleton, stray, spider, creeper, witch, vindicator, pillager, wither
  skeleton, piglin brute, wolf, iron golem, polar bear, zombified piglin and piglin. Neutral mobs turn on the bot
  once it hits them, as in a game. The enderman is left out: hit, it teleports up to 32 blocks, past the wall, and
  the match runs to its timeout.
- **The result.** The bot wins when its mob is gone (the arena asks the server every 250 ms), and the mob wins when
  the bot dies. Otherwise the match is a timeout. A mob left at the end is killed, and the results line names the mob
  (`"mob": "zombie"`).
- **What learns.** The bot's fight is counted under the `mob` kind of foe (`sword/mob@1`), apart from player fights,
  so the autotune keeps separate values for mobs. A `tune` stage may use `pve`: the fights are solo pairs, not
  head-to-head. With `"dataset": true` the fights are recorded for the model like any other.
- **Difficulty.** Never `peaceful` for a `pve` stage: the server removes hostile mobs there.

```json
{"runId": "mobs-1", "mobs": ["zombie", "skeleton", "spider", "wolf", "iron_golem"],
 "stages": [{"mode": "tune", "formats": ["pve"], "kits": "sword", "matches": 200, "dataset": true, "shared": true}]}
```

## Kits

The name pattern is `family[.tier][@armour]`. The tier defaults to diamond and the armour to iron.

- **Tiers:** wooden, stone, copper, iron, golden, diamond, netherite. `wood` and `gold` also work.
- **Armour:** none, leather, chainmail, copper, iron, golden, diamond, netherite.

| Family | Tiers | Items |
|---|---|---|
| `sword`, `axe`, `spear` | yes | the weapon |
| `shield`, `axeshield` | yes | sword or axe, and a shield in the offhand |
| `rod`, `pearl`, `potion`, `gapple`, `totem` | yes | a sword, plus: a fishing rod / 16 ender pearls / 4 splash potions of Healing II / 8 golden apples / 2 totems (one in the offhand) |
| `mace` | no | a mace and 32 wind charges |
| `trident` | no | a trident |
| `bow`, `crossbow` | no | the bow, and 128 arrows |
| `uhc` | no | diamond sword and axe, bow and arrows, water and lava buckets, cobwebs, golden apples, cobblestone, shield |
| `crystal` | no | end crystals, obsidian, golden apples, pearls, 3 totems |
| `anchor` | no | respawn anchors, glowstone, golden apples, 2 totems |
| `bare` | no | fists |

### Ranked kits

Competitive tier lists publish the exact kit each gamemode is tested with. The `ranked:` kits copy PvPTiers' published
testing kits (pvptiers.com, fetched 2026-12-06), with their enchantments and potions. Their armour is part of the kit,
so they take no `@armour`. `ranked` (or `ranked:*`) picks them all; `everything` does not include them.

| Kit | Contents | Differences from the published kit |
|---|---|---|
| `ranked:pot` | Diamond Sword Sharpness 5, Bow Power 5 Punch 2, diamond armour Protection 4 Unbreaking 3, 24 splash Instant Health II, 3 each of Strength II, Speed II and Regeneration I (90 s), 20 steak | 64 arrows in the offhand (the list gives the bow none) |
| `ranked:nethpot` | Netherite Sword Sharpness V Fire Aspect II, netherite armour Protection IV Unbreaking III Mending, 3 totems, 2 stacks XP bottles, 64 golden apples, 15 splash Instant Health II, 6 splash Strength II, 6 splash Speed II, 3 splash Fire Resistance | none |
| `ranked:smp` | Netherite Axe Sharpness 5 Unbreaking 3, two Netherite Swords Sharpness 5 Fire Aspect 2 Unbreaking 3 (one with Knockback 1), Shield Unbreaking 3 Mending, netherite armour Protection 4 Unbreaking 3 Mending (boots Feather Falling 4), 2 stacks golden apples, 2 stacks XP bottles, 3 stacks ender pearls, 1 totem, 11 each of Strength II and Speed II, 3 Fire Resistance | none: with the shield in the offhand it fills all 36 slots |
| `ranked:mace` | Mace Density 4 Wind Burst 2, Mace Breach 3, Sword and Axe Sharpness 5, Shield, armour Protection 4 Unbreaking 3 Mending, 2 stacks golden apples, 3 stacks pearls, 2 stacks wind charges, 32 XP bottles, 10 each of splash Strength II and Speed II, 2 totems, 1 Leaping potion | no elytra (no flight in these arenas); netherite where the list names no material |
| `ranked:crystal.lt`, `ranked:crystal.ht` | Crystal is a set of rules, not a kit; these follow them: end crystals, obsidian, 64 respawn anchors, glowstone, ender chests, XP bottles, pearls, golden apples, 14 (LT) or 8 (HT) totems, netherite armour with one Blast Protection piece | the sword and the pickaxe are this catalogue's choice |

The tier list's Axe, Sword and UHC kits could not be fetched (the site's response was cut off), so `axe`, `sword` and
`uhc` remain this catalogue's own kits.

Patterns that pick several kits:

| Pattern | Picks |
|---|---|
| `sword.*` | every sword tier |
| `*@netherite` | every family in netherite armour |
| `sword.diamond@*` | the diamond sword in every armour |
| `all` | every family at every tier it has, in iron armour |
| `everything` | every family, tier and armour: 624 kits |
| `a, b, c` | the union of the parts |

Elytra kits are left out: the arenas are not built for flight. `KitCatalogueTest` parses every item of all
624 kits with the game's own `ItemParser` and checks every slot name with `SlotRanges`.

## Modes

| Mode | Does | Reports |
|---|---|---|
| `kitcheck` | Hands out every kit of the stage, one per side, rotating, then ends the match. | Per kit: did the server accept every command, and does every fighter's client hold every item. |
| `fight` | Plain matches. | Decided, timeouts, mean and median decided fight length, wins per side, wins per kit (matchups). |
| `dataset` | Plain matches, with every bot recording its fights as training data, tagged `<run>/<cell>`. | As `fight`. |
| `train` | `python3 tools/train/train_gate.py --data <dataset root> --tag <run> --out <cell>/gate.bin <args>` | The model file and `train.log`. |
| `eval` | One random side of every match fights with the model (a file, or `@trained`: this run's last trained model); the other sides use the heuristic alone. | The model side's win rate with a 95% interval against its fair share (1/number of sides), and the lift (rate ÷ fair share). |
| `tune` | Duels only. The fleet's FleetSpsa learner tunes into the cell's own `tune/` directory. | The learner's report. |

### Cell flags

| Flag | Modes | Does |
|---|---|---|
| `"dataset": true` | `fight`, `tune`, `eval` | Also records every fight as training data, tagged `<run>/<cell>`, as a `dataset` cell does. A tune cell with it trains the AI and tunes the heuristic on the same fights. |
| `"shared": true` | `tune` | Tunes the run's own learner (`<run>/tune/`, kept as `autotune.txt` and loaded again when the run resumes) instead of a fresh one per cell, so tune cells in later rounds go on from where earlier ones stopped. Learners are kept per fight context, so each kit is tuned on its own. |
| `"validate": true` | `tune` | Copies the run's learner (implies `shared`), and plays its trusted values against the baselines head to head instead of exploring. The report's "validation" line gives the trusted side's wins and losses. It can't be combined with `dataset`. The cell id starts `validate-`. |

A training loop is then a repeated round: a `tune` stage with `"dataset": true, "shared": true`, a `train` cell, and a
check of a `tune` stage with `"validate": true` (tuned against the baseline) and an `eval` stage with `"model":
"@trained"` (the model against the heuristic), one cell per kit.

### Difficulty

`"difficulty": "easy" | "normal" | "hard"` in the plan sets the server difficulty over RCON when the run starts (peaceful
is refused: nothing fights back). A plan without it leaves the server as it is. In 26.3 the difficulty scales explosion
damage (crystals, anchors) and nothing else between players (`docs/combat-theory.md`, A7), so it matters to the
explosive kits only.

With `"difficultyContexts": true` (needs `"difficulty"`), a kit that holds end crystals or respawn anchors tunes under a
learner context named after the difficulty (with `"kitContexts": true`, `<kit>.<difficulty>`), so what a crystal fighter
learns on Easy is not mixed with what it learns on Hard. Other kits keep their usual context.

The difficulty is server-wide, so one run uses one. For a master plan run by `tools/academy/keepalive.py`, a stage
may carry its own `"difficulty"`: each part takes the leading stages that share one, and starts with it.

### Ping

Start the fleet with `-Dostinato.headless.pingMs=80` to give every bot an 80 ms round trip, or with a range such as
`-Dostinato.headless.pingMs=0-120` to spread the bots over it (each bot keeps the same ping, picked from its name). The
delay is added to each bot's own connection, half each way, below compression and encryption: the server's keep-alive
and the tab list read it as the bot's ping, and the bot sees the server that much later, as on a far server. The
combat code already works in lag bands (whole ticks of round trip, read from the fight itself) and the learner keeps
what it learns in each band apart, so a fleet with a spread of pings tunes every band the range covers. Without the
property the bots have no added ping, as before.

### Several cells at once

With `"concurrent": N` (default 8 from `/academy/start`; 1 runs one cell at a time on the whole fleet), up to N cells
fight at once: a 1v1, a 2v3 and a 4v4v5 side by side.

- **Pads.** Each running cell gets its own row of pads, one pad spacing further along z per row.
- **Bots.** Each running cell reserves its own bots by name, so no fighter is in two matches at once.
- **Sharing.** The free bots are shared in two passes. First every waiting cell gets one pad, the largest formats first
  (plan order among equals), so a 4v4v5 is not left waiting behind the small cells. The first cell that does not fit
  holds its players back from the smaller cells, so it starts as soon as enough bots come free and is never starved by
  them (a few bots can sit idle meanwhile). Then the bots left over go round the seated cells, a pad at a time, up to
  `maxPads` and the cell's matches.
- **Order.** A `train` cell waits for every cell before it, and an `eval` of `@trained` waits for training. A cell that
  waits for busy bots is not skipped; only a cell the whole fleet cannot hold is.
- **Growing.** While no cell is waiting, a running cell with auto pads (no `pads` in its stage) takes free bots as extra
  pads, up to `maxPads`. The cells with the most fight time left (matches not yet started × `timeoutMs`) grow first, so
  a long mace or crystal cell spreads out once the short cells around it are done.
- **Handing back.** Once a cell has started its last match, the bots that are not fighting go back to the pool at once,
  instead of waiting for the cell's slowest match to end.
- **Fill.** With a `"fill"` block, bots that would sit idle (a `train` cell waiting for the cells before it, or the last
  long cells of a plan) fight short recorded 1v1 batches. Each filler cell is 1v1 in one kit, the kits taken in turn,
  with `matchesPerPad` matches per pad. A filler never holds the plan up: as soon as a plan cell is waiting for bots,
  the fillers stop taking matches, and when the plan is over they stop. Their fights are tagged `<runId>/fNNN-…`, are
  listed in `matrix.jsonl` with `"filler": true`, and are not counted in `cellsTotal`; `/academy` reports `fillCells`
  and `fillMatches`.

  ```
  "fill": {"mode": "dataset", "kits": "sword,axe,uhc", "timeoutMs": 120000, "matchesPerPad": 2}
  ```

  `mode` is `dataset` (default; the fights are recorded for the next `train` cell) or `fight` (heuristic only, not
  recorded). `kits` defaults to `sword,axe`, `timeoutMs` to 120000 and `matchesPerPad` to 2.

Every match also runs the kit check. In every mode, a kit the server refused or a client never received shows up in
that cell's summary.

When needed, the fleet is scaled up live to a cell's player count, as the City's scaler does. If a cell can't get
enough ready bots within 3 minutes, it is skipped and the reason is recorded.

## Running it

Start the fleet with the RCON defaults and the dataset root:

```
./gradlew runHeadlessMulti -PmultiXmx=6g -PmultiArgs="--bots 16 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 14400 --config-root $R/config" \
    -Dostinato.pvp.logdir=$R/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=...
```

Then send a plan to the fleet:

```
curl -X POST 127.0.0.1:18085/academy/start -H 'Content-Type: application/json' -d '{
  "runId": "curriculum-1", "dir": "headless-bot-logs/pvp/academy", "origin": [1000,-60,1000], "maxPads": 8,
  "stages": [
    {"mode": "kitcheck", "kits": "everything"},
    {"mode": "fight", "formats": ["1v1","2v2","2v2v2","ffa4","uneven:1v2"], "kits": "sword,axe,mace", "matches": 10},
    {"mode": "fight", "formats": ["1v1"], "matchups": [["sword","axe"],["mace","shield"]], "matches": 20},
    {"mode": "dataset", "formats": ["1v1","2v2"], "kits": "sword,axe", "matches": 30},
    {"mode": "train", "args": ["--epochs","30"]},
    {"mode": "eval", "formats": ["1v1","2v2v2"], "kits": "sword", "matches": 30, "model": "@trained"}]}'
```

These keys apply to every cell; a stage can override the ones marked "per stage":

| Key | Default | Notes |
|---|---|---|
| `pads` | auto: ready bots ÷ players, at most `maxPads` | per stage |
| `maxPads` | 16 | per cell |
| `concurrent` | 8, or the fleet's `-Dostinato.academy.concurrent` | cells at once; 1 runs them one at a time |
| `timeoutMs` | 120000 | per stage |
| `fill` | none | short 1v1 batches for idle bots; see "Several cells at once" |
| `budgetMs` | 1800000 | per stage; when a cell runs out of budget it takes no new matches |
| `wallRadius` | 16 | |
| `padSpacing` | 128 | |
| `settleMs` | 1500 | |
| `bots` | 0 | scale the fleet to this many at the start |
| `scale` | true | |
| `padReset` | `grass_block` | `null` turns the reset off. The reset clears the inside of the walls, refills the floor and removes everything but players before each match, so crystals, anchors, buckets and cobwebs don't change later matches. |
| `rcon` | the fleet's `-Dostinato.rcon.*` | the password, when no property sets it, comes from the fleet's `OSTINATO_RCON_PASSWORD` environment variable |
| `worldRules` | `keep_inventory true`, kill items | |
| `datasetRoot` | `-Dostinato.pvp.logdir` | |
| `python` | `python3` | |
| `trainScript` | `tools/train/train_gate.py` | |

### Fast lane: the server in-process

`--server inprocess` on the fleet runs vanilla 26.3's own server in the fleet JVM instead of connecting to Paper. The
bots join in memory and tick once per server tick, as fast as the CPU allows. Plans, endpoints and the Command Center
work the same; the `rcon` key is not used, and ping is in whole ticks. Results from it only count once confirmed on
Paper. See [fast-lane.md](fast-lane.md).

`POST /academy/stop` with `{"abort": true}` ends the running matches at once; without it, they finish first. The
academy and `/arena` share the pads, so each one refuses to start while the other is running.

In the Command Center, `--layout academy` shows the run:

- **Matrix:** rows are kits (with their mode), columns are formats. A toolbar toggle colours the cells by progress,
  decided rate, fight length or model lift. Click a cell to inspect it.
- **Plans:** presets for the kit check, weapons, team sizes, team counts, outnumbered fights, matchups, the AI cycle
  (dataset, train, eval) and tuning. The plan box is editable and is sent exactly as written.
- **Controls:** Start, Stop, Abort, and the live bot scaler.
- **Machine benchmark** and **Training shortcut:** see below.

## Training from the Command Center

You need a Paper (or vanilla) 26.3 server on Easy with RCON on, and this repository checked out with Java 25.

1. **Server.** In `server.properties` set `difficulty=easy`, `enable-rcon=true`, `rcon.port` and `rcon.password`, and
   `max-players` above the bots you want. Start it.
2. **Password.** Put the RCON password where launchers look for it, never in a script: the `OSTINATO_RCON_PASSWORD`
   environment variable, or the first line of `~/.ostinato-center/rcon-password` (or `rcon-password` in the Command
   Center's preferences folder, next to its `launchers` folder). Keep that file readable only by you.
3. **Fleet.** Either make a training shortcut (below) and double-click it, or start the fleet by hand:

   ```
   export OSTINATO_RCON_PASSWORD=...           # Windows: set OSTINATO_RCON_PASSWORD=...
   export HEAP_MAX=6g                          # the fleet's RAM limit (-Xmx)
   export OSTINATO_JVM_PROPS="-Dostinato.rcon.port=25575 -Dostinato.pvp.logdir=headless-bot-logs/pvp/fights -Dostinato.academy.concurrent=20"
   scripts/start-headless-multi.sh --bots 40 --prefix Trainee --host 127.0.0.1 --port 25565 --control-port 18085 \
       --tick-threads 4 --stagger-ms 200 --seconds 0 --no-stdin
   ```

   `scripts/start-headless-multi.bat` takes the same arguments and variables on Windows.
4. **Command Center.** `cd ostinato && ./gradlew -p center-app run --args="--control-port 18085 --layout academy"`.
5. **Size it.** Press **Benchmark** (below), wait for its answer, then **Apply**: the fleet is scaled to the
   recommended bots, and the plan box gets them as `bots` with the fights at once as `concurrent`.
6. **Train.** Pick a plan (for the AI: "AI: dataset, train, evaluate"; for the bots' own settings: "Tune: duels per
   weapon"), edit it if you like, and press **Start**. The matrix fills in as cells finish. **Stop** lets the running
   matches finish; **Abort** ends them now.
7. **Results.** Each run writes `headless-bot-logs/pvp/academy/<runId>/` (see Output). A trained model is
   `cells/<cell>/gate.bin`; the HUD names it.

### Machine benchmark

How many bots, and so how many 1v1 fights at once, this machine trains with. It climbs a ladder of bot counts. At each
step it scales the fleet, starts 1v1 fights in every ranked kit on pads of its own (at x, z = -3000 unless `origin`
says otherwise), lets them warm up, and then samples:

| Measure | Read from | Fails a step over |
|---|---|---|
| host CPU | the fleet JVM's view of the whole machine (`getCpuLoad`) | 85% |
| server tick P95 | `tick query` over RCON, every 5 s | 40 ms (a tick is 50 ms) |
| fleet late ticks | the fleet's 50 ms tick loop: overruns ÷ ticks in the window | 5% |
| fleet heap after GC | the lowest heap reading in the window ÷ `-Xmx` | 80% |

A step whose fights did not stay up (under 80% of them running) fails too. The first failing step ends the climb. With
`refine` (on by default), the gap between the best pass and the lowest fail is then halved until it is 4 bots or less.
The answer is the largest passing step: its bots, half as many fights at once, and a fleet heap of the measured live
set per bot × the bots × 1.5, rounded up to whole GB. When it is done, the fleet goes back to the bots it had.

The server is judged only when RCON answers. If the server runs on another machine, its CPU is not in "host CPU".

In the Command Center's academy view, the **Machine benchmark** box sets the ladder (bots from, to and step), the
warm-up and sample seconds, and the CPU and server P95 limits. **Benchmark** starts it, **Stop** ends it after the
current step (what was measured still answers), and **Apply** uses the answer. Each step's line shows its readings and,
for a failed step, why. Over HTTP:

```
curl -X POST 127.0.0.1:18085/benchmark/start -d '{"from": 10, "to": 100, "stepBy": 10, "warmupMs": 30000, "sampleMs": 60000,
  "limits": {"cpu": 0.85, "serverP95Ms": 40, "lateTicks": 0.05, "heap": 0.8}}'
curl 127.0.0.1:18085/benchmark          # phase, steps[], recommendedBots, recommendedFights, suggestedXmxGb, summary
curl -X POST 127.0.0.1:18085/benchmark/stop
```

Other keys: `scaleTimeoutMs` (180000: a step whose bots or fights are not all up by then fails), `sampleEveryMs`
(5000), `refine` (true), `kits` (`ranked`), `origin`, `dir` (`headless-bot-logs/pvp/benchmark`), `rcon`. A limit
of `null` is not judged. The benchmark needs the whole fleet, so it and the academy (or `/arena`) refuse to start while
the other runs. The bot count, tick threads and fleet heap it measured under are in its `machine` object. To compare
tick threads or heap sizes, restart the fleet with other values and benchmark again.

### Training shortcut

**Training shortcut** on the academy toolbar opens a form for a Desktop icon that starts training. Its fields:

| Field | Sets | Range |
|---|---|---|
| Bots | the fleet's `--bots` | 2 to 100, even |
| Tick threads | `--tick-threads` (the fleet's tick workers) | 1 to 64 |
| Fleet RAM GB | `HEAP_MAX`, the fleet's `-Xmx` | 1 to 64 |
| Fights at once | `-Dostinato.academy.concurrent`: cells at once when a plan does not say | 1 to 50 |
| Server | the Minecraft server, `host:port` | |
| RCON | its RCON, `host:port` (port 25575 when left out) | |
| Benchmark the machine first | posts `/benchmark/start` from 10 bots up to Bots once the fleet answers | |
| Open the Command Center | opens it on `--layout academy` | |

**Use benchmark** fills Bots, Fights at once and Fleet RAM from the benchmark's answer. **Create Desktop Icon**
writes a launcher under the Command Center's `launchers` folder, an icon, and the shortcut: a `.lnk` on Windows, a
`.desktop` file on Linux (it opens a terminal, so the fleet's log and warnings show), a `.command` on macOS.

When run, the launcher:

1. opens only the Command Center if a fleet already answers on its control port;
2. reads the RCON password from `OSTINATO_RCON_PASSWORD`, or else from the `rcon-password` file, and says so if it
   finds none (the academy needs RCON to kit and place fighters);
3. starts `scripts/start-headless-multi` with the bots, tick threads and RAM above, the server, RCON host and port, the
   dataset folder `headless-bot-logs/pvp/fights` and the fights at once;
4. waits for the control port, starts the benchmark if asked, and opens the Command Center.

The launcher holds no password: the value is read when it runs, and the fleet reads it from its environment, so it is
on no command line either. Names, hosts and ports are checked as for the City shortcut, so no shell character reaches a
script.

## Shipping the model and autotune in a release

Each release carries the latest trained model and the fleet's autotune in the jar (`src/main/resources/baritone/pvp/`):

- **Model.** With `pvpModel` on and `pvpModelFile` empty, the client loads the bundled model. A model trained on other
  features than the build reads is refused (the build's test `PvpBundleTest` fails), so a stale bundle cannot ship.
- **Autotune.** A player with no `baritone/autotune.txt` yet starts from the bundled one. The fleet learns in the spsa
  mode, so the bundled values are in force with `pvpAutotune` on and `pvpAutotuneMode spsa`. A player's own file
  always wins; `#pvp tune reset` goes back to the code's baselines, and deleting the file goes back to the bundle.
- **Defaults are unchanged**: `pvpModel` and `pvpAutotune` stay off.

Before tagging a release, bundle the last finished run:

```
python3 tools/academy/bundle.py --tune <run>/<last part>/tune/autotune.txt \
    --model <run>/<part>/cells/<last train cell>/gate.bin --source "academy run <runId> (build <commit>)"
./gradlew test --offline -q --tests 'baritone.process.PvpBundleTest'
```

The fleet learns under kit labels when a plan sets `kitContexts`, and a client has none, so `bundle.py` writes each
plain context a client looks up (`sword/player`, `sword+axe+shield/player@1`, ...) from the most trained matching
context, labelled or not, with the same lag band. `bundle.json` says where every value and the model came from.

## Watching the model in game

With `pvpModel` on, a **Model** card sits beside the Autotune card while `#pvp` fights (setting `renderModelHud`,
on by default; it shares `acsHudAnchor`, `acsHudOpacity` and `acsHudScale`). The header shows the model in force
(`<bundled>` or the file's name), the probability a stage needs to start, and the lag band. Below that is the network
itself, left to right:

![The Model card (mock-up drawn from its layout; cells and stages from the bundled model on a recorded tick)](images/model-hud.png)


- the inputs (violet when below their training mean);
- each hidden layer as an 8×8 grid, lit by how strongly each unit fires;
- the stages as a 4×4 grid, lit by probability on a log scale.

Lines join the strongest units of one layer to the strongest of the next. The stage that acted is outlined. A stage
the model held back is red, and one under the threshold is dim. Under the grids are the acted stage and the next
most likely ones, then key caps for the keys the client sent this tick (W A S D, jump, sprint, sneak, attack, use).
The footer shows how often the model held a stage back over the last 100 ticks it was asked, and the decision taken.
The card only reads; nothing it shows feeds back into a decision.

## Output

Each run writes these files under `dir/<runId>/`:

| File | Contents |
|---|---|
| `plan.json` | the request as sent |
| `cells/<cell>/results.jsonl` | one line per match: format, sides, kits, winner, elimination order, fight length, `kitMissing`, `adminErrors`, `modelSide` |
| `cells/<cell>/gate.bin`, `train.log` | training cells only |
| `cells/<cell>/tune/` | tuning cells only |
| `matrix.jsonl` | one summary line per cell |
| `report.md` | the cell table, the kit × format matrix, matchups, model evaluation and the kit check |

Cell ids look like `c012-fight-2v2v2-sword.diamond_iron`. Dataset fights are written under
`<logdir>/<bot>/dataset/<runId>/<cell>/`, with `"tag"` in the manifest. The trainer's `--tag <runId>` selects the whole
run.
