# Swarm survey (first playable slice)

"Have two scouts survey this marked area and show what remains if one disconnects."

Target runtime: Minecraft Java 26.3, interactive Fabric client swarm. **Nothing here was run on a live client** (see
"What was and was not run").

## Entry point and what was missing

`@swarm acquire` -> `SwarmCoordinator.submit` -> `Scheduler.choose` -> `offer` -> `SwarmWorker` -> `AltoClefExecutor`.
That path already reassigns a whole assignment when its agent disconnects (`SwarmCoordinatorTest.deadAgentWorkGoesToAnotherAgent`),
but `Objective` only knew `ACQUIRE`: nothing in it understood an area, a chunk, partial coverage, claimed/observed/unknown
state or unreachable ground. `ExploreProcess` is an unbounded spiral around one origin over that bot's own cache, so two bots
started apart overlap and never stop at the marked area. No distributed bidding was added; the existing leader-centric path
was enough once it could carry a survey.

## What changed

* `@swarm survey [x1 z1 x2 z2]` (default: the Baritone selection), `@swarm survey status [id]`, `@swarm survey stop [id]`.
  Scouts are ordinary `@swarm join` agents with `CAN_SCOUT`. The area is stored in the player's current dimension.
* `swarm/survey/` (no Minecraft types): `SurveyArea`, `SurveyGrid` (regions at most 8x8 chunks, at most 256 per survey, side
  grows to fit, bigger areas are refused), `SurveyBoard` (the four disjoint states below), `SurveyMetrics`, `SurveyScout`,
  `SurveyCommandSpec`.
