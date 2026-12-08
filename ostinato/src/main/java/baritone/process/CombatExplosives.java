package baritone.process;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.input.Input;
import static baritone.process.CombatGeometry.*;

/**
 * Crystal and anchor PvP, and the blast reads that go with them: which explosion to set off or defuse, where to
 * lay the block that stages one, and whether one is near enough to hurt. The process owns the fight; this
 * only drives the hands through {@link Hands} and keeps its own idle/back-off counters.
 */
final class CombatExplosives {
    /** What the process does for us: pick a hotbar slot, turn toward a point, click an entity, hold a movement key. */
    interface Hands {
        boolean select(Player me, int slot);
        void look(Vec3 at);
        boolean hit(Player me, Entity e);
        void key(Input in);
    }

    private final IPlayerContext ctx;
    private final CombatInventory inv;
    private final CombatAim aimer;
    private final Hands hands;
    private LivingEntity target; // set on each crystal() call; worth() and the scans read the fight's target from it
    private boolean crystalFight;
    private int backingOff;

    CombatExplosives(IPlayerContext ctx, CombatInventory inv, CombatAim aimer, Hands hands) {
        this.ctx = ctx;
        this.inv = inv;
        this.aimer = aimer;
        this.hands = hands;
    }

    /** True while a crystal or anchor fight is on, so the process keeps a totem in the offhand and eats earlier. */
    boolean fighting() {
        return crystalFight;
    }

    /**
     * Crystal PvP: break the crystal that hurts the target most, else put a crystal on obsidian where it does,
     * else lay obsidian beside the target's feet. Anything that would hurt us more than it, or pop us, is skipped.
     */
    boolean crystal(Player me, LivingEntity target) {
        this.target = target;
        // a ray the foe's body blocks never clicks, and a stall here froze the whole fight: no swing for a while, let melee have it
        // a swing is not progress (a refused click swings too): the foe losing health is
        float tgHp = baritone.health.Hp.total(target); // Ostinato: estimated health
        if (tgHp < crystalTgHp - 0.1f) crystalIdle = 0;
        else if (crystalIdle < 400) crystalIdle++;
        crystalTgHp = tgHp;
        if (crystalIdle > 40 && crystalIdle < 100) {
            crystalFight = true;
            mark("@idle");
            return false;
        }
        if (crystalIdle >= 100) crystalIdle = 30;
        return crystalWork(me);
    }

    private int crystalIdle;
    private float crystalTgHp;

    /**
     * Which branch the crystal and anchor play took this tick, for the fight log's decision column only (not the
     * dataset): "crystal" was half the ticks of the crystal mirrors and the logs could not say what it was doing.
     */
    private String note = "";

    /** Adds to the note; a tick whose note nobody read (no fight log row) starts it over rather than let it grow. */
    private void mark(String s) {
        note = note.length() > 40 ? s : note + s;
    }

    /** This tick's branch note, cleared as it is read. */
    String note() {
        String n = note;
        note = "";
        return n;
    }

    /**
     * Room to work: a crystal goes on a block beside the target, and with the two of us inside 1.8 of each other that
     * block is under one of us or behind its body (ranked-kits-2: under 1 block on 25% of the crystal ticks). Step back,
     * facing what we are setting up; true if a key went down, else the process steers as it always does.
     */
    boolean space(Player me, LivingEntity target) {
        if (horizontalBoxDist(me, target) >= 1.8 || !me.onGround()) return false;
        mark("@back");
        hands.key(Input.MOVE_BACK);
        return true;
    }

    private boolean crystalWork(Player me) {
        crystalFight = inv.slotOf(me, Items.END_CRYSTAL) >= 0 || inv.slotOf(me, Items.RESPAWN_ANCHOR) >= 0 || !ctx.world().getEntitiesOfClass(EndCrystal.class, me.getBoundingBox().inflate(8)).isEmpty();
        // An anchor already down is one click from going off (or one to charge, or one to get clear of); after that the
        // crystals, two clicks a blast once the obsidian is down; a new anchor (three clicks, used up) only when no
        // crystal play is open. ranked-kits-2's crystal fights held an anchor on 60% of their crystal ticks.
        if (anchorUse(me)) return true;
        if (crystals(me)) return true;
        return anchorBuild(me);
    }

