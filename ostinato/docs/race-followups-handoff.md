# Race follow-ups handoff

Updated: 12:56 PM America/Phoenix (MST), 25 Nov 2026
Branch: swarm/race-followups in worktree C:\Users\<user>\Documents\MinecraftDev\race-fu-wt
Base: Hy4 swarm/race-collector edc306799 (off main 8cb2b1315, Ostinato v1.29.0)
Local commits only. Do not push unless the user approves.

## Live interact proof — int-p8 PASS

- When: 12:54:28-12:55:16 America/Phoenix, GATE END 12:55:31
- Bot Cedar, Paper 26.3 + Grim 2.3.75, port 25593 / rcon 25599, muted client at 2600,40, no focus
- Command: #train every_block_item checklist
- Result: **21/21 interact**, failures=0, time=968 ticks, **GRIM 0**, **DEATHS 0**, Health 20.0
- Log: machine-local C:\Users\<user>\Documents\MinecraftDev\swarm-gate-logs\race-fu\int-p8.out
- Harness is a sibling of Hy4's race-gate (Copper/25582). Did not edit race-gate.py, client-gate.py, race-wt, or maze-wt.

Root causes fixed on the way (int-p1..p7): checklist now owns pathing (the collector proxy stays temporary); closeEnough uses the live player position and a 3-block reach; door/bed other half is a valid look target; clicks wait for a settled look and go through ControlInput; a completed break/use is credited even if the crosshair has already left the block; leftover chest/furnace/crafting screens are closed before break/place (ControlInput will not attack through a screen); the gate item replaces hotbar slots so the red bed is not parked in the pack.

Enchant and netherite still have no live runner or game-world proof.


This worktree and branch are this agent's. Do not edit Hy4's 
ace-wt (swarm/race-collector, clean) or maze-wt (swarm/maze-followups, dirty).

## Hy4 survey (read-only, 12:06 PM America/Phoenix)

PC 7b8e2e7 was online. Nothing of Hy4's was running: no java/python/gradle processes, no listeners on 25565-25595. origin/main is still 8cb2b1315. Hy4 pushed nothing (no remotes for either of its branches).

### Race (swarm/race-collector edc306799, worktree 
ace-wt, clean)

Four local commits, Author/Commit vexrypt-rgb, 19 files, +1537/-50 vs 8cb2b1315:

- 144b5e384 9:20 AM — race: add controls-only live every_block_item collector
- 3b8f1a69b 9:39 AM — race: add fixed-seed enchant, netherite, and interaction worlds
- c6c0e6afc 9:44 AM — race: defer to MineProcess so the collector actually mines
- edc306799 10:20 AM — race: register live collector and prove a mining job under Grim

Built: CollectPlan + RaceCollectProcess (priority 1.85, defers to MineProcess) + #train every_block_item run|status|stop, and four fixed-seed TrainingWorld layouts (71006 collect-yard, 71007 enchant, 71008 netherite, 71009 interactions) driven by RaceWorldScript. Those three checklist layouts are an abstract byte-grid harness, not a game world.

Tests: handoff claims 13/13 race tests and a full Ostinato suite with 0 failures in 6m34s (offline). Live: **race-p5 PASS** 10:05:03-10:06:34, muted Copper, #set raceCollectJobs coal_ore, 1/1 job, 2 items, **Grim 0**, time=52, log swarm-gate-logs/rtsl/race-p5.out. Earlier p1-p4 failed (unregistered process, then registry-key normalize). Enchant/netherite/interact have **no game-world live proof**.

Rules: new Java carries // Ostinato: marks (LootPlannerTest later on maze has 0; race files are marked). Live path is MineProcess look + left click, not packets. race-gate is machine-local (swarm-gate-logs/rtsl/race-gate.py), uses Copper at 2600,40, no focus, mutes via the inst-template, port 25582. No 
edfa paths in the committed tree. Handoff lives only at headless-bot-logs/phase3/race-handoff.md (not committed in the repo).

### Maze (swarm/maze-followups de7faaef, worktree maze-wt, dirty — do not touch)

Three local commits, 13 files, +609/-69 vs 8cb2b1315:

- 10a49ef57 10:44 AM — maze: roll natural-looking loot with weighted caps
- e93bac11a 10:55 AM — maze: skip server-claimed cells before claiming
- de7faaef 11:06 AM — maze: add opt-in dry farm room

Offline suites passed at those commits (~5m29s-5m54s). **No live proof** for loot, claim probe, or farm room.

Uncommitted (Hy4 mid-next-item, last test log 11:29 AM): modified MazeFurnishTask.java and ReplantTreesTask.java (62/65), untracked MazePlankBudget.java, MazeReplantClearance.java plus tests, and 	enorclef-targeted-test.log. That targeted TenorClef run **FAILED**: 10 tests, 4 failed (MazePlankBudgetTest.recipesMatchTheCrafts, three MazeReplantClearanceTests). BUILD FAILED in 3m 51s. Leave this tree alone.

Handoff: headless-bot-logs/phase3/maze-handoff.md only.

### Other

Main checkout ostinato-tenorclef is on swarm/legit-mode 7e5ee7349 with untracked LEGIT_MODE_NOTES.md (pre-existing, not Hy4 race/maze). otc-release, schematic-editor-wt, and 
ts-wt were clean at the survey.

## This branch

Because Hy4 already built the collector and the four harness worlds (and proved one Grim 0 mining job), this branch starts the leftover **game-world live checklist**, beginning with the 21 interact steps.

Command: #train every_block_item checklist (then status / stop). RaceChecklistProcess scans a 24-block yard for door, button, lever, chest, furnace, crafting table, and bed; uses, breaks, and places through ControlInput (look, use, attack). A step is credited only when InteractObserver sees a real state or screen change (or sleep, for the bed). The bed's use is last so the player is not asleep for break and place.

Enchant and netherite still have no live runner.

### Proof so far

- Unit tests, 12:19 PM America/Phoenix: 17/17 race tests passed (BUILD SUCCESSFUL in 16s).
- Live Grim interact yard: **int-p8 PASS** 12:54:28-12:55:16 America/Phoenix, Cedar / 25593, 21/21, Grim 0, deaths 0, Health 20. See the section at the top.

### Next

1. Live runners and Grim proof for enchant (table + lapis, screen-click enchant) and netherite (smithing upgrade with template; materials may be test-provisioned if gathering would take hours).