* `Objective.SURVEY`: one bounded region = one `Assignment`, through the same scheduler, offer/accept, heartbeat, timeout,
  attempt limit and reassignment code as `acquire`. Idle scouts and open regions are matched one best pair at a time (nearest
  unobserved ground, minus a small penalty for sitting beside another scout's region).
* Protocol: `offer kind=survey ... todo=<mask>` carries only the chunks still unobserved when it is sent; scout -> leader `cov`
  (observed chunks per region, throttled to the heartbeat rate, forced before a result); leader -> scout `upd` (chunks other
  scouts have since seen). `reg` now carries the scout's position so the first offer is placed by distance.
* Coverage = chunks the scout's own client had loaded (`SimpleChunkTracker`) in the survey's dimension. An observation tagged
  with another dimension is refused whole and logged. The leader accepts observations from any live scout, including chunks outside
  the region it holds. Nothing is read from the server or from other clients' worlds.
* Verification: a scout's `SUCCEEDED` is accepted only when the merged board has settled its region; otherwise it is
  `TASK_UNVERIFIED` and the region is retried.

## States a player can read

Per chunk, disjoint: **observed** (seen by a client, never un-seen) / **claimed** (unobserved, inside a region a scout holds) /
**unknown** (unobserved, nobody holds it) / **unreachable** (given up, with a reason). Per region: OBSERVED, CLAIMED, UNKNOWN,
UNREACHABLE. `@swarm survey status` prints the counts, one line per unfinished region (holder, chunks left, reason, tries) and a
map (`#` observed, `c` claimed, `.` unknown, `x` unreachable) when the area is at most 64x32 chunks. `@swarm jobs` shows one line
per survey.

## Failure handling (all bounded)

* Scout disconnects (no heartbeat for `heartbeatTimeoutMs`) or dies: claim released, what it already reported stays observed, only
  the remainder is offered again; the scout is not blamed.
* Scout alive but no new chunk and no movement for `surveyStallMs` (120 s): claim expires, the scout is told to stop and is excluded
  from that region (`SURVEY_CLAIM_EXPIRED`).
* A scout gives up on a target chunk after 2 failed walks (`NO_PATH` or `CHUNK_NOT_LOADED`) and reports `UNREACHABLE:...` with the
  chunks it did see. A region is retried by each other capable scout at most once, never beyond `maxAttempts` (3); then what is
  still unknown is marked unreachable with the whole attempt trail as the reason. Seeing a chunk later settles it as observed.
* `@swarm survey stop` cancels every unfinished region (scouts stop walking); observations are kept.
* Cost follows active regions: at most 4 surveys running, 256 regions each; with no idle scout or no open region the scheduler does
  nothing, and a finished survey costs zero messages per tick (tested).

## Measurements

**Simulated chunk world, not a live fixture.** `SurveySim` is a deterministic chunk grid (8-connected cost-weighted paths, a chunk
is seen when within the view radius, 6) with a ground-truth oracle the swarm code never reads. Arm A runs the real
`SwarmCoordinator` + `SwarmWorker` + `SurveyScout`; arm B is a port of `ExploreProcess.closestUncachedChunks` run independently on
each bot from its own start (defaults: `exploreChunkSetMinimumSize=10`, `worldExploringChunkOffset=0`). Same two bots, same starts at
opposite ends of the marked area, same view radius and movement physics. Duplicate travel: each leg of walking since the previous
chunk-boundary crossing is split by what the newly exposed ring held (in-area chunks seen for the first time vs already seen by
anyone); a leg exposing no in-area chunk is reported separately as off-area travel and is **not** counted as duplicate.

| scenario | arm | t95 (s) | duplicate travel @95% (blocks) | off-area @95% | total @95% |
|---|---|---:|---:|---:|---:|
| open-flat 24x24 | coordinated | 75 | 176 | 0 | 773 |
| | existing explore x2 | 248 | 1189 | 826 | 2778 |
| | (ablation: bounded, uncoordinated) | 143 | 1093 | 0 | 1602 |
| strip 40x10 | coordinated | 36 | 0 | 0 | 370 |
| | existing explore x2 | 281 | 1329 | 1386 | 3144 |
| | (ablation) | 33 | 0 | 0 | 370 |
| river-with-ford 32x24 | coordinated | 68 | 110 | 0 | 711 |
| | existing explore x2 | 178 | 966 | 375 | 1982 |
| | (ablation) | 91 | 467 | 0 | 961 |
| lake-and-hills 28x28 | coordinated | 102 | 114 | 9 | 983 |
| | existing explore x2 | 403 | 1906 | 1122 | 4077 |
| | (ablation) | 227 | 644 | 12 | 1407 |
| forest-half 20x32 | coordinated | 79 | 96 | 0 | 645 |
| | existing explore x2 | 296 | 1191 | 801 | 2571 |
| | (ablation) | 119 | 452 | 0 | 910 |

Medians: duplicate travel 110 vs 1191 blocks (coordinated vs existing), time to 95% 75 s vs 281 s. Target met in the simulation:
lower median duplicate travel, no increase in median time to 95%. Read it with these caveats:

* Much of the gap is that the existing explore has no area bound (it spirals through the surrounding world, see off-area) and
  never knows it is finished. The ablation (bounded, nearest-first, but no leader) isolates coordination: against it the
  coordinated survey has lower duplicate travel in four of five scenarios (median 110 vs 467) and is faster in four of five. On the strip there is
  nothing to coordinate: both have 0 duplicate travel and the ablation is slightly faster (33 s vs 36 s). A single bot (open-flat, 1 bot) also reaches 95% in 164 s vs 502 s for existing explore, for the
  same reason.
* A 12 s heartbeat (the live chat link rate) gives identical results: scouts only interact with the leader at region boundaries,
  where observations are flushed before the result. That is a property of this slice, not proof the link is fast enough live.
* The baseline is my port of the explore algorithm, driven by the same simulated physics; it is not Baritone's pathfinder.

## Failover (simulated, open-flat 24x24, scouts A and B)

Cut A with no goodbye when 42% was observed (t=21 s, A held region 13, leader had merged 216 chunks). The claim stayed until
the heartbeat window ran out: A written off at t=37 s (16 s after the cut, window 15 s). Board then showed observed 288 / claimed 4 /
unknown 284 of 576 with the map and per-region lines. A's unfinished region was offered to B (the unit test `disconnectedScoutsClaimExpiresAndOnlyTheRemainderIsReassigned` checks the
offer holds only what the leader had not yet merged), B finished the survey alone at t=174 s (826 blocks walked after the cut), and the result was
checked against the simulator's ground truth: every chunk the board calls observed was really loaded by a client, the observed set
equals the full area and equals the independently computed feasible set; A's bot did not move after the cut. Lake scenario: 36
chunks no scout can see are marked unreachable with reason `NO_PATH` after at most 2 tries per region, exactly the independently
computed unobservable set; the survey ends and stays quiet.

