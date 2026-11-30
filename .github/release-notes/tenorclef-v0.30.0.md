TenorClef v0.30.0 for Minecraft 26.3 (Fabric, Java 25), built against Ostinato v1.30.0 from the same commit. Put
`tenorclef-mc26.3-v0.30.0.jar` and
[Ostinato v1.30.0](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases/tag/ostinato-v1.30.0)'s
`ostinato-mc26.3-unoptimized-fabric-1.30.0.jar` in `mods/`.

- **`@brew` recipe graph and `@potionkit`**: `@brew` brews any standard 26.3 potion (extended, strong, corrupted, splash,
  lingering) from a recipe table generated from the game's own brewing recipes; every stage is read back from the stand.
  `@potionkit` keeps a combat kit stocked. Live fixture: cases A-I. Filling bottles and fetching raw materials is opt-in
  and not yet live-verified.
- **Multi-courier worksite replenishment** (`@replenish ... craft=<cap>`): couriers share a claim ledger so a deficit is
  fetched once, a stalled courier loses its reservation, and a courier can craft only the shortfall. Verified with a
  real two-client fixture.
- **Villager trading**: multi-merchant acquisition with exact component matching, cheapest selection, bounded restock
  wait and an opt-in lectern reroll; live fixture 10/10.
- **New commands**: `@swarm survey` (simulation and unit tests only, not yet run live), `@breed` cow pen husbandry,
  `@teach` / `@demo` teach-by-demonstration, `@shop`, `@road`, `@spawnproof`.

Full notes are in [`tenorclef/CHANGELOG.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/tenorclef-v0.30.0/tenorclef/CHANGELOG.md).
The 1.21.11, 1.21.4 and 1.16.1 jars are unchanged since 0.28.0 and stay in
[vexrypt-rgb/TenorClef](https://github.com/vexrypt-rgb/TenorClef/releases). TenorClef is MIT; Ostinato is LGPL-3.0.
