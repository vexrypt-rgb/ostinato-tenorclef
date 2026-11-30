# Every block and every item

Opt-in race circuit `every_block_item`. It extends the training harness and the race recorder from the agent API. It does not run inside pathfinding. With `raceEveryBlockItem` off (the default), `#train` and the default suite stay on the stock circuits, and this package is not asked to read the registry.

The circuit is not in `trainingTasks`. Turning the switch on does not add it to a plain `#train`. Name it.

## What one race covers

1. **Items.** Every item in the item registry, minus the exclusion list below.
2. **Blocks.** Every block that has an inventory item, minus the same list. A block whose item form is air is not a target. That drops portals, fluids, fire, piston heads, moving pistons, and farmland. Water and lava count as the bucket items, not as blocks.
3. **Enchant.** Five checklist steps: `enchanting_table`, `bookshelves` (15 around the table), `lapis`, `levels` (level 30), `enchant` (one enchant applied).
4. **Netherite.** `ancient_debris`, `netherite_scrap`, `netherite_ingot`, `netherite_upgrade_smithing_template`, then `upgrade` (any netherite smithing result).
5. **Interactions.** Place, break, and use for door, button, lever, chest, furnace, crafting, and bed. That is 21 steps (`door.place` through `bed.use`).

Spawn eggs are items, so they are targets. Potion types, enchanted-book variants, and other component data are one registry id each (`potion`, `enchanted_book`). They are not expanded.

Overall progress adds the five stages. A netherite material therefore counts once as an item or block and again when that checklist step is completed. Enchant steps are not completed by obtaining the item. `bookshelves` and `levels` are counts, not ids.

## What is wired

`stone-step` already crafts at a crafting table. A race plays that existing circuit (no `runs.jsonl` row for it) and, when `craftTicks` is set, credits `crafting.use`. Inventory crafts such as `log-planks` do not count. It then plays three authored layouts that credit every enchant, netherite, and interaction step. Time on the race row is the sum of those circuits' ticks. Registry enumeration is not added as ticks.

Everything else is a score hook. `RaceProgress.collectItem`, `collectBlock`, `noteObtained`, and `complete(stage, step)` update the score. Unknown ids are ignored. `noteObtained` also completes a netherite material step when the id is one of the four items. `upgrade` stays explicit.

The checklist layouts are deterministic harness worlds, not game worlds. `enchant-race` places 15 shelves, breaks three stone for 30 levels, mines lapis, and enchants once. `netherite-race` mines four debris and performs four smithing crafts. `interact-race` performs place, break, and use on door, button, lever, chest, furnace, crafting, and bed. Inventory collection itself is the live collector below.

### Live collector

With the switches on, a collection run can be driven in the current world instead of playing the 65-tick stone slice:

```
#train every_block_item run        # start, or continue where the last run stopped
#train every_block_item status     # jobs done, score, and fixture ids still needed
#train every_block_item stop       # release the mine task and restore the speed settings
```

`raceCollectJobs` is an optional comma-separated list of story ids (for example `coal_ore`). Empty means all
1063 jobs. A live gate can seed one ore patch with that family and prove a complete job without a full sweep.

`RaceCollectProcess` walks a pure `CollectPlan`: one real `#mine` job per block family, using the normal `MineProcess` (real look and left click), then walks to nearby drops so they enter the inventory. It reads the inventory every tick into `RaceProgress`, so a restart continues from what the player actually holds. While it runs it owns `blockPlacementPenalty`, `blockBreakAdditionalPenalty`, and `costHeuristic`; `stop` and the finish path restore them.

A family job ends on its first representative. Its other ids, and every id no mineable block yields, are listed as **harness fixtures** by `status`. The harness seeds those server-side with `give`; the client never fabricates an item or writes a packet for them. When a live run exists, its score is the one written to `races.jsonl` by `#train every_block_item`.

Seed `71006` is also the id written on the race row; it now resolves to the authored `collect-yard` layout. Alongside it: `71007` enchant, `71008` netherite, `71009` interactions. None is in the default suite.

### Live interact checklist

The three authored layouts remain an abstract harness (a byte grid). In a real world, after the server seeds a small interact yard, this command walks it through player controls and credits a step only when the block or a matching screen actually changes:

```
#train every_block_item checklist
#train every_block_item status
#train every_block_item stop
```