## What was and was not run

* **Unit tests passed** (55 of 55): the existing `SwarmCoordinatorTest` (19) plus `SurveyBoardTest`, `SurveyCommandSpecTest`,
  `SwarmSurveyTest`, `SurveyFailoverTest`, `SurveyAbTrialTest` (36 new). They were compiled with `javac` against JUnit 1.10.2 console
  because Gradle cannot run in the authoring environment (`maven.fabricmc.net` refused, so no Loom/Minecraft).
* **Live fixture unavailable.** No Fabric client, no Minecraft 26.3, no display, no roster/link in the authoring environment. The
  live pieces (`AltoClefSurveyPort`, the survey branch in `AltoClefExecutor`, the `survey` case in `SwarmCommand`, `cov` routing in
  `SwarmRuntime`) were never run. Every external signature they use was checked by hand against the repo sources (AltoClef,
  SimpleChunkTracker, WorldHelper, Debug, and the baritone.api goal/pathing/selection interfaces), and `AltoClefSurveyPort` was
  type-checked with `javac` against stubs that mirror those signatures. `AltoClefExecutor` and `SwarmCommand` were only
  syntax-checked, because they pull in too much of the mod to stub. `SwarmContextIsolationTest`, `SwarmRuntimeLinkTest` and
  `Phase1AtAdapterTest` need the full TenorClef build and were not run.
* Not claimed: headless mode, older versions, real Baritone pathing, chat-link rate limits, real chunk streaming.
* Not done: a center-app map overlay (center-app is unchanged, still free of Minecraft classes), distributed bidding,
  construction-integrated scouting (out of scope for this slice).

Live run, when a fixture exists: two clients `@swarm join`, the leader `@swarm lead`, mark an area with `#sel`, `@swarm survey`,
watch `@swarm survey status`, kill one client, and compare against `@swarm survey status` after the survivor finishes.

---

# Wave 2: Construction-integrated corridor scouting & 4+ scout scale/bidding benchmark

Player request:
> "Let scouts survey ahead of a build/road corridor to unlock verified chunks for builders, and benchmark whether distributed bidding beats central Scheduler assignment at 4+ scouts with churn."

## Construction-integrated corridor scouting

