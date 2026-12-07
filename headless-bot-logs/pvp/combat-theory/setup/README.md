# Setup and benchmark on this container (2026-12-07)

## Machine

4 cores, 15 GB RAM, Linux. The same core count as run 7's machine.

## Server

Paper 26.3 build 273 (sha256 `2279e4e0…1364`, from fill.papermc.io), in a scratch directory outside the repository,
on OpenJDK 25.0.5 (installed with apt: the container had only Java 21).

- `server.properties`: `online-mode=false`, `difficulty=easy`, `enable-rcon=true`, `rcon.port=25576`,
  `server-port=25566`, `max-players=200`, `white-list=false`, flat world, view and simulation distance 6.
  The RCON password is in `~/.ostinato-center/rcon-password` (mode 600), not in the repository.
- Game rules, set over RCON on every keep-alive call: `whitelist off`, `spawn_mobs false`, `spawn_monsters false`,
  `advance_time false`, `advance_weather false`, `time set noon`, `weather clear`.
- No plugins.

This Paper build turns the whitelist on by default. The first fleet start was refused at login ("You are not
whitelisted"), and the bots do not log in again after a refusal, so the fleet had to be restarted.

## Fleet

Started by `ostinato/tools/academy/keepalive.py <config>`: plain `java -cp <classpath>` with the flags of
`scripts/start-headless-multi.sh`, no Gradle daemon. The classpath points at a copy of the build output (a snapshot), so
a rebuild or a test run never changes the classes under a running fleet. Properties: `-Dostinato.rcon.port=25576
-Dostinato.pvp.logdir=<scratch>/fights -Dostinato.spsa.batch=40`, 4 tick threads, 200 ms login stagger.

## Benchmark

```
curl -X POST 127.0.0.1:18085/benchmark/start -H 'Content-Type: application/json' -d '{"from":30,"to":120,"stepBy":15,
  "warmupMs":30000,"sampleMs":60000,"limits":{"cpu":0.85,"serverP95Ms":40,"lateTicks":0.05,"heap":0.8}}'
```

The ladder is capped at 100 bots by the fleet. Kits: `ranked` (all six ranked kits, 1v1). `benchmark.json` is the
full answer.

| bots | fights | host CPU | server avg / P95 (ms) | fleet late ticks | fleet tick work (ms) | heap | pass |
|---:|---:|---:|---|---:|---:|---:|---|
| 30 | 15 | 30% | 8.3 / 12.5 | 0.1% | 7.4 | 3.1% | yes |
| 46 | 23 | 42% | 12.9 / 19.2 | 0.1% | 11.2 | 5.4% | yes |
| 62 | 31 | 46% | 16.3 / 22.9 | 0.1% | 13.7 | 4.7% | yes |
| 78 | 39 | 62% | 23.8 / 34.1 | 1.2% | 21.3 | 6.2% | yes |
| 82 | 41 | 66% | 24.2 / 33.0 | 0.8% | 20.9 | 6.2% | yes |
| 86 | 43 | 73% | 28.2 / **41.9** | 2.8% | 26.5 | 6.7% | no |
| 94 | 47 | 77% | 28.3 / **42.0** | 4.7% | 29.5 | 7.2% | no |

Answer: **82 bots, 41 fights at once**. The server's tick time is the limit on this machine, not the fleet: at 94 bots
the fleet still had 20 ms of its 50 ms tick to spare. The fleet's live heap is 0.6 GB at 82 bots (about 7 MB a bot).

Run 7 used 90 bots and 36 cells at once on a machine of the same size. Here 90 bots would put the server's P95 over
40 ms with every fight in a ranked kit. Training runs use **80 bots and 32 cells at once**: below the answer, because an
academy run adds pad resets and kit commands that the benchmark does not, and a 3 GB fleet heap.
