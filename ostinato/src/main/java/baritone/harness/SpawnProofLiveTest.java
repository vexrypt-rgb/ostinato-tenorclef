/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.harness;

import baritone.Baritone;
import baritone.api.event.events.TickEvent;
import baritone.api.event.events.type.EventState;
import baritone.api.event.listener.AbstractGameEventListener;
import baritone.process.SpawnProofProcess;
import baritone.spawn.SpawnBox;
import baritone.spawn.SpawnFixture;
import baritone.spawn.SpawnProofReport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for {@code #spawnproof}
 * ({@code -Dostinato.testHarness=true -Dostinato.spawntest=true [-Dostinato.spawntest.exit=true]}).
 * <p>
 * Builds {@link SpawnFixture} (room, doorway, tunnel, cave, bottom-slab and glass patches, a light wall, a terrace, a
 * pit and one sealed pocket) in a fresh Peaceful world, selects it with {@code #sel}, and drives the bot only through
 * the normal commands ({@code #spawnproof survey}, {@code #spawnproof light}). The verdict never comes from the
 * bot's own reading: an observer on the integrated SERVER world asks vanilla itself, with
 * {@code SpawnPlacementTypes.ON_GROUND}, {@code Monster.isDarkEnoughToSpawn} and the server's own block light, which
 * cells could spawn a zombie, and counts every torch in a margin far wider than the selection.
 * <p>
 * Scenario FULL gives the bot plenty of torches. Scenario SHORT gives it one, and must end reporting the dark cells it
 * left behind rather than claiming success.
 */
public final class SpawnProofLiveTest implements AbstractGameEventListener {

    private static final int RUN_TIMEOUT_TICKS = 9000;
    private static final int ORIGIN_X = 200;
    private static final int ORIGIN_Y = 120;
    private static final int ORIGIN_Z = 400;
    private static final int SCENARIO_STRIDE_Z = 60;
    private static final int OBSERVER_MARGIN = 12;

    private enum Scenario {
        FULL(64), SHORT(1);

        final int torches;

        Scenario(int torches) {
            this.torches = torches;
        }
    }

    private enum State {
        TITLE_OPEN_CREATE, TITLE_CLICK_CREATE, WAIT_WORLD, BUILD_FIXTURE, WAIT_SYNC,
        RUN_SURVEY, RUN_LIGHT, WAIT_DONE, SETTLE_SERVER, VERIFY, DONE
    }

    private final Baritone baritone;
    private State state = State.TITLE_OPEN_CREATE;
    /** {@code -Dostinato.spawntest.only=SHORT} runs one scenario (quicker bisecting). */
    private static final String ONLY = System.getProperty("ostinato.spawntest.only");
    private Scenario scenario = ONLY == null ? Scenario.FULL : Scenario.valueOf(ONLY);
    private int ticks;
    private int titleWait;
    private int syncQuiet;
    private BufferedWriter logOut;

    private int origX, origY, origZ;
    private Observed before;
    private int torchesBeforeSurvey;
    private String surveyText = "";
    private int failures;
    private int scenariosPassed;

    private SpawnProofLiveTest(Baritone baritone) {
        this.baritone = baritone;
    }

    public static void install(Baritone b) {
        if (!Boolean.getBoolean("ostinato.spawntest")) {
            return;
        }
        System.out.println("[spawntest] installed (FULL + SHORT scenarios)");
        b.getGameEventHandler().registerEventListener(new SpawnProofLiveTest(b));
    }

    private void log(String line) {
        System.out.println("[spawntest] " + line);
        try {
            if (logOut == null && Minecraft.getInstance() != null) {
                logOut = Files.newBufferedWriter(Minecraft.getInstance().gameDirectory.toPath().resolve("spawntest-result.txt"),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            if (logOut != null) {
                logOut.write("[spawntest] " + line);
                logOut.newLine();
                logOut.flush();
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public void onTick(TickEvent event) {
        if (event.getState() != EventState.PRE || state == State.DONE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (state == State.TITLE_OPEN_CREATE) {
            if (mc.player != null && mc.level != null && mc.getSingleplayerServer() != null) {
                state = State.WAIT_WORLD;
                ticks = 0;
            } else if (mc.gui.screen() instanceof TitleScreen) {
                mc.options.pauseOnLostFocus = false;
                log("Opening CreateWorldScreen from TitleScreen");
                CreateWorldScreen.openFresh(mc, () -> {});
                titleWait = 40;
                state = State.TITLE_CLICK_CREATE;
            } else if (mc.gui.screen() != null && mc.gui.screen().getClass().getSimpleName().contains("Onboarding")) {
                mc.options.onboardAccessibility = false;
                mc.options.save();
                mc.gui.setScreen(new TitleScreen());
            }
            return;
        }
        if (state == State.TITLE_CLICK_CREATE) {
            if (--titleWait <= 0 && mc.gui.screen() instanceof CreateWorldScreen screen) {
                screen.getUiState().setSeed(System.getProperty("ostinato.seed", "90263"));
                for (var child : screen.children()) {
                    if (child instanceof Button button && button.getMessage().getString().contains("Create New World")) {
                        button.onPress(new net.minecraft.client.input.InputWithModifiers() {
                            @Override public int input() { return 0; }
                            @Override public int modifiers() { return 0; }
                        });
                        state = State.WAIT_WORLD;
                        ticks = 0;
                        break;
                    }
                }
            }
            return;
        }
        if (event.getType() != TickEvent.Type.IN || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
            return;
        }
        ServerLevel level = mc.getSingleplayerServer().overworld();
        ServerPlayer player = mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
        if (level == null || player == null) {
            return;
        }

        switch (state) {
            case WAIT_WORLD -> {
                if (++ticks >= 60) {
                    mc.options.pauseOnLostFocus = false;
                    mc.getSingleplayerServer().submit(() -> {
                        var srv = mc.getSingleplayerServer();
                        srv.setDifficulty(Difficulty.PEACEFUL, true);
                        level.getGameRules().set(GameRules.SPAWN_MOBS, false, srv);
                        srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), "gamerule advance_time false");
                        srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), "time set midnight");
                    }).join();
                    ticks = 0;
                    beginScenario(mc, player);
                }
            }
            case BUILD_FIXTURE -> {
                buildFixture(mc, level, player);
                syncQuiet = 0;
                ticks = 0;
                state = State.WAIT_SYNC;
            }
            case WAIT_SYNC -> {
                ticks++;
                if (mc.player.isDeadOrDying()) {
                    log(scenario + " FAIL player died before the run");
                    failures++;
                    state = State.DONE;
                    return;
                }
                int mismatches = clientMismatches(mc);
                syncQuiet = mismatches == 0 ? syncQuiet + 1 : 0;
                if (ticks < 40 || (syncQuiet < 80 && ticks < 900)) {
                    return;
                }
                if (mismatches != 0) {
                    log(scenario + " WARNING client still differs from the fixture in " + mismatches + " cell(s) after " + ticks + " ticks");
                }
                before = observe(mc, level);
                torchesBeforeSurvey = before.torchesInMargin;
                log(scenario + " fixture ready after " + ticks + " ticks: " + before.describe());
                state = State.RUN_SURVEY;
            }
            case RUN_SURVEY -> {
                baritone.getCommandManager().execute("sel clear");
                baritone.getCommandManager().execute(String.format(Locale.ROOT, "sel pos1 %d %d %d",
                        origX + SpawnFixture.MIN_X, origY + SpawnFixture.MIN_Y, origZ + SpawnFixture.MIN_Z));
                baritone.getCommandManager().execute(String.format(Locale.ROOT, "sel pos2 %d %d %d",
                        origX + SpawnFixture.MAX_X, origY + SpawnFixture.MAX_Y, origZ + SpawnFixture.MAX_Z));
                log(scenario + " executing: #spawnproof survey");
                baritone.getCommandManager().execute("spawnproof survey");
                SpawnProofReport r = baritone.getSpawnProofProcess().lastReport();
                surveyText = r == null ? "no report" : r.format();
                log(scenario + " survey: eligibleDark(reachable)=" + (r == null ? -1 : r.remainingEligible)
                        + " unresolved=" + (r == null ? -1 : r.unresolvedUnreachable) + " notSpawnable=" + (r == null ? -1 : r.notSpawnable));
                Observed afterSurvey = observe(mc, level);
                boolean readOnly = afterSurvey.torchesInMargin == torchesBeforeSurvey;
                log(scenario + " survey read-only=" + readOnly);
                if (!readOnly) {
                    failures++;
                }
                state = State.RUN_LIGHT;
            }
            case RUN_LIGHT -> {
                log(scenario + " executing: #spawnproof light");
                baritone.getCommandManager().execute("spawnproof light");
                ticks = 0;
                state = State.WAIT_DONE;
            }
            case WAIT_DONE -> {
                SpawnProofProcess proc = baritone.getSpawnProofProcess();
                ticks++;
                if (ticks % 200 == 0) {
                    log(scenario + " t=" + ticks + " " + proc.status() + " goal=" + baritone.getPathingBehavior().getGoal()
                            + " builderActive=" + baritone.getBuilderProcess().isActive() + " feet=" + mc.player.blockPosition().toShortString()
                            + " torchesHeld=" + countTorchesHeld(mc));
                }
                boolean terminal = proc.outcome().terminal();
                if (terminal || ticks >= RUN_TIMEOUT_TICKS) {
                    if (!terminal) {
                        log(scenario + " TIMEOUT status=" + proc.status());
                        proc.cancel();
                    }
                    log(scenario + " process done after " + ticks + " ticks outcome=" + proc.outcome());
                    ticks = 0;
                    state = State.SETTLE_SERVER;
                }
            }
            case SETTLE_SERVER -> {
                if (++ticks >= 60) {
                    state = State.VERIFY;
                }
            }
            case VERIFY -> {
                verify(mc, level);
                nextScenario(mc, player);
            }
            default -> {
            }
        }
    }

    private static int countTorchesHeld(Minecraft mc) {
        int n = 0;
        for (int i = 0; i < mc.player.getInventory().getContainerSize(); i++) {
            ItemStack st = mc.player.getInventory().getItem(i);
            if (st.is(Items.TORCH)) n += st.getCount();
        }
        return n;
    }

    private void beginScenario(Minecraft mc, ServerPlayer player) {
        origX = ORIGIN_X;
        origY = ORIGIN_Y;
        origZ = ORIGIN_Z + scenario.ordinal() * SCENARIO_STRIDE_Z;
        ticks = 0;
        state = State.BUILD_FIXTURE;
    }

    private void nextScenario(Minecraft mc, ServerPlayer player) {
        if (ONLY == null && scenario == Scenario.FULL) {
            scenario = Scenario.SHORT;
            beginScenario(mc, player);
            return;
        }
        log(String.format(Locale.ROOT, "SUMMARY scenariosPassed=%d/%d failures=%d", scenariosPassed, ONLY == null ? 2 : 1, failures));
        state = State.DONE;
        if (Boolean.getBoolean("ostinato.spawntest.exit")) {
            mc.execute(mc::stop);
        }
    }

    // ------------------------------------------------------------------ world

    private BlockState state(SpawnFixture.Kind k) {
        return switch (k) {
            case AIR -> Blocks.AIR.defaultBlockState();
            case STONE -> Blocks.STONE.defaultBlockState();
            case SLAB_BOTTOM -> Blocks.OAK_SLAB.defaultBlockState();
            case GLASS -> Blocks.GLASS.defaultBlockState();
        };
    }

    private void buildFixture(Minecraft mc, ServerLevel level, ServerPlayer player) {
        mc.getSingleplayerServer().submit(() -> {
            for (int x = -1; x <= SpawnFixture.MAX_X + 1; x++) {
                for (int z = -1; z <= SpawnFixture.MAX_Z + 1; z++) {
                    for (int y = -3; y <= 6; y++) {
                        level.setBlock(new BlockPos(origX + x, origY + y, origZ + z), state(SpawnFixture.kind(x, y, z)), 3);
                    }
                }
            }
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.getInventory().add(new ItemStack(Items.TORCH, scenario.torches));
            player.teleportTo(origX + SpawnFixture.START_X + 0.5, origY + SpawnFixture.START_Y, origZ + SpawnFixture.START_Z + 0.5);
        }).join();
    }

    /** Cells of the surveyed box (plus floor and head layers) whose client block is not what the fixture put there. */
    private int clientMismatches(Minecraft mc) {
        int bad = 0;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = SpawnFixture.MIN_X; x <= SpawnFixture.MAX_X; x++) {
            for (int z = SpawnFixture.MIN_Z; z <= SpawnFixture.MAX_Z; z++) {
                for (int y = SpawnFixture.MIN_Y - 1; y <= SpawnFixture.MAX_Y + 1; y++) {
                    at.set(origX + x, origY + y, origZ + z);
                    if (!mc.level.isLoaded(at) || mc.level.getBlockState(at).getBlock() != state(SpawnFixture.kind(x, y, z)).getBlock()) {
                        bad++;
                    }
                }
            }
        }
        return bad;
    }

    // ------------------------------------------------------------------ independent observer (server world, vanilla rules)

    private record Observed(int spawnableOutsidePocket, int spawnableInPocket, int litSpawnCapable,
                            int torchesInMargin, int torchesOutsideBox) {
        String describe() {
            return String.format(Locale.ROOT, "serverSpawnable=%d (pocket %d) litSpawnCapable=%d torchesInMargin=%d outsideBox=%d",
                    spawnableOutsidePocket + spawnableInPocket, spawnableInPocket, litSpawnCapable, torchesInMargin, torchesOutsideBox);
        }
    }

    private Observed observe(Minecraft mc, ServerLevel level) {
        Observed[] out = new Observed[1];
        mc.getSingleplayerServer().submit(() -> {
            int outside = 0, inPocket = 0, lit = 0, torches = 0, torchesOut = 0;
            SpawnBox box = SpawnFixture.box();
            SpawnBox pocket = SpawnFixture.pocket();
            var random = level.getRandom();
            for (int x = box.minX() - OBSERVER_MARGIN; x <= box.maxX() + OBSERVER_MARGIN; x++) {
                for (int z = box.minZ() - OBSERVER_MARGIN; z <= box.maxZ() + OBSERVER_MARGIN; z++) {
                    for (int y = box.minY() - OBSERVER_MARGIN; y <= box.maxY() + OBSERVER_MARGIN; y++) {
                        BlockPos pos = new BlockPos(origX + x, origY + y, origZ + z);
                        if (level.getBlockState(pos).is(Blocks.TORCH) || level.getBlockState(pos).is(Blocks.WALL_TORCH)) {
                            torches++;
                            if (!box.contains(x, y, z)) {
                                torchesOut++;
                            }
                        }
                        if (!box.contains(x, y, z)) {
                            continue;
                        }
                        boolean geometry = SpawnPlacementTypes.ON_GROUND.isSpawnPositionOk(level, pos, EntityTypes.ZOMBIE)
                                && (level.noCollision(EntityTypes.ZOMBIE.getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5))
                                || level.noCollision(EntityTypes.SPIDER.getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)));
                        if (!geometry) {
                            continue;
                        }
                        boolean dark = false;
                        for (int t = 0; t < 24 && !dark; t++) {
                            dark = Monster.isDarkEnoughToSpawn(level, pos, random);
                        }
                        if (dark) {
                            if (pocket.contains(x, y, z)) {
                                inPocket++;
                            } else {
                                outside++;
                            }
                        } else if (!pocket.contains(x, y, z) && level.getBrightness(LightLayer.BLOCK, pos) > 0) {
                            lit++;
                        }
                    }
                }
            }
            out[0] = new Observed(outside, inPocket, lit, torches, torchesOut);
        }).join();
        return out[0];
    }

    private void verify(Minecraft mc, ServerLevel level) {
        SpawnProofProcess proc = baritone.getSpawnProofProcess();
        SpawnProofReport r = proc.lastReport();
        Observed after = observe(mc, level);
        log(scenario + " observer after: " + after.describe());
        if (r == null) {
            log(scenario + " FAIL no report");
            failures++;
            return;
        }
        for (String line : r.format().split("\n")) {
            log(scenario + " report| " + line);
        }
        boolean ok;
        if (scenario == Scenario.FULL) {
            SpawnBox expectPocket = SpawnFixture.pocket();
            boolean pocketListed = r.pockets.size() == 1
                    && r.pockets.get(0).bounds().minX() == origX + expectPocket.minX()
                    && r.pockets.get(0).bounds().maxX() == origX + expectPocket.maxX()
                    && r.pockets.get(0).bounds().minZ() == origZ + expectPocket.minZ()
                    && r.pockets.get(0).bounds().maxZ() == origZ + expectPocket.maxZ()
                    && r.pockets.get(0).cells() == after.spawnableInPocket;
            ok = proc.outcome().succeeded()
                    && after.spawnableOutsidePocket == 0                  // 1: no eligible dark cell left in the verified area
                    && before.spawnableOutsidePocket > 0                  // the fixture really was dark
                    && pocketListed && r.unresolvedUnreachable == after.spawnableInPocket   // 2: pocket listed as unresolved
                    && after.torchesOutsideBox == 0                       // 3: nothing outside the selection
                    && after.torchesInMargin == r.torchesPlaced
                    && r.remainingEligible == 0
                    && r.verifiedSafe == after.litSpawnCapable            // the bot's "verified" equals vanilla's own count
                    && r.baseline != null;
            log(String.format(Locale.ROOT,
                    "FULL ok=%s torches=%d (planned %d) fixedGridBest=%d (pitch %d) fixedGridAnchored=%d (pitch %d) rounds=%d settled=%s"
                            + " serverSpawnableBefore=%d after=%d pocketSpawnable=%d verifiedSafe=%d vanillaLit=%d",
                    ok, r.torchesPlaced, r.torchesPlannedFirst,
                    r.baseline == null ? -1 : r.baseline.torches(), r.baseline == null ? 0 : r.baseline.pitch(),
                    r.baseline == null ? -1 : r.baseline.anchoredTorches(), r.baseline == null ? 0 : r.baseline.anchoredPitch(),
                    r.rounds, r.settled, before.spawnableOutsidePocket + before.spawnableInPocket,
                    after.spawnableOutsidePocket, after.spawnableInPocket, r.verifiedSafe, after.litSpawnCapable));
        } else {
            ok = !proc.outcome().succeeded()
                    && r.torchesPlaced <= 1
                    && r.remainingEligible > 0
                    && r.remainingEligible == after.spawnableOutsidePocket   // it reports exactly the cells vanilla would still spawn on
                    && after.torchesOutsideBox == 0;
            log(String.format(Locale.ROOT, "SHORT ok=%s torches=%d reportedRemaining=%d serverSpawnableOutsidePocket=%d outcome=%s",
                    ok, r.torchesPlaced, r.remainingEligible, after.spawnableOutsidePocket, proc.outcome()));
        }
        if (ok) {
            scenariosPassed++;
        } else {
            failures++;
        }
    }
}