* **New entry points**:
  * `@swarm survey corridor [x1 z1 x2 z2 [halfWidth]]` — registers a priority frontier corridor (`CorridorFootprint` -> `CorridorJob`) on an enclosing non-closed `SurveyBoard` (reusing an active or already-verified survey in the same dimension, or creating a bounded survey for the corridor's footprint).
  * `@swarm corridor [x1 z1 x2 z2 [halfWidth]]` / `@swarm corridor status [id]` — launches coordinated corridor scouting + a `CAN_BUILD` builder assignment (`Objective.Kind.CORRIDOR_BUILD`, `CorridorBuildTask`, `CorridorBuilder`, live `AltoClefCorridorBuilderPort` strictly via `baritone.api.*`).
  * `@swarm survey mode central|bidding` — switches between the default central Scheduler and the bounded distributed-bidding toggle.
* **Priority frontier ordering & progressive unlock**:
  * `SurveyBoard` tracks per-region `priorityMask` and progression `priorityOrder` (`addPriorityChunks`, `priorityTodo`, `hasPriorityTodo`). Regions with unobserved corridor chunks receive elevated effective priority (`CORRIDOR_REGION_PRIORITY = 10` vs `5`) and break ties by leading progression order so scouts verify the builder's immediate frontier first. Once a region's corridor chunks are observed, its effective priority returns to `5` so scouts move to the next corridor region immediately.
  * `SurveyTask` / `offer` / `upd` carry an optional `prio=<hex>` mask so `SurveyScout` targets corridor frontier cells before non-corridor chunks in the same region.
  * `SwarmCoordinator.publishCorridorUpdates` sends compact, event-driven `upd` notifications (`obs=<ranges> unreach=<ranges> reasons=...`) to the linked builder only when corridor chunk states change (zero per-tick chatter).
  * `CorridorBuilder` never enters or builds an unverified chunk (`blindStalls = 0` by construction); it waits cleanly while frontier chunks are `UNKNOWN`/`CLAIMED`, builds verified chunks progressively as scouts report them, and terminates cleanly with exact unreachable pocket coordinates and reasons once all corridor chunks settle. Wrong-dimension `cov` observations are rejected and never unlock corridor chunks; premature builder `SUCCEEDED` reports are rejected as `TASK_UNVERIFIED`.
* **Rejoin churn fix**:
  * `SwarmCoordinator` tracks each agent's last heartbeat-reported assignment and sends `cancel` for a stale unassigned task before offering a *different* region after reconnect, eliminating false `TASK_REJECTED (busy)` exclusions while preserving repeated-offer resume for the same assignment.

## Fixture A: Construction-integrated scouting (simulated chunk world, view=3, 1 scout + 1 builder)

* **24-chunk road corridor inside a 28×20 background survey** (`CorridorScoutingAcceptanceTest`):
  * Corridor 100% verified at `t = 59.5 s` while background survey was only `32.5%` covered (confirming priority frontier scouting).
  * Builder unlocked and completed its first corridor chunk at `t = 2.5 s` (while scout was still surveying ahead), finishing `24/24` chunks at `t = 106.0 s` with `blindStalls = 0` and `unverifiedBuildAttempts = 0` (`toLead = 244`, `toAg = 36`).
* **Corridor spanning an impassable 12-chunk-wide chasm**:
  * `12/24` reachable chunks verified and built cleanly (`blindStalls = 0`, `unverifiedBuildAttempts = 0`).
  * `12/24` unobservable pocket chunks settled as `UNREACHABLE` with exact reason (`UNREACHABLE:NO_PATHx4`) after bounded retries; `0` messages and `0` ledger events emitted after settlement.

## Fixture B: Scale & distributed-bidding evaluation (4–6 scouts with 2-drop + rejoin churn)

Evaluated Phase 9.1 Central Scheduler (`distributedBidding = false`) head-to-head against a bounded distributed-bidding protocol (`distributedBidding = true`, `cfp`/`bid`/`award`, `bidCandidateLimit = 8`, `bidWindowMs = 2000 ms`, scouts estimating local path cost strictly from their own client-visible `everLoaded` chunks) across 4 four-scout layouts + 1 six-scout stress layout, with `scoutA` dropped at 25% coverage, rejoined +25 s later, and `scoutC` dropped at 50% coverage:

| link delay | layout | mode | cov% | t95 (s) | dup@95 (blocks) | tot@95 | rec1 / rec2 (ms) | assignLat mean/max (ms) | sched CPU (µs) | toLead / toAg |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 ms | open-flat 36x36 (4s) | central | 100.0 | 90.0 | 193 | 1439 | 15500 / 15500 | 0 / 0 | 6.4 | 549 / 44 |
| 0 ms | open-flat 36x36 (4s) | bidding | 100.0 | 119.5 | 489 | 1977 | 15500 / 15000 | 0 / 0 | 223.6 | 682 / 100 |
| 0 ms | river-ford 36x28 (4s) | central | 100.0 | 57.0 | 108 | 787 | 15500 / 15500 | 0 / 0 | 4.1 | 474 / 29 |
| 0 ms | river-ford 36x28 (4s) | bidding | 100.0 | 57.0 | 76 | 818 | 15500 / 15500 | 0 / 0 | 123.0 | 416 / 67 |
| 0 ms | lake-hills-base 32x32 (4s) | central | 100.0 | 133.0 | 787 | 2037 | 15500 / 14500 | 0 / 0 | 4.9 | 664 / 69 |
| 0 ms | lake-hills-base 32x32 (4s) | bidding | 100.0 | 194.0 | 1580 | 2852 | 15500 / 15500 | 0 / 0 | 197.4 | 912 / 160 |
| 0 ms | canyon-passes 40x24 (4s) | central | 100.0 | 81.5 | 168 | 1025 | 15500 / 15000 | 0 / 0 | 3.8 | 420 / 36 |
| 0 ms | canyon-passes 40x24 (4s) | bidding | 100.0 | 83.5 | 217 | 1059 | 15500 / 15000 | 0 / 0 | 164.1 | 484 / 68 |
| 0 ms | ridge-6scout 40x40 (6s) | central | 100.0 | 68.0 | 329 | 1733 | 15500 / 15500 | 0 / 0 | 7.5 | 714 / 71 |
| 0 ms | ridge-6scout 40x40 (6s) | bidding | 100.0 | 83.5 | 685 | 2162 | 15500 / 15500 | 0 / 0 | 201.1 | 841 / 142 |
| 500 ms | **MEDIAN (5 layouts)** | **central** | **100.0** | **87.0** | **268** | — | **13–15.5 s** | **0 / 0** | **2.9–7.0** | **toAg=45** |
| 500 ms | **MEDIAN (5 layouts)** | **bidding** | **100.0** | **104.0** | **453** | — | **13–15.5 s** | **1433 / 3500** | **7.9–18.8** | **toAg=91** |

**Decision**: Central Scheduler wins decisively on 4 of 5 layouts and on overall medians for duplicate travel (`193` vs `489` @ 0 ms; `268` vs `453` @ 500 ms), time to 95% (`81.5 s` vs `83.5 s` @ 0 ms; `87.0 s` vs `104.0 s` @ 500 ms), assignment latency (`0 ms` vs `1433 ms` mean / `3500 ms` max @ 500 ms), scheduler CPU (`3–8 µs`), and leader->agent traffic (`44–45` vs `91–100` messages). Only `river-ford` saw lower duplicate travel with local path-cost bidding (`70–76` vs `108`), at the cost of +14.5 s `t95` on a 500 ms link and >2× messages. We therefore **keep Central Scheduler as the default (`distributedBidding = false`)** and retain bounded distributed bidding behind the opt-in toggle (`cfg.distributedBidding` / `@swarm survey mode bidding`).

## Wave 2 verification status

* **Unit & simulation tests passed**: 69/69 tests in `adris.altoclef.swarm.*` on `:26.3:test` (`SwarmCoordinatorTest` 19, `SwarmSurveyTest` 14, `SurveyBoardTest` 10, `SurveyCommandSpecTest` 5, `SurveyFailoverTest` 5, `CorridorScoutingAcceptanceTest` 5, `SwarmRuntimeLinkTest` 4, `SurveyAbTrialTest` 3, `Phase1AtAdapterTest` 2, `SwarmContextIsolationTest` 1, `SurveyScaleChurnBenchmarkTest` 1), plus `tenorclef/scripts/check-baritone-imports.sh` (`ok`) and `ostinato/center-app` `SourceLintTest` (`BUILD SUCCESSFUL`).
* **Live 26.3 Fabric loopback fixture passed** (`@test swarm_exploration_v2_fixture_exit`, report in `tenorclef/versions/26.3/run/swarm_exploration_v2_fixture_result.txt`): real interactive MC 26.3 client with `renderDistance=2` (`farChunkLoadedBefore=false`) executed `@swarm local`, `@swarm survey corridor`, `@swarm survey status`, `@swarm corridor status`, and `@swarm corridor` through real Baritone `GoalXZ` and `SimpleChunkTracker` (`CASE1_LIVE_CORRIDOR_SCOUT`: `16/16` verified in `10.3 s`, `t95=10s`, `assignLat=0ms`; `CASE2_LIVE_CORRIDOR_BUILD`: `6/6` verified & built, `SUCCEEDED` in `10.5 s`).
* **Multi-client live swarm fixture (4+ separate Fabric clients over LAN/chat link) not run**; multi-scout Fixture A (2-bot concurrent scout+builder) and Fixture B (4–6 scouts with churn) were verified in the deterministic client-visible chunk simulator.