The yard is seven floor props a player can use, break, and place: door, button, lever, chest, furnace, crafting table, and bed. The bed's use step is last so the player is not asleep for break and place. Clicks go through `ControlInput` (look, use, attack). Enchant and netherite still need game-world fixtures and have no live runner yet.

## Exclusion list

A target is dropped when its path (the part after `:`) is one of these. `light` does not drop `light_blue_wool`. `barrier` does not drop `barrel`. The same paths apply to mod namespaces.

Air: `air`, `cave_air`, `void_air`.

Unobtainable or creative-only blocks: `bedrock`, `barrier`, `reinforced_deepslate`.

Command: `command_block`, `chain_command_block`, `repeating_command_block`, `command_block_minecart`.

Structure: `structure_block`, `structure_void`, `jigsaw`.

Spawners and vaults: `spawner`, `trial_spawner`, `ominous_trial_spawner`, `vault`, `ominous_vault`.

Portals: `end_portal`, `end_portal_frame`, `end_gateway`, `nether_portal`.

Technical: `light`, `moving_piston`, `piston_head`.

Creative and dev items: `debug_stick`, `knowledge_book`, `petrified_oak_slab`, `test_block`, `test_instance_block`.

Blocks with no inventory item are also dropped, even when the path is not in this list.

## How to run one race

In game, both switches have to be on. `trainingTask` gates `#train`. `raceEveryBlockItem` gates this circuit.

```
#set trainingTask true
#set raceEveryBlockItem true
#train every_block_item
```

Headless, from the repository (the property is the switch; there is no settings file):

```
-Dostinato.raceEveryBlockItem=true
```

`TrainingMain` args are `[outDir] [suite|legit|full|every_block_item] [circuit] [modelId] [modelFile]`.

```
build/race every_block_item
```

`legit` still only changes the stone-step slice. The full collection is not played in either mode.

While the switch is off, `#train every_block_item` prints `raceEveryBlockItem is off`. A default suite run does not enumerate the registry and does not write `races.jsonl`.

## Scoring format

The race appends one JSON line to `{outDir}/races.jsonl` through `JsonlRaceRecorder`. There is no API-key field. Stock training files (`runs.jsonl`, `runs.csv`, buckets, `path-signals.jsonl`) are not written for this circuit.

```json
{"runId":"every_block_item-71006-FULL-heuristic","hypothesis":"collect every block and every item","agent":"harness","provider":"local","model":"heuristic","metrics":{"circuit":"every_block_item","collected":"1","total":"1812","progress":"1/1812","timeTicks":"65","failures":"0","stage.items":"0/1400","stage.blocks":"0/380","stage.enchant":"0/5","stage.netherite":"0/5","stage.interact":"1/21","credited":"crafting.use"},"outcome":"incomplete"}
```

The numbers above are the shape, not a frozen registry size. `collected` and `total` are the sums of the five stages. `outcome` is `pass` only when `collected == total` and `failures` is 0. Otherwise it is `incomplete`. `credited` lists checklist steps that completed (enchant, netherite, interactions), not every item id. A foundation run credits `crafting.use` and leaves the other stages at 0.

`#train` prints the same summary after `progress=`.

## Worlds

The four race layouts are fixed-seed byte grids in `TrainingWorld`, not Minecraft world folders. Cleanup is unchanged: `RaceWorldCleanup` deletes direct children named `race_*`, `hyp_*`, or `agentrun_*` only when `ostinato-race-root.txt` is present, and it keeps `vexflat` (any name starting with that), `pk_*`, `pkrun_*`, `SigilTest`, and `gs_world`.

| Seed | Circuit | Scores |
| --- | --- | --- |
| 71006 | `collect-yard` | sample props for the live collector's seed |
| 71007 | `enchant-race` | `enchanting_table`, `bookshelves`, `lapis`, `levels`, `enchant` |
| 71008 | `netherite-race` | debris, scrap, ingot, template, `upgrade` |
| 71009 | `interact-race` | 7 families × place/break/use |

Overnight A/B races use the same recorder and the same cleanup. They are off unless `overnightRaces` is on. See [overnight.md](overnight.md).

## Pathfinding

Nothing under `baritone.pathing` references this circuit. The registry scan runs only after the switch is on and the circuit is named. The Pi search heap is unchanged.
