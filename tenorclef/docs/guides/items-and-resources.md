# Getting items and resources

## `@get`
```
@get cobblestone 64
@get iron_pickaxe
@get diamond 3, iron_ingot 12     # several targets, comma separated
```
TenorClef resolves the item to a task (mine, smelt, craft, loot…) from its task catalogue and runs it as the
current user task. With more than one target it builds one combined ("squashed") task instead of running
them one after another. A bare name means count 1. If nothing runs, the item is not in the catalogue —
use `@list` to see what is obtainable.

Observed runs on 1.16.1 are tabulated in [OBJECTIVE_RUNS.md](../OBJECTIVE_RUNS.md) (e.g. `get iron_pickaxe`
finished in 110–115 s on a fresh seed, 3 of 3 runs). Those are dated measurements, not guarantees.

### Buying exact items from villagers (26.3 interactive client)
```
@get enchanted_book{mending} 1 max_emeralds=24
@get enchanted_book{mending} 1 max_emeralds=24 wait=120
@get enchanted_book{mending} 1 max_emeralds=24 wait=120 reroll=10
@get enchanted_book{mending} 1 max_emeralds=24 villager=<uuid-or-entity-id> reroll=10 search=16
```
An item with `{...}` components, `max_emeralds=` (alias `budget=`), `villager=`, `search=`, `wait=` or `reroll=`
is bought from villagers through the normal merchant screen instead of being crafted or mined. The bot
surveys every merchant within `search=` blocks (default 32, at most 16 merchants), reads their live offers,
and buys from the cheapest one that sells the exact item (all requested enchantments, within the emerald cap
counted over the whole order). Nothing is bought unless a final live recheck of the offer, price, payment slots
and cap passes, and each purchase is one click that is confirmed against the real inventory afterwards.

- `wait=<seconds>` (default 0 = never wait): if the cheapest eligible merchant is sold out but has its
  workstation nearby, sleep with the screen closed and recheck every `wait/10` s (4 s to 20 s) until it
  restocks or the patience runs out, then fall back to the next eligible merchant.
- `reroll=<n>` (default 0 = never touch a workstation): if no merchant has the item, break and replace the
  lectern of an unlocked novice librarian (level 1, 0 trader XP, no book on the lectern, lectern unambiguously
  theirs) up to `n` times, re-inspecting its offers after each profession rebind. A villager that has been
  traded with, any level above novice, or any lectern another villager might own is refused. If an order is
  cancelled while a lectern is out, the lectern stays in your inventory and the next villager order puts it
  back first.
- Failures spend nothing and say why: `OVER_BUDGET`, `SOLD_OUT`, `RESTOCK_TIMEOUT`, `OFFER_UNAVAILABLE`,
  `NO_ELIGIBLE_MERCHANT` (mixed reasons, each merchant listed), `REROLL_EXHAUSTED`, `REROLL_REFUSED`,
  `REROLL_FAILED`.

Villager acquisition is verified on Minecraft 26.3 only; older version branches compile from the same source
but are not exercised.

## `@xget`
`@xget list` prints the extra catalogue; `@xget <item>` gets an item through it, resolving aliases and
skipping items that do not exist on the current Minecraft version (it warns `not on this client` instead).

## `@goal` — the planner path
```
@goal cobblestone 64      # plan + execute
@goal status              # current goal, status, and each plan step
```
`@goal` uses the planner (`GoalManager` → `PlanRunnerTask`) rather than the plain task catalogue. It reports a
status (RUNNING / SUCCESS / FAILED / CANCELLED), and survives interruption: when Mob Defense takes over it
suspends and resumes the goal instead of cancelling it. A goal that ended is replaced by a fresh one when
you issue the same `@goal` again. This is also what the [swarm](swarm-and-fleet.md) workers run.

## Food
`@food <n>` collects `n` food units, `@meat <n>` meat. Automatic eating is a setting (`autoEat`), and
`minimumFoodAllowed` / `foodUnitsToCollect` control when the bot goes foraging by itself
(see [Settings](settings.md)).

## Handing items over
- `@give <player> <items> [x y z]` — collect the items, then bring them to the player (or the coordinates).
- `@deposit [items]` — put all (or listed) items into a container.
- `@stash x1 y1 z1 x2 y2 z2 [items]` — find a chest inside the box and store the items; no item list
  stores everything that is not equipped or a tool.
- `@equip <items>` — equip. Armor aliases `leather`, `iron`, `gold` expand to the whole set.
- `@inventory` prints everything; `@inventory <item>` returns one count.

## What the bot keeps and discards
Settings `throwawayItems`, `importantItems`, `throwAwayUnusedItems`, `reservedBuildingBlockCount`,
`dontThrowAwayCustomNameItems` and `dontThrowAwayEnchantedItems` decide what is dropped to free inventory
space. `areasToProtect` lists regions the bot should leave alone.