    private boolean crystals(Player me) {
        if (inv.slotOf(me, Items.END_CRYSTAL) < 0 || me.distanceTo(target) > 7) return false;
        float myHp = me.getHealth() + me.getAbsorptionAmount();
        EndCrystal hitIt = null;
        float best = 0;
        Vec3 hitAt = null;
        for (EndCrystal c : ctx.world().getEntitiesOfClass(EndCrystal.class, me.getBoundingBox().inflate(6))) {
            if (exactReach(me, c) > REACH) continue;
            float score = worth(me, c.position(), myHp);
            if (score <= best) continue;
            Vec3 at = breakPoint(ctx.world(), me, c);
            if (at == null) continue; // a body or a block covers it: the click would land on that, not on the crystal
            best = score;
            hitIt = c;
            hitAt = at;
        }
        if (hitIt == null && inv.slotOf(me, Items.OBSIDIAN) >= 0) {
            // a crystal that would hurt us and that we won't pop: wall it off at leg height
            EndCrystal danger = null;
            float worst = 6;
            for (EndCrystal c : ctx.world().getEntitiesOfClass(EndCrystal.class, me.getBoundingBox().inflate(6))) {
                float d = blast(me, c.position(), 12);
                if (d >= worst) { worst = d; danger = c; }
            }
            if (danger != null && shield(me, danger.blockPosition())) {
                mark("@wallC");
                return true;
            }
        }
        if (hitIt != null) {
            // The look and the aim check take the same point. The look went to the crystal's foot and the check to its
            // box centre, a block higher: 15-20 degrees apart two or three blocks off, so the 6 degree check never
            // passed and the crystal was never hit (crystal-break before: 11964 of 21610 ticks "hit~", no swing).
            hands.look(hitAt);
            boolean aimed = aimer.aimedAt(me, hitAt, 6f);
            mark(aimed ? "@hit" : "@hit~");
            if (aimed) hands.hit(me, hitIt);
            return true;
        }
        Level w = ctx.world();
        BlockPos base = null;
        best = 0;
        BlockPos t = target.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(t.offset(-3, -2, -3), t.offset(3, 1, 3))) {
            if (!w.getBlockState(p).is(Blocks.OBSIDIAN) && !w.getBlockState(p).is(Blocks.BEDROCK)) continue;
            if (!w.isEmptyBlock(p.above()) || !w.getEntities(null, new AABB(p.above())).isEmpty()) continue;
            Vec3 at = Vec3.atBottomCenterOf(p.above());
            if (me.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > 4.5 || me.getEyePosition().distanceTo(at.add(0, 1, 0)) > REACH + 0.8) continue;
            if (clickPoint(me, p) == null) continue; // the foe's body or a block is in front of its top face: the click never lands
            float score = worth(me, at, myHp);
            if (score > best) {
                best = score;
                base = p.immutable();
            }
        }
        if (base != null) {
            mark("@put");
            return place(me, Items.END_CRYSTAL, base);
        }
        if (inv.slotOf(me, Items.OBSIDIAN) < 0) return false;
        BlockPos floor = null;
        best = 0;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (BlockPos p : new BlockPos[]{t.relative(d), t.relative(d).below()}) {
                if (!w.getBlockState(p).canBeReplaced() || w.getBlockState(p.below()).canBeReplaced()) continue;
                if (!w.getEntities(null, new AABB(p)).isEmpty() || me.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > 4.5) continue;
                if (clickPoint(me, p.below()) == null) continue;
                float score = worth(me, Vec3.atBottomCenterOf(p.above()), myHp);
                if (score > best) {
                    best = score;
                    floor = p.below();
                }
            }
        }
        if (floor == null) return false;
        mark("@obs");
        return place(me, Items.OBSIDIAN, floor);
    }

    /**
     * Anchor PvP (overworld), with anchors already down: blow a charged one that hurts the target, else charge one near
     * it with glowstone, else wall off or step back from a charged one that would hurt us. Only anchors whose top face the
     * crosshair reaches are clicked. {@link #anchorBuild} puts new ones down.
     */
    private boolean anchorUse(Player me) {
        if (inv.slotOf(me, Items.RESPAWN_ANCHOR) < 0 && inv.slotOf(me, Items.GLOWSTONE) < 0 || me.distanceTo(target) > 7) return false;
        Level w = ctx.world();
        float myHp = me.getHealth() + me.getAbsorptionAmount();
        BlockPos t = target.blockPosition(), boom = null, charge = null, backOff = null;
        float bestBoom = 0, bestCharge = 0, bestBack = 0;
        for (BlockPos p : BlockPos.betweenClosed(t.offset(-3, -1, -3), t.offset(3, 2, 3))) {
            if (!w.getBlockState(p).is(Blocks.RESPAWN_ANCHOR) || me.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > 4.5) continue;
            Vec3 at = Vec3.atCenterOf(p);
            boolean reachable = clickPoint(me, p) != null;
            float score = worth(me, at, myHp, 10), dmg = blast(target, at, 10);
            boolean charged = w.getBlockState(p).getValue(RespawnAnchorBlock.CHARGE) > 0;
            if (!charged && score > 0 && reachable) {
                // charging hurts nobody, so charge anything that would hurt the target
                if (dmg > bestCharge) { bestCharge = dmg; charge = p.immutable(); }
            } else if (charged && score > bestBoom && reachable) {
                bestBoom = score;
                boom = p.immutable();
            } else if (score <= 0 && blast(me, at, 10) >= 8 && blast(me, at, 10) > bestBack) {
                bestBack = blast(me, at, 10); // theirs or ours, it can go off in our face
                backOff = p.immutable();
            }
        }
        if (boom != null) {
            int slot = -1;
            for (int i = 0; i < 9; i++) {
                Item it = me.getInventory().getItem(i).getItem();
                if (it != Items.GLOWSTONE && it != Items.RESPAWN_ANCHOR) { slot = i; break; }
            }
            if (slot < 0) return false;
            mark("@boom");
            if (!hands.select(me, slot)) return true;
            return click(me, boom);
        }
        if (charge != null && inv.slotOf(me, Items.GLOWSTONE) >= 0) {
            mark("@charge");
            if (!hands.select(me, inv.slotOf(me, Items.GLOWSTONE))) return true;
            return me.getMainHandItem().getItem() == Items.GLOWSTONE && click(me, charge);
        }
        // a charged anchor that would hurt us: wall it off at leg height, which is where most of the blast lands
        if (backOff != null && shield(me, backOff)) {
            mark("@wallA");
            return true;
        }
        backingOff = backOff == null ? 0 : backingOff + 1;
        // a charged anchor that would hurt us too much from here: step away, then blow it (unless a wall keeps us pinned)
        if (backOff != null && backingOff < 40) {
            mark("@away");
            hands.look(Vec3.atCenterOf(backOff));
            hands.key(Input.MOVE_BACK);
            return true;
        }
        return false;
    }

    /** No crystal play is open: put a new anchor down where it would hurt the target, to charge and blow next. */
    private boolean anchorBuild(Player me) {
        if (inv.slotOf(me, Items.RESPAWN_ANCHOR) < 0 || inv.slotOf(me, Items.GLOWSTONE) < 0 || me.distanceTo(target) > 7) return false;
        Level w = ctx.world();
        float myHp = me.getHealth() + me.getAbsorptionAmount();
        BlockPos t = target.blockPosition();
        BlockPos spot = null;
        float best = 0;
        // not just beside them: a target down a one-wide hole has no free side, only the rim
        for (BlockPos q : BlockPos.betweenClosed(t.offset(-2, -1, -2), t.offset(2, 2, 2))) {
            {
                BlockPos p = q.immutable();
                if (!w.getBlockState(p).canBeReplaced() || w.getBlockState(p.below()).canBeReplaced()) continue;
                if (!w.getEntities(null, new AABB(p)).isEmpty() || me.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > 4.5) continue;
                if (clickPoint(me, p.below()) == null) continue;
                float score = worth(me, Vec3.atCenterOf(p), myHp, 10);
                if (score > best) { best = score; spot = p; }
            }
        }
        if (spot == null) return false;
        mark("@anchor");
        return place(me, Items.RESPAWN_ANCHOR, spot.below());
    }

    /** A charged anchor or a crystal close enough to hurt: 27 ticks of chewing beside one is how a bite becomes a death. */
    boolean blastThreat(Player me) {
        if (me.getHealth() <= 4) return false; // nothing left to lose by eating
        Level w = ctx.world();
        for (EndCrystal c : w.getEntitiesOfClass(EndCrystal.class, me.getBoundingBox().inflate(8))) {
            if (blast(me, c.position(), 12) >= 6) return true;
        }
        BlockPos f = me.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(f.offset(-6, -3, -6), f.offset(6, 3, 6))) {
            if (w.getBlockState(p).is(Blocks.RESPAWN_ANCHOR) && w.getBlockState(p).getValue(RespawnAnchorBlock.CHARGE) > 0
                    && blast(me, Vec3.atCenterOf(p), 10) >= 6) return true;
        }
        return false;
    }

    /**
     * An explosive next to our feet that we did not set up: a primed TNT, a charged anchor or a crystal that would hurt.
     * Null if none, or while a crystal or anchor fight of our own is on (staging those needs the proximity).
     */
    Vec3 hazard(Player me) {
        if (crystalFight) return null;
        Level w = ctx.world();
        Vec3 feet = me.position();
        Vec3 worst = null;
        double best = 3.2;
        for (Entity e : w.getEntitiesOfClass(Entity.class, me.getBoundingBox().inflate(3.2))) {
            boolean bomb = e instanceof PrimedTnt || e instanceof EndCrystal && blast(me, e.position(), 12) >= 4;
            double d = e.position().distanceTo(feet);
            if (bomb && d < best) { best = d; worst = e.position(); }
        }
        BlockPos f = me.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(f.offset(-3, -2, -3), f.offset(3, 2, 3))) {
            var st = w.getBlockState(p);
            double d = Vec3.atCenterOf(p).distanceTo(feet);
            if (d < best && st.is(Blocks.RESPAWN_ANCHOR) && st.getValue(RespawnAnchorBlock.CHARGE) > 0 && blast(me, Vec3.atCenterOf(p), 10) >= 4) { best = d; worst = Vec3.atCenterOf(p); }
        }
        return worst;
    }

    /** Put a block in the cell between our feet and {@code threat} so the explosion's rays hit it instead of our legs. */
    boolean shield(Player me, BlockPos threat) {
        Item block = inv.slotOf(me, Items.OBSIDIAN) >= 0 ? Items.OBSIDIAN : inv.slotOf(me, Items.COBBLESTONE) >= 0 ? Items.COBBLESTONE
                : inv.slotOf(me, Items.RESPAWN_ANCHOR) >= 0 ? Items.RESPAWN_ANCHOR : null;
        if (block == null) return false;
        BlockPos feet = me.blockPosition();
        int dx = Integer.signum(threat.getX() - feet.getX()), dz = Integer.signum(threat.getZ() - feet.getZ());
        Level w = ctx.world();
        for (BlockPos c : new BlockPos[]{feet.offset(dx, 0, dz), feet.offset(dx, 0, 0), feet.offset(0, 0, dz)}) {
            if (c.equals(feet) || c.equals(threat) || !w.getBlockState(c).canBeReplaced() || w.getBlockState(c.below()).canBeReplaced()) continue;
            if (!w.getEntities(null, new AABB(c)).isEmpty() || me.getEyePosition().distanceTo(Vec3.atCenterOf(c)) > 4.5) continue;
            if (clickPoint(me, c.below()) == null) continue;
            return place(me, block, c.below());
        }
        return false;
    }

    /** Right-click the top face of a block with whatever is in hand. */
    boolean click(Player me, BlockPos on) {
        Vec3 face = clickPoint(me, on);
        if (face == null) face = Vec3.atCenterOf(on).add(0, 0.5, 0);
        hands.look(face);
        if (ctx.combatInput().crosshairOnBlock(on)) {
            mark("-use");
            ctx.combatInput().pressUse();
        } else mark("-aim");
        return true;
    }

    /**
     * A point on {@code crystal} that the crosshair, aimed there, would pick (Minecraft.pick: the nearest pickable body
     * on the ray, unless a block's outline is nearer), within the entity interaction range; null if there is none. The
     * nearest point of the box first, then its centre, its foot and its top.
     */
    static Vec3 breakPoint(Level w, Player me, Entity crystal) {
        Vec3 eye = me.getEyePosition();
        AABB box = crystal.getBoundingBox().inflate(crystal.getPickRadius());
        Vec3 c = box.getCenter();
        double range = me.entityInteractionRange();
        for (Vec3 at : new Vec3[]{aimPoint(eye, crystal.getBoundingBox()), c, new Vec3(c.x, box.minY + 0.3, c.z), new Vec3(c.x, box.maxY - 0.2, c.z)}) {
            Vec3 end = eye.add(at.subtract(eye).normalize().scale(range + 1));
            var entry = box.contains(eye) ? java.util.Optional.of(eye) : box.clip(eye, end);
            if (entry.isEmpty() || eye.distanceTo(entry.get()) > range) continue;
            double crystalSq = eye.distanceToSqr(entry.get());
            BlockHitResult b = w.clip(new net.minecraft.world.level.ClipContext(eye, entry.get(),
                    net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
            if (b.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && eye.distanceToSqr(b.getLocation()) < crystalSq) continue;
            boolean body = false;
            for (Entity e : w.getEntities(me, new AABB(eye, entry.get()).inflate(1), Entity::isPickable)) {
                if (e == crystal) continue;
                AABB other = e.getBoundingBox().inflate(e.getPickRadius());
                if (other.contains(eye)) { body = true; break; }
                var hit = other.clip(eye, entry.get());
                if (hit.isPresent() && eye.distanceToSqr(hit.get()) < crystalSq) { body = true; break; }
            }
            if (!body) return at;
        }
        return null;
    }

    /** Where on a top face to aim: its centre first, then four points 0.3 in from its corners. */
    private static final double[][] FACE = {{0, 0}, {0.3, 0.3}, {-0.3, 0.3}, {0.3, -0.3}, {-0.3, -0.3}};

    /**
     * A point on the top face of {@code on} that the crosshair, aimed there, would hit first (Minecraft.pick: the block
     * ray with the outline shape, and no pickable body nearer on the way), within the block interaction range; null if
     * there is none. A body we stand inside is in front of everything, as vanilla's entity pick has it.
     */
    Vec3 clickPoint(Player me, BlockPos on) {
        return clickPoint(ctx.world(), me, on);
    }

    static Vec3 clickPoint(Level w, Player me, BlockPos on) {
        Vec3 eye = me.getEyePosition();
        double range = me.blockInteractionRange();
        for (double[] o : FACE) {
            Vec3 at = new Vec3(on.getX() + 0.5 + o[0], on.getY() + 1.0, on.getZ() + 0.5 + o[1]);
            if (eye.distanceTo(at) > range || at.y >= eye.y) continue; // a top face at or above the eye is not seen from above
            Vec3 end = at.add(at.subtract(eye).normalize().scale(0.05));
            BlockHitResult b = w.clip(new net.minecraft.world.level.ClipContext(eye, end,
                    net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, me));
            if (b.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK || !b.getBlockPos().equals(on) || b.getDirection() != Direction.UP) continue;
            double blockSq = eye.distanceToSqr(b.getLocation());
            boolean body = false;
            for (Entity e : w.getEntities(me, new AABB(eye, end).inflate(1), Entity::isPickable)) {
                AABB box = e.getBoundingBox().inflate(e.getPickRadius());
                if (box.contains(eye)) { body = true; break; }
                var hit = box.clip(eye, end);
                if (hit.isPresent() && eye.distanceToSqr(hit.get()) < blockSq) { body = true; break; }
            }
            if (!body) return at;
        }
        return null;
    }

    /** Right-click the top of {@code on} with {@code item}. */
    boolean place(Player me, Item item, BlockPos on) {
        if (!hands.select(me, inv.slotOf(me, item))) {
            mark("-sel");
            return true;
        }
        if (me.getMainHandItem().getItem() != item) {
            mark("-held");
            return false;
        }
        return click(me, on);
    }

    /** How good a crystal blowing up at {@code at} is for us: its damage to the target minus ours, 0 if not worth it. */
    private float worth(Player me, Vec3 at, float myHp) {
        return worth(me, at, myHp, 12);
    }

    private float worth(Player me, Vec3 at, float myHp, double size) {
        float dmg = blast(target, at, size), self = blast(me, at, size);
        boolean totem = me.getOffhandItem().getItem() == Items.TOTEM_OF_UNDYING;
        // Ostinato: target health below is the estimator's
        if (self >= myHp - (totem ? 0 : 2) && dmg < baritone.health.Hp.total(target)) return 0;
        // once they're low an even trade wins the race
        if (dmg < 3 || dmg < self * (size == 10 ? (baritone.health.Hp.total(target) > 10 ? 1.5f : 1) : (baritone.health.Hp.total(target) <= 10 ? 0.8f : 1))) return 0;
        if (size == 10 && self >= myHp - 4 && dmg < baritone.health.Hp.total(target)) return 0; // don't pop our own totem
        // our own blasts were landing 7-16 on us right after a place or a boom: unless it kills them, keep our share small
        // and weigh it heavier than the foe's (self 1.4 weight, small safe self-damage)
        boolean kills = dmg >= baritone.health.Hp.upper(target); // Ostinato: estimated health, only when sure
        if (!kills && self > (totem ? 3f : 4f)) return 0;
        return Math.max(0, dmg - self * 1.4f);
    }
}
