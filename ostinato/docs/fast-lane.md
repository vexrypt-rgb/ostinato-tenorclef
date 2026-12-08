# Fast lane

The fast lane trains the PvP bots faster than the real-time Paper server lets them. It may tune and train, but nothing
it produces counts until it is confirmed on Paper: a validate stage against baselines for the autotune, an eval stage
for the model. `tools/academy/bundle.py` builds only from Paper-confirmed results.

## Stage 1: the vanilla server in-process

`--server inprocess` runs vanilla 26.3's own dedicated server inside the fleet JVM, the way singleplayer runs its
integrated server. There is no Paper and no TCP. The bots join over in-memory channels, and the server ticks as fast as
the CPU allows. Every bot ticks exactly once per server tick (lockstep). The academy runs on top unchanged.

### Running it

From the fleet's classpath (the `runHeadlessMulti` task, or a classpath file as keepalive uses):

```
java -Xmx5g -XX:+UseG1GC -Djava.awt.headless=true -Dostinato.runMode=headless --enable-native-access=ALL-UNNAMED \
    -Dostinato.pvp.logdir=$R/fights -cp "$(cat headless.cp)" baritone.headless.HeadlessMultiLauncher \
    --server inprocess --arena-dir $R/arena-server --bots 64 --prefix G --no-stdin --control-port 18085 \
    --seconds 14400 --config-root $R/config
```

Send plans to `POST /academy/start` exactly as for Paper (see [combat-academy.md](combat-academy.md)).

| Option | Default | Notes |
|---|---|---|
| `--server remote\|inprocess` | `remote` | `remote` is the old behaviour: `--host`/`--port`, RCON |
| `--arena-dir <dir>` | `arena-server` | the server's own directory: `server.properties`, `world/` |
| `--arena-rule <command>` | no mobs, no daylight or weather cycle, noon, clear | run once at boot; repeatable; any given replaces the defaults |
| `--arena-prop <k=v>` | | a `server.properties` override; repeatable |

The arena's `server.properties` merges, later winning, as follows:

1. the arena defaults: offline, flat, easy, no structures, view and simulation distance 6, no compression, watchdog
   and pause-when-empty off;
2. the file already in `--arena-dir`;
3. `--arena-prop`.

`server-ip=127.0.0.1`, `server-port=0`, RCON, query and the management server are always forced off. The TCP listener
vanilla opens at start-up is closed straight away, so nothing outside the JVM can reach the arena. The boot runs
`save-off` and the arena rules. At exit the fleet prints the lockstep counters:
`[multi] arena: rounds=… barriers=… stalls=… gameMs=…`. A non-zero `stalls` means a round went on without a quiet
wire.

With keepalive, set `"server": "inprocess"` (see `tools/academy/keepalive.inprocess.example.json`). Paper is then
neither started nor checked, no RCON password is needed, and the `arena` section gives `dir`, `rules` and
`properties`.

### How a tick runs

`ArenaServer` extends vanilla's `DedicatedServer`. Only its boot, its memory acceptor and its wait for the next tick
are its own; game logic, packet handling and commands are the server's. Instead of sleeping to the next 50 ms, the
server thread runs one lockstep round (`ArenaLockstep`) after each server tick T:

1. the timed tasks due at T: the academy's and arena's steps, on game time;
2. the wire settles: every packet the server flushed during T reaches its bot's end of the link;
3. each link lets through the server packets due by T (its ping), and the wire settles again;
4. every bot ticks once (`HeadlessTickScheduler.tickOnce`): it handles what reached it, then acts;
5. each link lets through the bot packets due by T, and the wire settles, so the server's tick T+1 starts with them
   queued, as a real server holds a client's packets from the last 50 ms;
6. the links open round T+1.

"Settles" means barriers on every netty loop until each link has read everything flushed into it and nothing moved
across the last barrier. After 2000 barriers the round gives up, counts a stall and goes on.

The academy's clock is game time: the first round's wall time plus 50 ms a tick (`InProcessHost`). Commands go to the
server directly (`InProcessAdmin`, through vanilla's RCON console source, so the replies read as over RCON). A batch
issued from a timed task runs inline on the server thread; a batch from elsewhere is one server task.

### Ping

`-Dostinato.headless.pingMs` works as on Paper but in whole ticks: the round trip is rounded to the nearest tick, and
the odd tick goes inbound. For example, 80 ms is 2 ticks (1 down, 1 up), 150 ms is 3 ticks (2 down, 1 up), and 20 ms
is none. The delay is held at the wire end of the bot's connection (`LockstepLink`), as `HeadlessLatency` holds it
over TCP.

On top of the ping, `--arena-jitter <p>` (default 0.25) holds a whole round's packets one tick longer, each way, with
chance p, from a random stream seeded by `--arena-seed <n>` (default 0) and the bot's name. Order within a link is
kept. This stands in for the arrival jitter between a real client's clock and the server's: over TCP a packet sent just
before a server tick sometimes lands just after it. Without it, two mirrored bots see each other at exactly the same
phase every tick, and in uhc they fell into the same shield-down / axe-swap / sword-swap loop round after round: 23 of
60 fights ran out the clock, against none on Paper. At 0.25 all 60 were decided. `--arena-jitter 0` gives exact
lockstep.

### What is the same

- The server is vanilla 26.3's own code.
- The bots are the same `HeadlessBot`s, with the same login and packets. Vanilla's memory pipeline still encodes and
  decodes every packet both ways: its placeholder codecs become the real ones at each protocol switch. So a bot reads
  the same quantized values as over TCP.
- Client packets are handled at the start of the server's next tick, as on a real server.
- Movement, reach and the other checks stay on: `isSingleplayerOwner` is false on a dedicated server.

### Known differences

These come from vanilla's memory-connection paths or from lockstep:

- No compression or encryption. Offline mode has none either way.
- Chunks are sent without the client-acknowledged batch rate limit, which affects only how soon terrain arrives at
  join.
- A packet handler that throws crashes the server; vanilla treats a memory connection as the owner's. Over TCP that
  one player would be kicked.
- Ping is whole ticks. Jitter is whole ticks too, at most one each way, per round rather than per packet.
- The academy's `durationMs` and fight lengths are game time (50 ms a tick), not wall time. Compare throughput on
  wall time.
- Some timers read wall time and so run slow against game time:
  - the server's keep-alive and tab-list ping;
  - the item pickup "taken recently" window.

  Nothing a bot decides reads them.
- Vanilla, not Paper. Paper's own changes are absent. That is why results must be confirmed on Paper.
- The player-list files (`ops.json`, `whitelist.json`, `banned-*.json`) are written to the working directory, as a
  dedicated server writes them.
- The machine benchmark is refused: it measures a real-time server's tick budget, and lockstep has none.

### Tests

`src/test/java/baritone/headless/inprocess/` covers the following:

- What a bot sees on its tick, and when the server sees what the bot sent, over real in-memory channels, with and
  without ping.
- Jitter: none at p = 0, every round at p = 1, at most one extra tick on top of ping, never reordered, seeded per
  link.
- Stalls being counted instead of hanging.
- Timed tasks on game time.
- The properties merge.

`tools/academy/test_keepalive.py` covers keepalive's two modes.

Measured numbers are in `headless-bot-logs/pvp/fast-lane/`.
