/*
 * Ostinato: Phase 1 packet-sequence state machine test. New file, replaces no Baritone code.
 *
 * The fake server speaks vanilla: every clientbound packet is encoded and decoded with the real
 * ProtocolInfo codec for the current state and then delivered through Packet.handle(listener) -
 * exactly what Connection.genericsFtw does. Every serverbound packet the bot emits is encoded and
 * decoded with the real outbound codec, so sending a packet in the wrong protocol state fails here
 * instead of only failing against a live server.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.login.ClientLoginPacketListener;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.Assert.*;

public class HeadlessPacketSequenceTest {

    private static RegistryAccess.Frozen access;

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        access = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private FakeServer server;
    private HeadlessBot bot;

    @Before
    public void setup() {
        server = new FakeServer(access);
        bot = new HeadlessBot(server, "127.0.0.1", 25565, "HBot1",
                UUID.nameUUIDFromBytes("HBot1".getBytes()), access);
    }

    @Test
    public void handshakeHelloAndCompression() {
        bot.start();
        assertEquals(HeadlessBot.State.LOGIN, bot.state());
        assertEquals("127.0.0.1", server.initiateHost);
        assertEquals(25565, server.initiatePort);
        assertTrue("initiate must receive a ClientLoginPacketListener",
                server.initiateListener instanceof ClientLoginPacketListener);
        assertEquals(PacketFlow.CLIENTBOUND, ((ClientLoginPacketListener) server.initiateListener).flow());
        assertEquals(ConnectionProtocol.LOGIN, ((ClientLoginPacketListener) server.initiateListener).protocol());
        assertTrue(((ClientLoginPacketListener) server.initiateListener).isAcceptingMessages());

        assertEquals(1, server.count(ServerboundHelloPacket.class));
        ServerboundHelloPacket hello = server.first(ServerboundHelloPacket.class);
        assertEquals("HBot1", hello.name());
        assertNotNull(hello.profileId());

        server.deliver(new ClientboundLoginCompressionPacket(256));
        assertEquals(256, server.compressionThreshold);
    }

    @Test
    public void loginToConfigurationToPlayUsesTheExactVanillaOrder() {
        bot.start();
        server.deliver(new ClientboundLoginCompressionPacket(256));
        server.deliver(new ClientboundLoginFinishedPacket(
                new GameProfile(UUID.randomUUID(), "HBot1"), UUID.randomUUID()));

        assertEquals(HeadlessBot.State.CONFIGURATION, bot.state());
        server.assertOrder(
                ServerboundHelloPacket.class,
                ServerboundLoginAcknowledgedPacket.class);
        assertEquals(ConnectionProtocol.CONFIGURATION, server.inbound.id());
        assertEquals(ConnectionProtocol.CONFIGURATION, server.outbound.id());
        // Known packs is a *reply* to ClientboundSelectKnownPacks, not an entry packet.
        assertEquals(0, server.count(ServerboundSelectKnownPacks.class));
        // Brand + ClientInformation were emitted with the configuration codec.
        assertEquals(2, server.customPayloadAndInfo);

        server.deliver(new ClientboundSelectKnownPacks(List.of()));
        assertEquals(1, server.count(ServerboundSelectKnownPacks.class));
        assertTrue("empty selection forces full registry data",
                server.first(ServerboundSelectKnownPacks.class).knownPacks().isEmpty());
        server.deliver(new ClientboundUpdateTagsPacket(Map.of()));

        server.deliver(ClientboundFinishConfigurationPacket.INSTANCE);
        assertEquals(HeadlessBot.State.PLAY, bot.state());
        assertEquals(ConnectionProtocol.PLAY, server.inbound.id());
        assertEquals(ConnectionProtocol.PLAY, server.outbound.id());
        assertTrue(server.sentAfterInboundPlay.contains(ServerboundFinishConfigurationPacket.INSTANCE));
    }

    @Test
    public void playHandlesTeleportKeepAliveChunksAndPlayerLoaded() {
        toPlay();

        server.deliver(new ClientboundPlayerPositionPacket(17,
                new PositionMoveRotation(new Vec3(12.5, 70.0, -3.5), Vec3.ZERO, 90.0f, 0.0f),
                Set.of()));
        ServerboundAcceptTeleportationPacket ack = server.first(ServerboundAcceptTeleportationPacket.class);
        assertEquals(17, ack.id());
        assertEquals(12.5, ack.x(), 1e-9);
        assertEquals(70.0, ack.y(), 1e-9);
        assertEquals(-3.5, ack.z(), 1e-9);
        assertEquals(90.0f, ack.yRot(), 1e-6f);
        assertEquals(12.5, bot.x(), 1e-9);
        assertEquals(0L, bot.corrections());

        server.deliver(new ClientboundKeepAlivePacket(987654321L));
        assertEquals(987654321L, server.first(ServerboundKeepAlivePacket.class).getId());
        server.deliver(new ClientboundPingPacket(4242));
        assertEquals(4242, server.first(ServerboundPongPacket.class).getId());

        server.deliver(new ClientboundChunkBatchFinishedPacket(5));
        assertEquals(1, server.count(ServerboundChunkBatchReceivedPacket.class));
        // Ostinato: vanilla answers the batch in the handler, but PlayerLoaded comes from ClientPacketListener.tick on
        // the next client tick, and a new LocalPlayer (lastSentInput = Input.EMPTY) sends no PlayerInput for idle keys.
        assertEquals(0, server.count(ServerboundPlayerLoadedPacket.class));
        bot.tick();
        assertEquals(1, server.count(ServerboundPlayerLoadedPacket.class));
        assertEquals(0, server.count(ServerboundPlayerInputPacket.class));
        assertEquals(64.0f, server.first(ServerboundChunkBatchReceivedPacket.class).desiredChunksPerTick(), 1e-6f);

        // A second spawn teleport is a server correction, not a respawn.
        server.deliver(new ClientboundPlayerPositionPacket(18,
                new PositionMoveRotation(new Vec3(12.5, 70.0, -3.5), Vec3.ZERO, 90.0f, 0.0f),
                Set.of()));
        assertEquals(1L, bot.corrections());
    }

    @Test
    public void onePositionPacketAndClientTickEndEveryTick() {
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0, 64, 0), Vec3.ZERO, 0, 0), Set.of()));
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        server.clear();

        for (int i = 0; i < 40; i++) {
            bot.tick();
        }
        // Ostinato: once spawned, PlayerSim ticks every tick and ClientTickEnd ends
        // every client tick. Idle look is not repeated: vanilla sends PosRot once
        // (to establish look), then Pos only on the 20-tick reminder.
        int posRot = server.count(ServerboundMovePlayerPacket.PosRot.class);
        int pos = server.count(ServerboundMovePlayerPacket.Pos.class);
        assertEquals("idle must not repeat look, posRot=" + posRot + " pos=" + pos, 1, posRot);
        assertEquals(0, server.count(ServerboundMovePlayerPacket.Rot.class));
        assertEquals(40, server.count(ServerboundClientTickEndPacket.class));
    }

    /**
     * Ostinato: with inboundOnTick (the runners' mode) play packets wait for the bot's next tick and are handled at its
     * start, in arrival order, as vanilla's packet processor does: the teleport answer and the pong go out in that
     * order, before that tick's ClientTickEnd. KeepAlive is still answered on receipt (vanilla answers it off-thread).
     */
    @Test
    public void playPacketsAreHandledAtTheStartOfTheNextTick() {
        bot.setInboundOnTick(true);
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0, 64, 0), Vec3.ZERO, 0, 0), Set.of()));
        server.deliver(new ClientboundPingPacket(77));
        server.deliver(new ClientboundKeepAlivePacket(5L));
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        assertEquals("nothing handled before the tick", 0, server.count(ServerboundAcceptTeleportationPacket.class));
        assertEquals(0, server.count(ServerboundPongPacket.class));
        assertEquals("keep-alive answered at once", 1, server.count(ServerboundKeepAlivePacket.class));
        assertEquals(3, bot.queuedInbound());

        bot.tick();
        assertEquals(0, bot.queuedInbound());
        int accept = indexOf(ServerboundAcceptTeleportationPacket.class), pong = indexOf(ServerboundPongPacket.class),
                end = indexOf(ServerboundClientTickEndPacket.class);
        assertTrue("accept, pong, tick end: " + accept + " " + pong + " " + end, 0 <= accept && accept < pong && pong < end);
        assertEquals(77, server.first(ServerboundPongPacket.class).getId());
    }

    /**
     * Minecraft.runTick handles the queued packets, then ticks: handleMovePlayer only moves the player and sends the
     * accept, and the same tick's LocalPlayer.tick runs its physics and sendPosition from the teleported pose. The bot
     * skipped that tick's movement and sent only ClientTickEnd (left from when packets were handled mid-tick), one tick
     * of physics less than vanilla after every teleport and every anticheat setback.
     */
    @Test
    public void theTickAfterATeleportMovesAsVanillaDoes() {
        bot.setInboundOnTick(true);
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0.5, 70.0, 0.5), Vec3.ZERO, 0.0f, 0.0f), Set.of()));
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        for (int i = 0; i < 3; i++) {
            bot.tick();
        }
        int from = server.sent.size();
        server.deliver(new ClientboundPlayerPositionPacket(2,
                new PositionMoveRotation(new Vec3(8.5, 75.0, 8.5), Vec3.ZERO, 0.0f, 0.0f), Set.of()));
        bot.tick();
        List<Packet<?>> tick = server.sent.subList(from, server.sent.size());
        int accept = -1, move = -1, end = -1;
        for (int i = 0; i < tick.size(); i++) {
            Packet<?> p = tick.get(i);
            if (p instanceof ServerboundAcceptTeleportationPacket && accept < 0) accept = i;
            if (p instanceof ServerboundMovePlayerPacket && move < 0) move = i;
            if (p instanceof ServerboundClientTickEndPacket && end < 0) end = i;
        }
        assertTrue("accept, then the tick's move, then tick end: " + tick, 0 <= accept && accept < move && move < end);
        ServerboundMovePlayerPacket m = (ServerboundMovePlayerPacket) tick.get(move);
        assertTrue("the move carries the position", m.hasPosition());
        assertEquals("from the teleported x", 8.5, m.getX(0.0), 1e-9);
        assertEquals("from the teleported z", 8.5, m.getZ(0.0), 1e-9);
    }

    /**
     * ClientPacketListener.handleRespawn builds a new ClientLevel only when the dimension changes. Respawning in the
     * same dimension keeps the level and its chunks, which the server and Grim still count as on the client. The bot
     * cleared them on every respawn and fell through an arena pad it had already received (Grim GroundSpoof, scale-grim4).
     */
    @Test
    public void aRespawnKeepsTheChunksUnlessTheDimensionChanges() {
        toPlay();
        handle(respawn(net.minecraft.world.level.Level.OVERWORLD));
        bot.chunks().createEmptyChunk(0, 0);
        bot.chunks().createEmptyChunk(1, 0);
        assertEquals(2, bot.chunks().chunkCount());
        handle(respawn(net.minecraft.world.level.Level.OVERWORLD));
        assertEquals("same dimension: the level and its chunks stay", 2, bot.chunks().chunkCount());
        handle(respawn(net.minecraft.world.level.Level.NETHER));
        assertEquals("a new dimension is a new level", 0, bot.chunks().chunkCount());
    }

    /**
     * ClientPacketListener.handlePlayerCombatKill opens the DeathScreen, whose respawn button DeathScreen.tick enables
     * when its delayTicker reaches 20: no client with the death screen sends PERFORM_RESPAWN sooner. The bot sent it in
     * the death's own tick (Grim AntiKB/Simulation on the killing blow, Phase 5 scale-grim6). With the immediate_respawn
     * game rule (IMMEDIATE_RESPAWN game event, param 1) there is no screen and LocalPlayer.respawn() runs at once.
     */
    @Test
    public void aDeathWaitsForTheDeathScreensButton() {
        bot.setInboundOnTick(true);
        toPlay();
        server.deliver(new net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket(bot.playerId(),
                net.minecraft.network.chat.Component.literal("HBot1 was slain")));
        bot.tick(); // the death's tick: the queued kill is handled first
        assertTrue("dead from the kill on, before any SetHealth(0)", bot.isDead());
        for (int i = 1; i < 20; i++) {
            bot.tick();
            assertEquals("no respawn " + i + " ticks after the death", 0, respawns());
        }
        bot.tick();
        assertEquals("the button's first tick", 1, respawns());
        for (int i = 0; i < 40; i++) {
            bot.tick();
        }
        assertEquals("one click", 1, respawns());
        assertTrue("still dead until the server respawns it", bot.isDead());
        handle(respawn(net.minecraft.world.level.Level.OVERWORLD));
        assertFalse("respawned", bot.isDead());

        server.deliver(new net.minecraft.network.protocol.game.ClientboundGameEventPacket(
                net.minecraft.network.protocol.game.ClientboundGameEventPacket.IMMEDIATE_RESPAWN, 1.0f));
        bot.tick();
        server.deliver(new net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket(bot.playerId(),
                net.minecraft.network.chat.Component.literal("HBot1 was slain")));
        bot.tick();
        assertEquals("immediate_respawn: no death screen", 2, respawns());
    }

    private int respawns() {
        int n = 0;
        for (Packet<?> p : server.sent) {
            if (p instanceof net.minecraft.network.protocol.game.ServerboundClientCommandPacket c
                    && c.getAction() == net.minecraft.network.protocol.game.ServerboundClientCommandPacket.Action.PERFORM_RESPAWN) {
                n++;
            }
        }
        return n;
    }

    /** The bot's own handler for a packet the fake server cannot encode without the server's dimension registry. */
    private void handle(Packet<?> packet) {
        try {
            java.lang.reflect.Method dispatch = HeadlessBot.class.getDeclaredMethod("dispatch", Object.class);
            dispatch.setAccessible(true);
            dispatch.invoke(bot, packet);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static net.minecraft.network.protocol.game.ClientboundRespawnPacket respawn(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim) {
        net.minecraft.core.Holder<net.minecraft.world.level.dimension.DimensionType> type =
                net.minecraft.core.Holder.Reference.createStandAlone(
                        new net.minecraft.core.HolderOwner<net.minecraft.world.level.dimension.DimensionType>() { },
                        net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION_TYPE,
                                dim.identifier()));
        return new net.minecraft.network.protocol.game.ClientboundRespawnPacket(
                new net.minecraft.network.protocol.game.CommonPlayerSpawnInfo(type, dim, 0L,
                        net.minecraft.world.level.GameType.SURVIVAL, java.util.Optional.empty(), false, true,
                        java.util.Optional.empty(), 0, 63),
                (byte) 0);
    }

    private int indexOf(Class<?> type) {
        for (int i = 0; i < server.sent.size(); i++) {
            if (type.isInstance(server.sent.get(i))) return i;
        }
        return -1;
    }

    /**
     * Minecraft.tick runs pick and handleKeybinds, then level.tickEntities: a tick's crosshair and attack see each remote
     * entity where the last tick left it, and the entity takes its interpolation step after them. The bot stepped remote
     * entities first, so its agent saw a foe one interpolation step nearer than a client could (Grim Reach 3.0-3.6 on
     * Paper 26.3, Phase 5 smoke-grim3).
     */
    @Test
    public void theAgentSeesRemoteEntitiesWhereTheLastTickLeftThem() {
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0.5, 70.0, 0.5), Vec3.ZERO, 0.0f, 0.0f), Set.of()));
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        List<Double> seen = new ArrayList<>();
        bot.attachAgent(new baritone.api.headless.IHeadlessAgent() {
            @Override
            public void onAttach(baritone.api.context.BotContext context, baritone.api.headless.IHeadlessHost host) {
            }

            @Override
            public void onTick() {
                net.minecraft.world.entity.Entity foe = bot.entities().commonEntity(7);
                seen.add(foe == null ? Double.NaN : foe.getZ());
            }
        });
        bot.tick();
        assertTrue("the host is up", bot.hostAttached());
        bot.entities().setMirror(true);
        UUID foeId = UUID.randomUUID();
        // the tab list row, as the fight harness adds it (the packet's Entry constructor is not public)
        bot.tabList().apply(java.util.EnumSet.of(
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                List.of(new net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Entry(foeId,
                        new GameProfile(foeId, "Foe"), true, 12, net.minecraft.world.level.GameType.SURVIVAL, null, true, 0,
                        null)));
        server.deliver(new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(7, foeId, 0.5, 70.0, 4.5, 0f, 0f,
                net.minecraft.world.entity.EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0));
        bot.tick();
        assertNotNull("the foe is mirrored", bot.entities().commonEntity(7));
        double start = bot.entities().commonEntity(7).getZ();
        assertEquals(4.5, start, 1e-9);
        // two blocks nearer, as one relative move
        net.minecraft.network.protocol.game.VecDeltaCodec codec = new net.minecraft.network.protocol.game.VecDeltaCodec();
        codec.setBase(new Vec3(0.5, 70.0, 4.5));
        server.deliver(new net.minecraft.network.protocol.game.ClientboundMoveEntityPacket.Pos(7,
                codec.tryEncode(new Vec3(0.5, 70.0, 2.5)), true));
        int before = seen.size();
        bot.tick();
        double after = bot.entities().commonEntity(7).getZ();
        assertEquals("the tick's agent sees the foe where the last tick left it", start, seen.get(before), 1e-9);
        assertTrue("the foe took its interpolation step after the agent: " + after, after < start - 1e-6);
        bot.tick();
        assertEquals("the next tick's agent sees that step", after, seen.get(before + 1), 1e-9);
    }

    /**
     * Entity.setYRot keeps a teleport's yaw as it is (a client's yRot is continuous: 400, not 40), setXRot clamps the
     * pitch, and a relative rotation resolves against the continuous yaw. The accept carries that yaw and the next look
     * continues from it. Wrapped, the bot answered 40 where the server resolved 400 and its next look read as a 360
     * degree turn (Grim AimModulo360 right after the arena teleports, Phase 5 scale-grim1).
     */
    @Test
    public void aTeleportKeepsTheYawContinuousAsEntitySetYRotDoes() {
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0.5, 70.0, 0.5), Vec3.ZERO, 400.0f, 100.0f), Set.of()));
        ServerboundAcceptTeleportationPacket first = server.first(ServerboundAcceptTeleportationPacket.class);
        assertEquals("the yaw as the packet set it", 400.0f, first.yRot(), 0.0f);
        assertEquals("the pitch clamped as setXRot does", 90.0f, first.xRot(), 0.0f);
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        bot.tick();
        bot.tick();
        int from = server.sent.size();
        // a teleport that keeps the look (/tp x y z): rotation relative, deltas 0
        server.deliver(new ClientboundPlayerPositionPacket(2,
                new PositionMoveRotation(new Vec3(5.5, 70.0, 5.5), Vec3.ZERO, 0.0f, 0.0f),
                java.util.EnumSet.of(net.minecraft.world.entity.Relative.Y_ROT, net.minecraft.world.entity.Relative.X_ROT)));
        ServerboundAcceptTeleportationPacket second = null;
        for (Packet<?> p : server.sent.subList(from, server.sent.size())) {
            if (p instanceof ServerboundAcceptTeleportationPacket a) {
                second = a;
            }
        }
        assertNotNull(second);
        assertEquals("a kept look stays 400, not 40", 400.0f, second.yRot(), 0.0f);
        for (int i = 0; i < 4; i++) {
            bot.tick();
        }
        int looks = 0;
        for (Packet<?> p : server.sent) {
            if (p instanceof ServerboundMovePlayerPacket m && m.hasRotation()) {
                looks++;
                assertEquals("every look continues from 400: " + m.getYRot(0f), 400.0f, m.getYRot(0f), 32.0f);
            }
        }
        assertTrue("the bot looked at least once", looks > 0);
    }

    /**
     * ClientPacketListener.handleSetEntityData assigns the server's values to the LocalPlayer as well, and isSprinting()
     * reads the shared flag: what the server says about this player's sprint is the body's until its own tick changes
     * it. The bot ignored it, and attacked as a non-sprinter right after the server had marked it sprinting, without the
     * knockback-hit slow-down Grim then applied (AntiKB 0.16, Phase 5 scale-grim1).
     */
    @Test
    public void theServersSprintBitForThisPlayerIsTheBodys() {
        toPlay();
        server.deliver(new ClientboundPlayerPositionPacket(1,
                new PositionMoveRotation(new Vec3(0.5, 70.0, 0.5), Vec3.ZERO, 0.0f, 0.0f), Set.of()));
        server.deliver(new ClientboundChunkBatchFinishedPacket(1));
        bot.tick();
        assertNotNull("the movement is up", bot.movement());
        assertFalse(bot.movement().sim().sprinting);
        server.deliver(new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(bot.playerId(), List.of(
                new net.minecraft.network.syncher.SynchedEntityData.DataValue<>(0,
                        net.minecraft.network.syncher.EntityDataSerializers.BYTE, (byte) 0x08))));
        assertTrue("the server marked this player sprinting", bot.movement().sim().sprinting);
        server.deliver(new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(bot.playerId(), List.of(
                new net.minecraft.network.syncher.SynchedEntityData.DataValue<>(0,
                        net.minecraft.network.syncher.EntityDataSerializers.BYTE, (byte) 0x00))));
        assertFalse("and stopped it", bot.movement().sim().sprinting);
    }

    @Test
    public void listenerProxyAnswersTheContractForAllThreePhases() {
        bot.start();
        assertNotNull(server.inbound);
        assertEquals(ConnectionProtocol.LOGIN, server.inbound.id());
        assertTrue(server.listener.isAcceptingMessages());
        assertEquals(PacketFlow.CLIENTBOUND, server.listener.flow());
        assertEquals(ConnectionProtocol.LOGIN, server.listener.protocol());

        toPlay();
        assertEquals(ConnectionProtocol.PLAY, server.listener.protocol());
        assertEquals(PacketFlow.CLIENTBOUND, server.listener.flow());
        assertTrue(server.listener.isAcceptingMessages());
    }

    private void toPlay() {
        if (bot.state() == HeadlessBot.State.PLAY) {
            return;
        }
        bot.start();
        server.deliver(new ClientboundLoginFinishedPacket(
                new GameProfile(UUID.randomUUID(), "HBot1"), UUID.randomUUID()));
        server.deliver(ClientboundFinishConfigurationPacket.INSTANCE);
    }

    // ------------------------------------------------------------------ fake server

    private static final class FakeServer implements HeadlessTransport {

        final RegistryAccess.Frozen access;
        final List<Packet<?>> sent = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final List<Object> sentAfterInboundPlay = new ArrayList<>();

        String initiateHost;
        int initiatePort;
        ClientLoginPacketListener initiateListener;
        ProtocolInfo<?> inbound = LoginProtocols.CLIENTBOUND;
        ProtocolInfo<?> outbound = LoginProtocols.SERVERBOUND;
        PacketListener listener;
        int compressionThreshold = -1;
        int customPayloadAndInfo;

        FakeServer(RegistryAccess.Frozen access) {
            this.access = access;
        }

        @Override
        public void initiate(String host, int port, ClientLoginPacketListener loginListener) {
            initiateHost = host;
            initiatePort = port;
            initiateListener = loginListener;
            inbound = LoginProtocols.CLIENTBOUND;
            listener = loginListener;
            outbound = LoginProtocols.SERVERBOUND;
            // The real initiate also sends the handshake packet; verify it with vanilla's codec.
            events.add("initiate");
        }

        @Override
        public void send(Packet<?> packet) {
            // Encode + decode with the *current outbound protocol codec*. A packet sent in the wrong
            // state (e.g. a config packet after the outbound switch to PLAY) throws here.
            ByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            encode(outbound, buf, packet);
            Packet<?> decoded = decode(outbound, buf);
            assertEquals("codec round trip changed the packet type", packet.getClass(), decoded.getClass());
            assertEquals("codec round trip left bytes unread", 0, buf.readableBytes());
            sent.add(packet);
            if (packet instanceof net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
                    || packet instanceof net.minecraft.network.protocol.common.ServerboundClientInformationPacket) {
                customPayloadAndInfo++;
            }
            if (inbound != null && inbound.id() == ConnectionProtocol.PLAY && sentAfterInboundPlay.isEmpty()) {
                sentAfterInboundPlay.add(packet);
            }
            events.add("send " + packet.getClass().getSimpleName());
        }

        @Override
        public void setupInbound(ProtocolInfo<?> info, PacketListener newListener) {
            inbound = info;
            listener = newListener;
            events.add("inbound " + info.id());
            if (info.id() == ConnectionProtocol.PLAY) {
                sentAfterInboundPlay.clear();
            }
        }

        @Override
        public void setupOutbound(ProtocolInfo<?> info) {
            outbound = info;
            events.add("outbound " + info.id());
        }

        @Override
        public void setupCompression(int threshold, boolean rejectBadPackets) {
            compressionThreshold = threshold;
            events.add("compression " + threshold);
        }

        @Override
        public void tick() {
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        /** Fake server -> bot, through the real clientbound codec and Packet.handle(listener). */
        @SuppressWarnings("rawtypes")
        void deliver(Packet<?> packet) {
            ByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            encode(inbound, buf, packet);
            Packet decoded = decode(inbound, buf);
            assertEquals("clientbound codec round trip changed the packet type",
                    packet.getClass(), decoded.getClass());
            assertEquals("clientbound codec round trip left bytes unread", 0, buf.readableBytes());
            decoded.handle(listener);
        }

        <T extends Packet<?>> int count(Class<T> type) {
            int n = 0;
            for (Packet<?> p : sent) {
                if (type.isInstance(p)) {
                    n++;
                }
            }
            return n;
        }

        @SuppressWarnings("unchecked")
        <T> T first(Class<T> type) {
            for (Packet<?> p : sent) {
                if (type.isInstance(p)) {
                    return (T) p;
                }
            }
            fail("no packet of type " + type.getSimpleName() + " in " + events);
            return null;
        }

        void clear() {
            sent.clear();
            events.clear();
            sentAfterInboundPlay.clear();
        }

        void assertOrder(Class<?>... expected) {
            int at = 0;
            for (Packet<?> p : sent) {
                if (at < expected.length && expected[at].isInstance(p)) {
                    at++;
                }
            }
            assertEquals("expected serverbound order " + java.util.Arrays.toString(expected)
                    + " in " + events, expected.length, at);
        }

        /** Every n-th packet in the recorded sequence must be a ClientTickEnd. */
        void assertEveryNth(int n, Class<?> type) {
            Predicate<Packet<?>> isType = type::isInstance;
            int ticks = 0;
            for (int i = 0; i < sent.size(); i++) {
                if (isType.test(sent.get(i))) {
                    assertTrue("ClientTickEnd at unexpected index " + i + " in " + events,
                            (i + 1) % n == 0);
                    ticks++;
                }
            }
            assertTrue(ticks > 0);
        }
    }

    /** Raw StreamCodec calls let the test pass a Packet<?> without generic gymnastics. */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void encode(ProtocolInfo info, ByteBuf buf, Packet packet) {
        ((net.minecraft.network.codec.StreamCodec) info.codec()).encode(buf, packet);
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static Packet decode(ProtocolInfo info, ByteBuf buf) {
        return (Packet) ((net.minecraft.network.codec.StreamCodec) info.codec()).decode(buf);
    }
}
