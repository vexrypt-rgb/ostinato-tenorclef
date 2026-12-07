/*
 * Ostinato: PvpProcess, the client's own, running on a headless bot end to end: a recording transport, a flat world, the
 * live driver on a HeadlessMovement, a mirrored foe, and "pvp Foe" as a command. What goes out is read from the packets.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import baritone.api.context.BotContextScope;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HeadlessPvpTest {

    private static net.minecraft.core.RegistryAccess.Frozen access;

    @BeforeClass
    public static void bootstrap() throws java.io.IOException {
        System.setProperty("ostinato.pvp.logdir", java.nio.file.Files.createTempDirectory("headless-pvp-test").toString());
        HeadlessRuntime.ensureBootstrapped();
        access = fullAccess();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(access);
        }
    }

    /** What a live bot has after configuration: the static registries plus the datapack's (enchantments, damage types, ...). */
    private static net.minecraft.core.RegistryAccess.Frozen fullAccess() {
        try (VanillaDatapackResourceManager datapack = VanillaDatapackResourceManager.fromClasspath()) {
            var layered = net.minecraft.server.RegistryLayer.createRegistryAccess();
            var loading = layered.getAccessForLoading(net.minecraft.server.RegistryLayer.RELOADABLE);
            var staticTags = net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(datapack, loading);
            var lookups = net.minecraft.tags.TagLoader.buildUpdatedLookups(loading, staticTags);
            var reloadable = net.minecraft.resources.RegistryDataLoader.load(
                    datapack, lookups, net.minecraft.resources.RegistryDataLoader.SYNCHRONIZED_REGISTRIES, Runnable::run).join();
            staticTags.forEach(net.minecraft.core.Registry.PendingTags::apply);
            return layered.replaceFrom(net.minecraft.server.RegistryLayer.RELOADABLE, reloadable).compositeAccess();
        }
    }

    private static final class Fight {
        final RecordingTransport transport = new RecordingTransport();
        final HeadlessBot bot;
        final HeadlessPlayer me;
        final HeadlessLiveDriver driver;
        final HeadlessMovement movement;
        final UUID foeUuid = UUID.randomUUID();

        Fight(double foeZ) {
            this(foeZ, null);
        }

        /** {@code settings}: this bot's own settings, as every fleet bot has (null: the shared ones, as before). */
        Fight(double foeZ, baritone.api.Settings settings) {
            bot = settings == null ? new HeadlessBot(transport, "127.0.0.1", 25570, "Me", UUID.randomUUID(), access)
                    : new HeadlessBot(transport, "127.0.0.1", 25570, "Me", UUID.randomUUID(), access,
                    new baritone.api.context.BotContext("Me", java.nio.file.Path.of("headless-bots", "Me"), true, settings,
                            new baritone.altoclef.AltoClefSettings()));
            HeadlessChunkStore store = bot.chunks();
            store.setDimension(-64, 384);
            for (int cx = -3; cx <= 3; cx++) {
                for (int cz = -3; cz <= 3; cz++) {
                    store.createEmptyChunk(cx, cz);
                }
            }
            for (int x = -40; x <= 40; x++) {
                for (int z = -40; z <= 40; z++) {
                    store.setBlockState(new BlockPos(x, -61, z), Blocks.STONE.defaultBlockState());
                }
            }
            HeadlessLevel level = HeadlessLevel.create(store, access);
            level.bindEntityTracker(bot.entities());
            me = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
            me.setId(1);
            me.setPos(0.5, -60.0, 0.5);
            me.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
            me.getInventory().setSelectedSlot(0);
            HeadlessLiveDriver[] made = new HeadlessLiveDriver[1];
            BotContextScope.runWith(bot.botContext(), () -> made[0] = new HeadlessLiveDriver(bot, me, level));
            driver = made[0];
            movement = new HeadlessMovement(new HeadlessBlockStateInterface(store), List.of());
            movement.setDriver(driver);
            movement.rotation(0f, 0f);
            movement.start(0.5, -60.0, 0.5, true);
            bot.tabList().apply(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                    List.of(new ClientboundPlayerInfoUpdatePacket.Entry(foeUuid, new GameProfile(foeUuid, "Foe"), true, 12,
                            GameType.SURVIVAL, null, true, 0, null)));
            bot.entities().handle(new ClientboundAddEntityPacket(7, foeUuid, 0.5, -60.0, foeZ, 0f, 0f,
                    EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        }

        void pvp(String name) {
            BotContextScope.runWith(bot.botContext(), () -> driver.pvp(name));
        }

        /** As HeadlessBot.tickOnce: the look's tick starts from the body's current look, then the movement tick. */
        void tick(int n) {
            for (int i = 0; i < n; i++) {
                BotContextScope.runWith(bot.botContext(), () -> {
                    driver.look().beginTick(movement.yaw(), movement.pitch());
                    movement.tick(bot);
                });
            }
        }
    }

    /**
     * A server teleport mid-fight sets the look (HeadlessBot.handlePlayerPosition: rotation, then resync). Vanilla's mouse
     * then moves from the player's new yRot; the bot's next look must step from the teleport's yaw (at most the 32 degree
     * slew), not jump back to the last look it sent before the teleport (seen live: 0 -> 38.85 after a respawn).
     */
    @Test
    public void theLookAfterATeleportStepsFromTheTeleportsYaw() {
        Fight f = new Fight(2.2);
        f.pvp("Foe");
        f.tick(30);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        f.movement.rotation(120f, 0f);
        f.movement.resync(0.5, -60.0, 0.5, true);
        int from = f.transport.sent.size();
        f.tick(3);
        Float first = null;
        for (Packet<?> p : f.transport.sent.subList(from, f.transport.sent.size())) {
            if (p instanceof net.minecraft.network.protocol.game.ServerboundMovePlayerPacket m && m.hasRotation()) {
                first = m.getYRot(0f);
                break;
            }
        }
        assertNotNull("a look went out after the teleport", first);
        assertTrue("the first look after the teleport is within one mouse step of 120: " + first,
                Math.abs(net.minecraft.util.Mth.wrapDegrees(first - 120f)) <= 32.0001f);
    }

    /**
     * A fighter with no sword, axe, spear or mace (fists, a bow, a thrown trident) still fights with what it holds. The
     * academy's curriculum-1 saw bare, bow, crossbow and trident 1v1s time out 0 of 4: every tick decided "swap" to a
     * weapon slot that did not exist, and the bots stood 6 blocks apart for 90 s.
     */
    @Test
    public void aFighterWithNoMeleeWeaponStillFights() {
        for (net.minecraft.world.item.Item held : new net.minecraft.world.item.Item[]{Items.AIR, Items.BOW}) {
            Fight f = new Fight(2.2);
            f.me.getInventory().setItem(0, new ItemStack(held));
            f.pvp("Foe");
            f.tick(100);
            assertNull(f.driver.pvpError(), f.driver.pvpError());
            int hits = 0;
            for (Packet<?> p : f.transport.sent) if (p instanceof ServerboundAttackPacket a && a.entityId() == 7) hits++;
            assertTrue("holding " + held + ": it hit the foe (" + hits + " attacks)", hits > 0);
        }
    }

    /**
     * Team formats: a player on our scoreboard team is never a target, however near. "Foe" (2.2 blocks) joins our team;
     * "Enemy" (3.4 blocks, not on it) is the one attacked.
     */
    @Test
    public void aTeammateIsNeverTargeted() {
        Fight f = new Fight(2.2);
        UUID enemy = UUID.randomUUID();
        f.bot.tabList().apply(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                List.of(new ClientboundPlayerInfoUpdatePacket.Entry(enemy, new GameProfile(enemy, "Enemy"), true, 12,
                        GameType.SURVIVAL, null, true, 0, null)));
        f.bot.entities().handle(new ClientboundAddEntityPacket(8, enemy, 0.5, -60.0, -2.9, 0f, 0f,
                EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        f.bot.teams().apply("red", net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD, List.of("Me", "Foe"), (byte) 0);
        f.pvp("@players");
        f.tick(100);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        List<Integer> hit = new ArrayList<>();
        for (Packet<?> p : f.transport.sent) {
            if (p instanceof ServerboundAttackPacket a) hit.add(a.entityId());
        }
        assertTrue("it fought someone: " + hit, !hit.isEmpty());
        assertTrue("never the teammate: " + hit, !hit.contains(7));
        assertTrue("the enemy: " + hit, hit.contains(8));
    }

    /**
     * The server removes and re-adds a player (an arena teleport across chunks): the fight drops the removed object and
     * fights the new one, as vanilla's ClientLevel.removeEntity marks it removed. Seen live: both bots fought the other's
     * frozen ghost for 120 s.
     */
    @Test
    public void aRemovedAndReAddedFoeIsFoughtAsTheNewEntity() {
        Fight f = new Fight(6.0);
        f.pvp("Foe");
        f.tick(5);
        net.minecraft.world.entity.Entity ghost = f.bot.entities().commonEntity(7);
        f.bot.entities().handle(new net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket(7), 1);
        assertTrue("the removed entity is marked removed", ghost.isRemoved());
        f.bot.entities().handle(new ClientboundAddEntityPacket(7, f.foeUuid, 0.5, -60.0, -2.2, 0f, 0f,
                EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        f.tick(80);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        int attacks = 0;
        for (Packet<?> p : f.transport.sent) {
            if (p instanceof ServerboundAttackPacket a && a.entityId() == 7) attacks++;
        }
        assertTrue("it found the re-added foe 2.2 blocks behind and hit it", attacks >= 1);
        net.minecraft.world.entity.Entity now = f.bot.entities().commonEntity(7);
        assertTrue("a new object", now != ghost);
    }

    /**
     * A headless bot keeps its player object across a respawn, so the fight learns of its death from the server's
     * PlayerCombatKill count (ICombatWorld.deaths): the fight closes as a death, not a draw when the arena stops it.
     * Checked through the fleet learner: the bot's result arrives and counts no draw.
     */
    @Test
    public void aDeathAnnouncedByTheServerClosesTheFightAsADeath() {
        Fight f = new Fight(2.2);
        baritone.process.FleetSpsa learner = new baritone.process.FleetSpsa(null, 1, 8, 0.16, x -> {});
        f.bot.setFleetTuning(learner);
        learner.pairUp("Me", "X");
        f.pvp("Foe");
        f.tick(20);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        f.bot.onPacket(new net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket(f.bot.playerId(),
                net.minecraft.network.chat.Component.literal("Me was slain")));
        assertEquals(1, f.bot.deaths());
        f.tick(3);
        // checked before any stop: here the foe stays in reach, so a second fight opens at once (the arena's loser
        // respawns far away instead), and stopping that one is a draw of its own
        String ctx = learner.report().get(0).split(":")[0];
        baritone.process.FleetSpsa.Ticket x = learner.lease("X", ctx);
        assertTrue("X holds the other arm of Me's pair", x.counted());
        learner.report(x, 1.0, "", false);
        String line = learner.report().get(0);
        assertTrue("Me's fight was reported and completed the pair: " + line, line.contains(", 1 pairs,"));
        assertTrue("and it was a death, not a draw: " + line, line.contains(" 0 draws"));
    }

    /** As live: the death's "cancel" stops the fight before its next tick; the fight still ends in the death. */
    @Test
    public void aFightStoppedRightAfterTheDeathEndsInTheDeath() {
        Fight f = new Fight(2.2);
        baritone.process.FleetSpsa learner = new baritone.process.FleetSpsa(null, 1, 8, 0.16, x -> {});
        f.bot.setFleetTuning(learner);
        learner.pairUp("Me", "X");
        f.pvp("Foe");
        f.tick(20);
        f.bot.onPacket(new net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket(f.bot.playerId(),
                net.minecraft.network.chat.Component.literal("Me was slain")));
        BotContextScope.runWith(f.bot.botContext(), () -> f.driver.pvp("@stop"));
        String ctx = learner.report().get(0).split(":")[0];
        baritone.process.FleetSpsa.Ticket x = learner.lease("X", ctx);
        learner.report(x, 1.0, "", false);
        String line = learner.report().get(0);
        assertTrue("reported: " + line, line.contains(", 1 pairs,"));
        assertTrue("a death, not a draw: " + line, line.contains(" 0 draws"));
    }

    /**
     * The fight log and the dataset carry the same result as the fleet learner. Live, the death's stop came before the
     * fight's next tick, and both files said "lost" (the stop's reason) for most deaths: run 8 logged 683 decided fights
     * with the loser's result "lost" and 202 with "death".
     */
    @Test
    public void aFightStoppedRightAfterTheDeathIsLoggedAsADeath() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("pvpdeathlog");
        String before = System.getProperty("ostinato.pvp.logdir");
        System.setProperty("ostinato.pvp.logdir", dir.toString());
        try {
            Fight f = new Fight(2.2);
            f.bot.botContext().settings().pvpDataset.value = true;
            f.pvp("Foe");
            f.tick(20);
            f.bot.onPacket(new net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket(f.bot.playerId(),
                    net.minecraft.network.chat.Component.literal("Me was slain")));
            BotContextScope.runWith(f.bot.botContext(), () -> f.driver.pvp("@stop"));
            List<java.nio.file.Path> logs, data;
            try (var s = java.nio.file.Files.walk(dir)) {
                logs = s.filter(p -> p.toString().endsWith(".log.gz")).toList();
            }
            try (var s = java.nio.file.Files.walk(dir)) {
                data = s.filter(p -> p.toString().endsWith(".jsonl.gz")).toList();
            }
            assertEquals(logs.toString(), 1, logs.size());
            assertEquals(data.toString(), 1, data.size());
            List<String> log = gunzipLines(logs.get(0)), rows = gunzipLines(data.get(0));
            String end = log.stream().filter(l -> l.startsWith("#end")).findFirst().orElse("none");
            assertTrue("the fight log ends in the death: " + end, end.startsWith("#end result=death "));
            String result = rows.get(rows.size() - 1);
            assertTrue("the dataset's result is the death: " + result, result.contains("\"result\":\"death\""));
        } finally {
            if (before == null) System.clearProperty("ostinato.pvp.logdir");
            else System.setProperty("ostinato.pvp.logdir", before);
        }
    }

    private static List<String> gunzipLines(java.nio.file.Path file) throws java.io.IOException {
        List<String> lines = new ArrayList<>();
        try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(java.nio.file.Files.newInputStream(file))))) {
            for (String l; (l = r.readLine()) != null; ) lines.add(l);
        }
        return lines;
    }

    /**
     * In lava the entity tick reads the dimension's FAST_LAVA (Entity.updateFluidInteraction). The headless level had no
     * attribute system, so the bot's own mirror tick threw, the fight was cancelled and the bot stood still until it
     * died: run 8 logged 179 such errors, in UHC fights (lava buckets).
     */
    @Test
    public void aFightInLavaKeepsGoing() {
        Fight f = new Fight(2.2);
        f.bot.chunks().setBlockState(new BlockPos(0, -60, 0), Blocks.LAVA.defaultBlockState());
        f.pvp("Foe");
        f.tick(30);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        String status = f.driver.status();
        assertTrue("still fighting: " + status, !status.contains(" pvp=idle"));
    }

    /**
     * An academy A/B's traits reach the fight: a trait the arena gave the bot is the fight's from the next tick, and a
     * bot without one fights with none (the default fight, as on a client).
     */
    @Test
    public void theArenasTraitsReachTheFight() {
        Fight f = new Fight(2.2);
        f.pvp("Foe");
        f.tick(2);
        assertEquals(java.util.Set.of(), f.driver.pvpGlue().process().traits());
        f.bot.setTraits(java.util.Set.of("aircrit", "flee"));
        f.tick(1);
        assertEquals(java.util.Set.of("aircrit", "flee"), f.driver.pvpGlue().process().traits());
        assertNull(f.driver.pvpError(), f.driver.pvpError());
    }

    /**
     * Ostinato (combat theory G3, A8): with no heal left, running away at low health buys nothing a chasing foe does not
     * take back (natural regeneration without saturation is 1 health in 80 ticks). Academy A/B: the side that kept
     * fighting won the axe mirror 184 of 300 and 235 of 400 (headless-bot-logs/pvp/combat-theory/ab). It keeps
     * swinging at a foe in reach.
     */
    @Test
    public void aBotWithNoHealLeftKeepsFightingAtLowHealth() {
        Fight f = new Fight(2.2);
        f.me.setHealth(5f);
        f.pvp("Foe");
        f.tick(80);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        int attacks = 0;
        for (Packet<?> p : f.transport.sent) if (p instanceof ServerboundAttackPacket) attacks++;
        assertTrue("it swung at the foe in reach, status " + f.driver.pvpGlue().status(), attacks >= 1);
    }

    /**
     * Ostinato (combat theory N2, G8): with no Strength on, the bot throws it with the foe at 2.6 (A/B: 93 of 140, then 85
     * of 142); the academy trait "boostfar" keeps the old 5.5.
     */
    @Test
    public void strengthIsThrownWithTheFoeAt2Point6() {
        assertTrue("the default fight", strengthThrows(java.util.Set.of()) >= 1);
        assertEquals("boostfar: the old distance", 0, strengthThrows(java.util.Set.of("boostfar")));
    }

    private static int strengthThrows(java.util.Set<String> traits) {
        Fight f = new Fight(3.1);
        f.bot.setTraits(traits);
        net.minecraft.world.item.ItemStack pot = new ItemStack(Items.SPLASH_POTION);
        pot.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS,
                new net.minecraft.world.item.alchemy.PotionContents(net.minecraft.world.item.alchemy.Potions.STRONG_STRENGTH));
        f.me.getInventory().setItem(1, pot);
        f.pvp("Foe");
        f.tick(40);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        int uses = 0;
        for (Packet<?> p : f.transport.sent) if (p instanceof net.minecraft.network.protocol.game.ServerboundUseItemPacket) uses++;
        return uses;
    }

    private static List<String> fightPackets(Object model) {
        Fight f = new Fight(2.2);
        if (model != null) f.bot.setCombatModel(model);
        f.pvp("Foe");
        f.tick(80);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        List<String> out = new ArrayList<>();
        for (Packet<?> p : f.transport.sent) {
            String d = baritone.utils.PacketLog.describe(p);
            out.add(d != null ? d : p.getClass().getSimpleName());
        }
        return out;
    }

    /**
     * Ostinato Phase 4: a model that allows every stage leaves the fight exactly as it is without one (the gate only
     * skips; allowing is the heuristic). The same fight run twice without a model is the control: it must match too.
     */
    @Test
    public void aModelThatAllowsEverythingChangesNothing() {
        List<String> plain = fightPackets(null);
        assertEquals("the control: the same fight twice", plain, fightPackets(null));
        baritone.api.combat.ICombatModel allowAll = new baritone.api.combat.ICombatModel() {
            public boolean allow(String stage, float[] features) { return true; }
            public String name() { return "allow-all"; }
        };
        assertEquals(plain, fightPackets(allowAll));
        // that the gate is reached at all: theMeleeSetupIsNeverGated
    }

    /**
     * Ostinato Phase 4 (eval1-5): the melee setup is never put to the gate. It aims and sets the exchange up on a path
     * that returns nothing, and a gate that vetoed it on every melee tick lost 70% of its fights at any threshold.
     */
    @Test
    public void theMeleeSetupIsNeverGated() {
        java.util.Set<String> asked = java.util.concurrent.ConcurrentHashMap.newKeySet();
        baritone.api.combat.ICombatModel record = new baritone.api.combat.ICombatModel() {
            public boolean allow(String stage, float[] features) { asked.add(stage); return true; }
            public String name() { return "record"; }
        };
        fightPackets(record);
        assertTrue("the gate was asked: " + asked, asked.contains("close"));
        assertFalse("prepare is not a choice: " + asked, asked.contains("prepare"));
        baritone.api.combat.ICombatModel vetoPrepare = new baritone.api.combat.ICombatModel() {
            public boolean allow(String stage, float[] features) { return !stage.equals("prepare"); }
            public String name() { return "veto-prepare"; }
        };
        assertEquals(fightPackets(null), fightPackets(vetoPrepare));
    }

    /**
     * Ostinato Phase 5 (Grim BadPacketsJ): vanilla turns the mouse between ticks (Minecraft.runTick: the tick loop, then
     * MouseHandler.handleAccumulatedMovement), so the UseItem that handleKeybinds sends and the sendPosition after it carry
     * one rotation. A low bot eating while it turns to a foe off to its side: every UseItem's rotation is the one the
     * movement packet of its tick leaves on the wire.
     */
    @Test
    public void aUseItemCarriesTheRotationOfItsTicksMovementPacket() {
        Fight f = new Fight(2.0);
        f.me.getInventory().setItem(1, new ItemStack(Items.GOLDEN_APPLE, 6));
        f.me.setHealth(5f);
        // the foe stands off to the side, so the bot is still turning when it starts the bite
        f.bot.entities().handle(new net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket(7,
                new net.minecraft.world.entity.PositionMoveRotation(new Vec3(6.5, -60.0, 3.0), Vec3.ZERO, 0f, 0f),
                java.util.Set.of(), true), 1);
        f.pvp("Foe");
        f.tick(60);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        float wireYaw = Float.NaN, wirePitch = Float.NaN;
        net.minecraft.network.protocol.game.ServerboundUseItemPacket pending = null;
        int uses = 0;
        for (Packet<?> p : f.transport.sent) {
            if (p instanceof net.minecraft.network.protocol.game.ServerboundUseItemPacket u) {
                pending = u;
                uses++;
            } else if (p instanceof net.minecraft.network.protocol.game.ServerboundMovePlayerPacket m) {
                if (m.hasRotation()) {
                    wireYaw = m.getYRot(0f);
                    wirePitch = m.getXRot(0f);
                }
                if (pending != null) {
                    assertEquals("UseItem yaw against its tick's movement packet", wireYaw, pending.yRot(), 0f);
                    assertEquals("UseItem pitch against its tick's movement packet", wirePitch, pending.xRot(), 0f);
                    pending = null;
                }
            }
        }
        assertTrue("the bot ate: " + uses, uses > 0);
    }

    /**
     * Ostinato Phase 5 (Grim Simulation, predicted = 0.6 x sent): Player.attack's knockback-hit slow-down acts on the
     * attacker's velocity before this tick's travel (handleKeybinds runs before aiStep). Each tick that sends an Attack
     * while sprinting at full charge leaves nothing pending for the next tick, and that tick's movement is the travel
     * from the slowed velocity: its step is at most 0.6 of the step before plus one tick's sprint acceleration. The
     * sim is put in a sprint before each tick (the attack reads the body's sprint, synced from the sim).
     */
    @Test
    public void aSprintHitSlowsTheAttackerInTheSameTick() {
        Fight f = new Fight(4.5);
        f.pvp("Foe");
        int sprintHits = 0;
        double lastStep = Double.NaN;
        StringBuilder hits = new StringBuilder();
        for (int t = 0; t < 120; t++) {
            int from = f.transport.sent.size();
            f.movement.sim().sprinting = true; // the test fight does not sprint on its own; the rule does not care how
            boolean sprinting = f.movement.sim().sprinting;
            float charge = f.me.getAttackStrengthScale(0.5f);
            double x0 = f.movement.sim().x, z0 = f.movement.sim().z;
            f.tick(1);
            double step = Math.hypot(f.movement.sim().x - x0, f.movement.sim().z - z0);
            boolean attacked = f.transport.sent.subList(from, f.transport.sent.size()).stream()
                    .anyMatch(p -> p instanceof net.minecraft.network.protocol.game.ServerboundAttackPacket);
            if (attacked) {
                hits.append(String.format(java.util.Locale.ROOT, " t%d:spr=%b,cd=%.2f,step=%.3f", t, sprinting, charge, step));
            }
            if (attacked && sprinting && charge > 0.9f) {
                sprintHits++;
                assertFalse("the slow-down is not left for the next tick", f.movement.hasPendingVelocity());
                if (!Double.isNaN(lastStep)) {
                    // travel from 0.6 v: 0.6 v x 0.546 (ground drag) + at most one tick's sprinting input (0.13)
                    assertTrue("step " + step + " after " + lastStep, step <= 0.6 * lastStep + 0.131);
                }
            }
            lastStep = step;
        }
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        assertTrue("the bot landed a sprint hit:" + hits, sprintHits > 0);
    }

    /** The dataset: a fight with pvpDataset on is one gzipped JSONL file with its manifest, tick rows and result. */
    @Test
    public void aFightIsWrittenToTheDataset() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("pvpdata");
        String before = System.getProperty("ostinato.pvp.logdir");
        System.setProperty("ostinato.pvp.logdir", dir.toString());
        try {
            Fight f = new Fight(2.2);
            f.bot.botContext().settings().pvpDataset.value = true;
            f.pvp("Foe");
            f.tick(40);
            BotContextScope.runWith(f.bot.botContext(), () -> f.driver.pvp("@stop"));
            List<java.nio.file.Path> files;
            try (var s = java.nio.file.Files.walk(dir)) {
                files = s.filter(p -> p.toString().endsWith(".jsonl.gz")).toList();
            }
            assertEquals(files.toString(), 1, files.size());
            List<String> lines = new ArrayList<>();
            try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(java.nio.file.Files.newInputStream(files.get(0)))))) {
                for (String l; (l = r.readLine()) != null; ) lines.add(l);
            }
            assertTrue(lines.get(0), lines.get(0).startsWith("{\"kind\":\"manifest\"") && lines.get(0).contains(baritone.process.CombatFeatures.hash()));
            assertTrue(lines.get(lines.size() - 1).startsWith("{\"kind\":\"result\""));
            assertTrue("tick rows", lines.size() > 30);
            assertTrue(lines.get(5), lines.get(5).contains("\"stage\":") && lines.get(5).contains("\"f\":["));
            try (var s = java.nio.file.Files.walk(dir)) {
                assertEquals(1, s.filter(p -> p.toString().endsWith(".manifest.json")).count());
            }
        } finally {
            if (before == null) System.clearProperty("ostinato.pvp.logdir");
            else System.setProperty("ostinato.pvp.logdir", before);
        }
    }

    /**
     * Ostinato: the academy's dataset tag is per bot: two bots fight at once, one tagged with an academy cell and one not;
     * the tagged fight is written under its tag with the tag in its manifest, the other exactly as before.
     */
    @Test
    public void theDatasetTagIsPerBotAndPutsTaggedFightsUnderTheirCell() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("pvpdata");
        String before = System.getProperty("ostinato.pvp.logdir");
        System.setProperty("ostinato.pvp.logdir", dir.toString());
        try {
            // each bot with its own settings, as in the fleet (HeadlessFleetController.spawnBot)
            Fight tagged = new Fight(2.2, new baritone.api.Settings()), plain = new Fight(2.2, new baritone.api.Settings());
            tagged.bot.botContext().settings().pvpDataset.value = true;
            tagged.bot.botContext().settings().pvpDatasetTag.value = "run1/c000-dataset-1v1-sword";
            plain.bot.botContext().settings().pvpDataset.value = true;
            assertEquals("the other bot's tag is untouched", "", plain.bot.botContext().settings().pvpDatasetTag.value);
            tagged.pvp("Foe");
            plain.pvp("Foe");
            for (int i = 0; i < 40; i++) {
                tagged.tick(1);
                plain.tick(1);
            }
            BotContextScope.runWith(tagged.bot.botContext(), () -> tagged.driver.pvp("@stop"));
            BotContextScope.runWith(plain.bot.botContext(), () -> plain.driver.pvp("@stop"));
            List<java.nio.file.Path> files;
            try (var s = java.nio.file.Files.walk(dir)) {
                files = s.filter(p -> p.toString().endsWith(".jsonl.gz")).sorted().toList();
            }
            assertEquals(files.toString(), 2, files.size());
            java.nio.file.Path cell = null, untagged = null;
            for (java.nio.file.Path f : files) {
                if (f.getParent().endsWith(java.nio.file.Path.of("dataset", "run1", "c000-dataset-1v1-sword"))) cell = f;
                else if (f.getParent().getFileName().toString().equals("dataset")) untagged = f;
            }
            assertNotNull(files.toString(), cell);
            assertNotNull(files.toString(), untagged);
            try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(java.nio.file.Files.newInputStream(cell))))) {
                assertTrue(r.readLine().contains("\"tag\":\"run1/c000-dataset-1v1-sword\""));
            }
            try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(java.nio.file.Files.newInputStream(untagged))))) {
                assertFalse("an untagged manifest is as before", r.readLine().contains("\"tag\""));
            }
            java.nio.file.Path side = cell.resolveSibling(cell.getFileName().toString().replace(".jsonl.gz", ".manifest.json"));
            assertTrue("the side manifest is beside its fight", java.nio.file.Files.isRegularFile(side));
        } finally {
            if (before == null) System.clearProperty("ostinato.pvp.logdir");
            else System.setProperty("ostinato.pvp.logdir", before);
        }
    }

    @Test
    public void pvpFoeRunsTheClientsProcessAndSwingsAtAFoeInReach() {
        Fight f = new Fight(2.2);
        f.pvp("Foe");
        assertTrue("the fight is on", f.driver.pvpGlue().active());
        f.tick(80);
        assertNull("no fault in the fight: " + f.driver.pvpError(), f.driver.pvpError());
        List<Packet<?>> sent = f.transport.sent;
        List<Integer> attackAt = new ArrayList<>();
        int tick = 0;
        for (Packet<?> p : sent) {
            if (p instanceof ServerboundClientTickEndPacket) {
                tick++;
            }
            if (p instanceof ServerboundAttackPacket a) {
                assertEquals("the attack names the foe", 7, a.entityId());
                attackAt.add(tick);
            }
        }
        System.out.println("PVPTEST attacks=" + attackAt + " status=" + f.driver.pvpGlue().status()
                + " input: attacks=" + f.driver.pvpGlue().input().attacks + " misses=" + f.driver.pvpGlue().input().misses);
        assertTrue("it attacked the foe at least once in 80 ticks", attackAt.size() >= 1);
        for (int i = 1; i < attackAt.size(); i++) {
            assertTrue("the real charge spaces the swings: " + attackAt, attackAt.get(i) - attackAt.get(i - 1) >= 4);
        }
    }

    @Test
    public void theCritChainRunsBecauseTheBodyKnowsItsFallDistance() {
        // CombatMelee only crits when fallDistance > 0 while falling. Nothing moves the headless body through entity
        // physics, so the live driver keeps fallDistance from the sim; without it the process jumped and never swung.
        Fight f = new Fight(2.2);
        f.pvp("Foe");
        f.tick(60);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        var stats = f.driver.pvpGlue().process().getStats();
        assertTrue("it attacked: " + stats, stats.attacks >= 1);
        assertTrue("and the attacks were crits from the air: " + stats, stats.crits >= 1);
    }

    @Test
    public void everyAttackIsFollowedByAPunchAndPrecedesThatTicksMovePacket() {
        Fight f = new Fight(1.8);
        f.pvp("Foe");
        f.tick(60);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        List<Packet<?>> sent = f.transport.sent;
        int attacks = 0;
        for (int i = 0; i < sent.size(); i++) {
            if (!(sent.get(i) instanceof ServerboundAttackPacket)) {
                continue;
            }
            attacks++;
            assertTrue("Attack is followed by Punch", i + 1 < sent.size() && sent.get(i + 1) instanceof ServerboundPunchPacket);
            // vanilla runs the keybinds before the player's own tick: no movement packet of this tick precedes the attack
            for (int j = i - 1; j >= 0; j--) {
                if (sent.get(j) instanceof ServerboundClientTickEndPacket) {
                    break;
                }
                assertTrue("no move packet of this tick before the attack, found " + sent.get(j).getClass().getSimpleName(),
                        !(sent.get(j) instanceof ServerboundMovePlayerPacket));
            }
        }
        assertTrue("there was an attack to check", attacks >= 1);
    }

    @Test
    public void everyLookStepIsOnTheMouseGridAndUnderTheSlewCap() {
        Fight f = new Fight(6.0);
        f.pvp("Foe");
        f.tick(60);
        assertNull(f.driver.pvpError(), f.driver.pvpError());
        float gcd = VanillaRotationMath.gcdStep(0.5);
        float lastYaw = 0f, lastPitch = 0f;
        int rotations = 0;
        for (Packet<?> p : f.transport.sent) {
            if (p instanceof ServerboundMovePlayerPacket m && m.hasRotation()) {
                float dy = net.minecraft.util.Mth.wrapDegrees(m.getYRot(0f) - lastYaw), dp = m.getXRot(0f) - lastPitch;
                assertTrue("yaw step " + dy + " is on the grid", VanillaRotationMath.isQuantizedDelta(dy, 0.5, 1e-3f));
                assertTrue("pitch step " + dp + " is on the grid", VanillaRotationMath.isQuantizedDelta(dp, 0.5, 1e-3f));
                assertTrue("yaw step " + dy + " is under the cap", Math.abs(dy) <= VanillaRotationMath.MAX_YAW_PER_TICK + gcd);
                lastYaw = m.getYRot(0f);
                lastPitch = m.getXRot(0f);
                rotations++;
            }
        }
        assertTrue("it turned toward the foe", rotations >= 1);
    }


    @Test
    public void anIdleBotCarriesNoFightStack() {
        // 50 to 100 bots idle most of their life: none of the PvpProcess object graph should exist until a fight starts
        Fight f = new Fight(2.2);
        f.tick(10);
        assertTrue("no process built by ticking", !f.driver.pvpGlue().processBuilt());
        f.pvp("Foe");
        assertTrue("built by the first fight", f.driver.pvpGlue().processBuilt());
    }

    private static final class RecordingTransport implements HeadlessTransport {
        final List<Packet<?>> sent = new ArrayList<>();

        @Override
        public void initiate(String host, int port, net.minecraft.network.protocol.login.ClientLoginPacketListener loginListener) {
        }

        @Override
        public void send(Packet<?> packet) {
            sent.add(packet);
        }

        @Override
        public void setupInbound(net.minecraft.network.ProtocolInfo<?> info, net.minecraft.network.PacketListener listener) {
        }

        @Override
        public void setupOutbound(net.minecraft.network.ProtocolInfo<?> info) {
        }

        @Override
        public void setupCompression(int threshold, boolean rejectBadPackets) {
        }

        @Override
        public void tick() {
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }
}
