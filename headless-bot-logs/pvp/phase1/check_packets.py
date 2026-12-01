#!/usr/bin/env python3
"""check_packets.py LOG...: vanilla-client rules over a headless bot's per-bot packet log (HeadlessPacketLog format),
reading events in log order. Rules (from the decompiled 26.3 client):
  - ClientTickEnd once per tick (Minecraft.tick sends it every tick it has a level) and last of the tick's tick-thread packets;
    a teleport answer (AcceptTeleport) is sent when the packet is handled and may follow it
  - at most one movement packet per tick (LocalPlayer.sendPosition); AcceptTeleport is not followed by a PosRot in 26.3
  - every Attack directly followed by Punch, both before the tick's movement packet
  - each look change a whole number of mouse steps (GCD 0.15 deg at sensitivity 0.5) and at most 32 deg per tick
"""
import re, sys, collections, gzip
GCD = 0.15
MOVE = ('Pos', 'PosRot', 'Rot', 'StatusOnly')
def wrap(d):
    d = (d + 180.0) % 360.0 - 180.0
    return d
for path in sys.argv[1:]:
    ticks = collections.OrderedDict()
    for line in (gzip.open(path, "rt", errors="replace") if path.endswith(".gz") else open(path, errors="replace")):
        m = re.match(r't=(-?\d+) (OUT|IN|NOTE) (\S+)(.*)', line.rstrip('\n'))
        if m: ticks.setdefault(int(m[1]), []).append((m[2], m[3], m[4]))
    v = collections.Counter(); bad = collections.defaultdict(list)
    base_yaw = base_pitch = None; attack_ticks = []; max_turn = 0.0; first_tick_end = None
    for t, evs in ticks.items():
        if t < 0: continue
        outs = [(n, r) for d, n, r in evs if d == 'OUT']
        names = [n for n, _ in outs]
        if 'ClientTickEnd' in names and first_tick_end is None: first_tick_end = t
        if first_tick_end is not None:
            v['ticks'] += 1
            if names.count('ClientTickEnd') != 1: bad['tick_end_count'].append(t)
            else:
                after = names[names.index('ClientTickEnd') + 1:]
                if any(n not in ('AcceptTeleport', 'ServerboundClientCommandPacket', 'Pong') for n in after):
                    bad['tick_thread_packet_after_tick_end'].append((t, after))
        moves = [i for i, n in enumerate(names) if n in MOVE]
        if len(moves) > 1: bad['two_move_packets'].append(t)
        v['move_packets'] += len(moves)
        for i, n in enumerate(names):
            if n == 'ServerboundAttackPacket':
                v['attacks'] += 1; attack_ticks.append(t)
                if i + 1 >= len(names) or names[i + 1] != 'Punch': bad['attack_not_followed_by_punch'].append(t)
                if moves and i > moves[0]: bad['attack_after_move_packet'].append(t)
        for d, n, rest in evs:  # in order
            if d == 'IN' and n == 'PlayerPosition':
                v['server_teleports'] += 1
            if d == 'OUT' and n == 'AcceptTeleport':
                mm = re.search(r'yaw=(-?[\d.]+) pitch=(-?[\d.]+)', rest)
                base_yaw, base_pitch = float(mm[1]), float(mm[2])
            if d == 'OUT' and n in MOVE:
                mm = re.search(r'yaw=(-?[\d.]+) pitch=(-?[\d.]+)', rest)
                if not mm: continue
                yaw, pitch = float(mm[1]), float(mm[2])
                if base_yaw is not None:
                    dy, dp = wrap(yaw - base_yaw), pitch - base_pitch
                    for x in (dy, dp):
                        k = round(x / GCD)
                        if abs(x - k * GCD) > 0.0021: bad['off_gcd_grid'].append((t, round(x, 4)))
                    turn = max(abs(dy), abs(dp)); max_turn = max(max_turn, turn)
                    if turn > 32.0 + 0.0021: bad['turn_over_32'].append((t, round(turn, 2)))
                    v['look_steps'] += 1
                base_yaw, base_pitch = yaw, pitch
    gaps = [b - a for a, b in zip(attack_ticks, attack_ticks[1:]) if b - a < 100]
    print(path.split('/')[-1], dict(v), 'max_turn=%.2f' % max_turn,
          'attack_gap_min=%s median=%s' % (min(gaps) if gaps else '-', sorted(gaps)[len(gaps) // 2] if gaps else '-'))
    for k, xs in bad.items():
        print('   VIOLATION', k, len(xs), xs[:6])
    if not bad: print('   no violations')
