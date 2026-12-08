# Artificial ping (commit `ddc46ef`)

Fleet started at 05:03:32 UTC on 2026-12-08 on snapshot `e7-ping` (`7f9803a`), 64 bots, with
`-Dostinato.headless.pingMs=0-120`; run 10 restarted on it. Each bot's ping comes from its name
(`HeadlessLatency.pingFor`). Check: every bot's first fight log written after 05:04:33, its `lag band` line, where
`reported=` is the latency the server shows for the bot in the tab list (`ping-check.txt`: bot, ping given, server
reports, band).

- 58 bots had fought. 55 of 58 show the server's figure within 20 ms of the ping given; reported minus given:
  mean +2.6 ms over all 58.
- The other 3 (G32, G33, G36) read 0: they had joined after the server's last latency update, and the tab list starts
  every player at 0.
- The fight's own measure (`CombatLag`, the band the learner keeps its contexts by) puts bots given 5 to 92 ms in
  band 0, 35 to 118 ms in band 1 and 73 to 119 ms in band 2 (the band holds until a fight shows enough hits, so the
  ranges overlap). Before, every fight was in band 0.

Open: at 111 to 118 ms (2.2 to 2.4 ticks of round trip) the fight's measure reads `ticks=1.65` over its local base. Its
constants are marked provisional, never checked against a remote server (`CombatLag.Rules`); a calibration against
known pings is the next step.
