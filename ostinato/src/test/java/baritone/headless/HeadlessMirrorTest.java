/*
 * Ostinato: the headless fight mirror: tab list, teams, and remote entities driven by the packets a vanilla client
 * handles (equipment, swing, hurt, damage, interpolated moves) and ticked as the client's remote entities are.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Pair;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.VecDelta;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HeadlessMirrorTest {

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    private static ClientboundPlayerInfoUpdatePacket.Entry row(UUID id, String name, int latency, GameType mode) {
        return new ClientboundPlayerInfoUpdatePacket.Entry(id, new GameProfile(id, name), true, latency, mode, null, true, 0, null);
    }

    // ---------------------------------------------------------------- tab list

    @Test
    public void tabListKeepsNameLatencyAndGameModeAndForgetsRemovedPlayers() {
        HeadlessTabList tab = new HeadlessTabList();
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
        tab.apply(EnumSet.of(Action.ADD_PLAYER, Action.UPDATE_LATENCY, Action.UPDATE_GAME_MODE, Action.UPDATE_LISTED),
                List.of(row(alice, "Alice", 12, GameType.SURVIVAL), row(bob, "Bob", 40, GameType.SPECTATOR)));
        assertEquals("Alice", tab.nameOf(alice));
        assertEquals(12, tab.latencyMs(alice));
        assertEquals(GameType.SPECTATOR, tab.get(bob).gameMode());
        assertTrue(tab.get(bob).listed());

        // an update changes only the field it names
        tab.apply(EnumSet.of(Action.UPDATE_LATENCY), List.of(row(alice, "ignored", 55, GameType.CREATIVE)));
        assertEquals(55, tab.latencyMs(alice));
        assertEquals("Alice", tab.nameOf(alice));
        assertEquals(GameType.SURVIVAL, tab.get(alice).gameMode());

        // an update for a player never added is ignored
        UUID ghost = UUID.randomUUID();
        tab.apply(EnumSet.of(Action.UPDATE_LATENCY), List.of(row(ghost, "Ghost", 9, GameType.SURVIVAL)));
        assertNull(tab.get(ghost));
        assertEquals(-1, tab.latencyMs(ghost));

        assertTrue(tab.handle(new ClientboundPlayerInfoRemovePacket(List.of(alice))));
        assertNull(tab.nameOf(alice));
        assertEquals("Bob", tab.nameOf(bob));
        assertFalse(tab.handle("not a packet"));
    }

    // ---------------------------------------------------------------- teams (against the vanilla packet factories)

    @Test
    public void teamsFollowTheVanillaTeamPackets() {
        Scoreboard board = new Scoreboard();
        PlayerTeam red = board.addPlayerTeam("red");
        board.addPlayerToTeam("Alice", red);
        board.addPlayerToTeam("Bob", red);
        red.setAllowFriendlyFire(false);
        HeadlessTeams teams = new HeadlessTeams();

        assertTrue(teams.handle(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(red, true)));
        assertEquals("red", teams.teamOf("Alice"));
        assertTrue(teams.sameTeam("Alice", "Bob"));
        assertFalse("friendly fire is off on this team", teams.friendlyFire("Alice"));
        assertTrue("a player on no team has no such rule", teams.friendlyFire("Carol"));
        assertFalse(teams.sameTeam("Carol", "Dave"));

        PlayerTeam blue = board.addPlayerTeam("blue");
        teams.handle(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(blue, true));
        teams.handle(ClientboundSetPlayerTeamPacket.createPlayerPacket(blue, "Carol", ClientboundSetPlayerTeamPacket.Action.ADD));
        assertEquals("blue", teams.teamOf("Carol"));
        assertTrue("friendly fire is the default", teams.friendlyFire("Carol"));
        assertFalse(teams.sameTeam("Alice", "Carol"));

        // moving a player moves them: one team at a time
        teams.handle(ClientboundSetPlayerTeamPacket.createPlayerPacket(blue, "Alice", ClientboundSetPlayerTeamPacket.Action.ADD));
        assertEquals("blue", teams.teamOf("Alice"));
        assertFalse(teams.membersOf("red").contains("Alice"));

        teams.handle(ClientboundSetPlayerTeamPacket.createPlayerPacket(blue, "Alice", ClientboundSetPlayerTeamPacket.Action.REMOVE));
        assertNull(teams.teamOf("Alice"));

        teams.handle(ClientboundSetPlayerTeamPacket.createRemovePacket(red));
        assertNull(teams.teamOf("Bob"));
        assertEquals(1, teams.teamCount());
    }

    // ---------------------------------------------------------------- remote entities

    private static final class Fixture {
        final HeadlessEntityTracker tracker = new HeadlessEntityTracker();
        final HeadlessTabList tab = new HeadlessTabList();
        final HeadlessLevel level = HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries());
        final UUID uuid = UUID.randomUUID();

        Fixture(boolean mirror) {
            tracker.setTabList(tab);
            tracker.setMirror(mirror);
            level.bindEntityTracker(tracker);
            tab.apply(EnumSet.of(Action.ADD_PLAYER, Action.UPDATE_GAME_MODE), List.of(row(uuid, "Alice", 20, GameType.SURVIVAL)));
            tracker.handle(new ClientboundAddEntityPacket(7, uuid, 0, 64, 0, 0f, 0f, EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        }

        LivingEntity alice() {
            return (LivingEntity) tracker.commonEntity(7);
        }
    }

    @Test
    public void aRemotePlayerHasItsTabListNameAndGameMode() {
        Fixture f = new Fixture(true);
        assertEquals("Alice", f.alice().getName().getString());
        assertFalse(f.alice().isSpectator());
        f.tab.apply(EnumSet.of(Action.UPDATE_GAME_MODE), List.of(row(f.uuid, "Alice", 20, GameType.SPECTATOR)));
        assertTrue("a spectator in the tab list is a spectator, so it is no target", f.alice().isSpectator());
    }

    @Test
    public void equipmentAndSwingAndHurtReachTheEntity() {
        Fixture f = new Fixture(true);
        LivingEntity alice = f.alice();
        f.tracker.handle(new ClientboundSetEquipmentPacket(7, List.of(
                Pair.of(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD)),
                Pair.of(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)),
                Pair.of(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET)))), 1);
        assertEquals(Items.DIAMOND_SWORD, alice.getMainHandItem().getItem());
        assertEquals(Items.SHIELD, alice.getOffhandItem().getItem());
        assertEquals(Items.IRON_HELMET, alice.getItemBySlot(EquipmentSlot.HEAD).getItem());

        assertFalse(alice.isSwinging());
        // 26.3 handleAnimate has no swing (0 wakes a sleeper, 1 and 2 are particles): it must not start one
        f.tracker.handle(new ClientboundAnimatePacket(alice, 0), 1);
        assertFalse("Animate does not swing", alice.isSwinging());
        // a remote swing is handleSwingAnimation: living.swing(hand, animation, false)
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket(
                alice, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT), 1);
        assertTrue("a swing packet swings", alice.isSwinging());

        assertEquals(0, alice.hurtTime);
        f.tracker.handle(new ClientboundHurtAnimationPacket(7, 0f), 1);
        assertEquals("the hurt flash is the one the fight reads as a hit", alice.hurtDuration, alice.hurtTime);
        assertTrue(alice.hurtTime > 0);
    }

    @Test
    public void tickingRunsTheHurtFlashDownAsAClientDoes() {
        Fixture f = new Fixture(true);
        LivingEntity alice = f.alice();
        f.tracker.handle(new ClientboundHurtAnimationPacket(7, 0f), 1);
        int start = alice.hurtTime;
        f.tracker.tick();
        assertTrue("one tick takes the flash down", alice.hurtTime < start);
        for (int i = 0; i < 20; i++) {
            f.tracker.tick();
        }
        assertEquals("and it ends", 0, alice.hurtTime);
        assertEquals("no remote entity threw while ticking", 0, f.tracker.tickErrors());
    }

    @Test
    public void withTheMirrorOnAMoveIsInterpolatedAndWithItOffItSnaps() {
        for (boolean mirror : new boolean[]{true, false}) {
            Fixture f = new Fixture(mirror);
            LivingEntity alice = f.alice();
            assertNotNull(alice);
            VecDeltaCodec server = new VecDeltaCodec();
            server.setBase(new Vec3(0, 64, 0));
            VecDelta delta = server.tryEncode(new Vec3(0.75, 64, 0));
            f.tracker.handle(new ClientboundMoveEntityPacket.Pos(7, delta, true), 1);
            assertEquals("the server position is always the packet's", 0.75, f.tracker.get(7).x, 1e-3);
            if (mirror) {
                assertTrue("the entity has not arrived yet", alice.getX() < 0.75 - 0.1);
                double last = alice.getX();
                for (int i = 0; i < 6; i++) {
                    f.tracker.tick();
                    assertTrue("it only moves toward the server position", alice.getX() >= last - 1e-9);
                    last = alice.getX();
                }
                assertEquals("and arrives", 0.75, alice.getX(), 1e-3);
            } else {
                assertEquals("the entity is snapped", 0.75, alice.getX(), 1e-3);
            }
        }
    }

    /**
     * The arena teleports both fighters onto a pad and starts the fight a moment later, so the foe is added while the
     * mirror is still off. A client builds every entity in a client level, and 26.3 picks the entity's interpolation at
     * construction (SteppedInterpolationHandler.create: a client level interpolates, a server level only tracks). Built
     * outside the client view, the foe snapped to each move for the whole fight: the bot saw an approaching foe up to three
     * steps nearer than a client could (Grim Reach 3.0-3.5 on sprint-in hits, Phase 5 smoke-grim4).
     */
    @Test
    public void aFoeAddedBeforeTheMirrorWasOnIsInterpolatedOnceItIs() {
        Fixture f = new Fixture(false);
        f.tracker.setMirror(true);
        LivingEntity alice = f.alice();
        assertNotNull(alice);
        VecDeltaCodec server = new VecDeltaCodec();
        server.setBase(new Vec3(0, 64, 0));
        f.tracker.handle(new ClientboundMoveEntityPacket.Pos(7, server.tryEncode(new Vec3(0.75, 64, 0)), true), 1);
        assertTrue("the entity has not arrived yet: " + alice.getX(), alice.getX() < 0.75 - 0.1);
        for (int i = 0; i < 6; i++) {
            f.tracker.tick();
        }
        assertEquals("and arrives", 0.75, alice.getX(), 1e-3);
    }

    // handleEntityEvent forwards everything but three sound/particle ids to the entity. For a mob the death event sets its
    // health to 0; for a player it does not (vanilla: "if (!(this instanceof Player))"): a player's death reaches the client
    // as its health in the entity data. Either way the entity stays until the server removes it.
    @Test
    public void deathReachesAMobByTheEventAndAPlayerByItsHealthAndNeitherIsRemovedEarly() {
        Fixture f = new Fixture(true);
        LivingEntity alice = f.alice();
        assertFalse(alice.isDeadOrDying());
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundEntityEventPacket(alice, (byte) 3), 1);
        assertFalse("the death event alone does not kill a player", alice.isDeadOrDying());

        HeadlessPlayer server = new HeadlessPlayer(HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries()),
                new GameProfile(UUID.randomUUID(), "Server"));
        server.getEntityData().packDirty(); // drop the initial values
        server.setHealth(0f);
        var dirty = server.getEntityData().packDirty();
        assertNotNull(dirty);
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(7, dirty), 1);
        assertTrue("the health data does", alice.isDeadOrDying());
        assertNotNull("and the dead player is still there", f.tracker.commonEntity(7));
        boolean listed = false;
        for (var e : f.tracker.commonEntities()) {
            listed |= e == alice;
        }
        assertTrue("and listed, as a client's level keeps it", listed);

        f.tracker.handle(new ClientboundAddEntityPacket(8, UUID.randomUUID(), 4, 64, 4, 0f, 0f, EntityTypes.ZOMBIE, 0, Vec3.ZERO, 0.0), 1);
        LivingEntity zombie = (LivingEntity) f.tracker.commonEntity(8);
        assertNotNull(zombie);
        assertFalse(zombie.isDeadOrDying());
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundEntityEventPacket(zombie, (byte) 3), 1);
        assertTrue("a mob dies by the event", zombie.isDeadOrDying());

        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket(7), 1);
        assertNull(f.tracker.commonEntity(7));
    }

    // createEntityFromPacket: a player added before its tab-list entry is skipped
    @Test
    public void aPlayerWithNoTabListEntryIsSkippedLikeTheClientDoes() {
        Fixture f = new Fixture(true);
        UUID stranger = UUID.randomUUID();
        f.tracker.handle(new ClientboundAddEntityPacket(9, stranger, 3, 64, 3, 0f, 0f, EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        assertNull("no entity for it", f.tracker.commonEntity(9));
        assertEquals(1, f.tracker.skippedPlayers());
    }

    // handleEntityPositionSync: within 64 blocks interpolate, beyond snap
    @Test
    public void aPositionSyncInterpolatesNearAndSnapsFar() {
        Fixture f = new Fixture(true);
        LivingEntity alice = f.alice();
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket(7,
                net.minecraft.world.entity.PositionPath.of(new Vec3(2, 64, 0)), 0f, 0f, true), 1);
        assertTrue("near: not there yet", alice.getX() < 1.0);
        f.tracker.handle(new net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket(7,
                net.minecraft.world.entity.PositionPath.of(new Vec3(500, 64, 0)), 0f, 0f, true), 1);
        assertEquals("far: placed at once", 500.0, alice.getX(), 1e-6);
    }

    // handlePlayerInfoUpdate: putIfAbsent, so a second ADD does not replace the first profile
    @Test
    public void aRepeatedAddKeepsTheFirstProfile() {
        HeadlessTabList tab = new HeadlessTabList();
        UUID id = UUID.randomUUID();
        tab.apply(EnumSet.of(Action.ADD_PLAYER), List.of(row(id, "First", 1, GameType.SURVIVAL)));
        tab.apply(EnumSet.of(Action.ADD_PLAYER), List.of(row(id, "Second", 1, GameType.SURVIVAL)));
        assertEquals("First", tab.nameOf(id));
    }

    // the level's own order: commonTick (interpolation among it) and tick; the vanilla RemotePlayer has no physics
    @Test
    public void aRemotePlayerHasNoPhysicsAndDoesNotFall() {
        Fixture f = new Fixture(true);
        LivingEntity alice = f.alice();
        assertTrue(alice.noPhysics);
        double y = alice.getY();
        for (int i = 0; i < 30; i++) {
            f.tracker.tick();
        }
        assertEquals("a remote player is moved by packets only", y, alice.getY(), 1e-9);
    }
}
