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
import baritone.behavior.RegionUpkeep;
import baritone.behavior.RegionUpkeepBehavior;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.swarm.rts.RegionBaseline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for Region Upkeep Wave 2 ({@code #baseline}).
 * <pre>
 *   -Dostinato.testHarness=true -Dostinato.upkeeptest=v2 -Dostinato.upkeeptest.world=NAME [-Dostinato.upkeeptest.exit=true]
 * </pre>
 * Exercises all 4 Wave 2 pass cases through the normal {@code #baseline} player entry point on a fresh Peaceful flat
 * survival world, with every assertion verified independently against the integrated server world and containers:
 * <ol>
 *   <li>Small 6-block masonry patch with empty bot inventory -> automatic standing-policy detection, exact supply chest
 *       withdrawal (64 -> 58), settle-verified repair of all 6 blocks, doorway and wall chest untouched.</li>
 *   <li>Out-of-policy non-masonry edits (oak planks) and newly placed container (barrel with emeralds) -> untouched
 *       and reported for player review.</li>
 *   <li>Large unexpected 24-block removal exceeding policy cap (16) -> pauses and flags for player review without
 *       withdrawing or auto-restoring any blocks.</li>
 *   <li>Supply chest short on materials (2 bricks for 6 missing) -> inspects chest live, reports exact remaining
 *       deficit ({@code stone_bricks 4 short (has 0, chest 2, needs 6)}), zero partial withdrawal or partial repair.</li>
 * </ol>
 */
public final class RegionUpkeepV2LiveTest implements AbstractGameEventListener {

    private static final int WALL_X0 = 4;
    private static final int WALL_X1 = 13;
    private static final int WALL_Z = 6;
    private static final int WALL_H = 4;
    private static final int CHEST_X = 10;
    private static final int DOOR_X = 7;
    private static final int SUPPLY_X = 4;
    private static final int SUPPLY_Z = 2;
    private static final int CASE1_TIMEOUT_TICKS = 3000;
    private static final int CASE4_TIMEOUT_TICKS = 1200;

    private enum State {
        TITLE, WAIT_WORLD, BUILD, WAIT_SYNC, CONFIGURE,
        CASE1_DAMAGE, CASE1_WAIT,
        CASE3_SETUP, CASE3_VERIFY, CASE3_CLEANUP,
        CASE2_SETUP, CASE2_VERIFY, CASE2_CLEANUP,
        CASE4_SETUP, CASE4_WAIT,
        STOP_CHECK, DONE
    }

    private final Baritone baritone;
    private final String world;
    private State state = State.TITLE;
    private int ticks;
    private int wait;
    private int stage;
    private boolean opening;
    private BufferedWriter logOut;
    private final List<String> failures = new ArrayList<>();

    private int baseY;
    private List<ItemStack> wallChestBefore = List.of();
    private Map<Long, BlockState> serverBefore = new HashMap<>();

    private RegionUpkeepV2LiveTest(Baritone baritone) {
        this.baritone = baritone;
        this.world = System.getProperty("ostinato.upkeeptest.world", "upkeep_v2_fixture");
    }

    public static void install(Baritone b) {
        if (!"v2".equals(System.getProperty("ostinato.upkeeptest"))) {
            return;
        }
        System.out.println("[upkeeptest-v2] installed");
        b.getGameEventHandler().registerEventListener(new RegionUpkeepV2LiveTest(b));
    }

    private void log(String line) {
        String tag = "[upkeeptest-v2] ";
        System.out.println(tag + line);
        try {
            if (logOut == null && Minecraft.getInstance() != null) {
                logOut = Files.newBufferedWriter(
                        Minecraft.getInstance().gameDirectory.toPath().resolve("upkeeptest-v2-result.txt"),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            if (logOut != null) {
                logOut.write(tag + line);
                logOut.newLine();
                logOut.flush();
            }
        } catch (IOException ignored) {
            // stdout still has it
        }
    }

    private void check(boolean ok, String what) {
        log((ok ? "PASS " : "FAIL ") + what);
        if (!ok) {
            failures.add(what);
        }
    }

    private void cmd(String c) {
        log("player command: #" + c);
        check(baritone.getCommandManager().execute(c), "command accepted: #" + c);
    }

    private BlockPos wall(int x, int dy) {
        return new BlockPos(x, baseY + dy, WALL_Z);
    }

    private BlockPos supplyPos() {
        return new BlockPos(SUPPLY_X, baseY, SUPPLY_Z);
    }

    private String wallBox() {
        return WALL_X0 + "," + baseY + "," + WALL_Z + ":" + WALL_X1 + "," + (baseY + WALL_H - 1) + "," + WALL_Z;
    }

    private String cell(int x, int dy) {
        return x + "," + (baseY + dy) + "," + WALL_Z;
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
        try {
            step(mc, event);
        } catch (RuntimeException | Error t) {
            log("HARNESS ERROR " + t);
            t.printStackTrace();
            failures.add("harness error " + t);
            finish(mc);
        }
    }

    private void step(Minecraft mc, TickEvent event) {
        if (state == State.TITLE) {
            title(mc);
            return;
        }
        if (event.getType() != TickEvent.Type.IN || mc.player == null || mc.level == null
                || mc.getSingleplayerServer() == null) {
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
                        srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), "time set noon");
                    }).join();
                    ticks = 0;
                    state = State.BUILD;
                }
            }
            case BUILD -> {
                buildFixture(mc, level, player);
                wait = 0;
                state = State.WAIT_SYNC;
            }
            case WAIT_SYNC -> {
                if (++wait < 40 || !clientSeesWall(mc)) {
                    if (wait > 400) {
                        check(false, "client loaded wall and supply chest");
                        finish(mc);
                    }
                    return;
                }
                stage = 0;
                wait = 0;
                state = State.CONFIGURE;
            }
            case CONFIGURE -> configureBaseline(mc, level, player);
            case CASE1_DAMAGE -> case1Damage(mc, level, player);
            case CASE1_WAIT -> case1Wait(mc, level, player);
            case CASE3_SETUP -> case3Setup(mc, level);
            case CASE3_VERIFY -> case3Verify(mc, level);
            case CASE3_CLEANUP -> case3Cleanup(mc, level);
            case CASE2_SETUP -> case2Setup(mc, level);
            case CASE2_VERIFY -> case2Verify(mc, level);
            case CASE2_CLEANUP -> case2Cleanup(mc, level);
            case CASE4_SETUP -> case4Setup(mc, level, player);
            case CASE4_WAIT -> case4Wait(mc, level, player);
            case STOP_CHECK -> stopCheck(mc);
            default -> {
            }
        }
    }

    private void title(Minecraft mc) {
        if (mc.player != null && mc.level != null && mc.getSingleplayerServer() != null) {
            state = State.WAIT_WORLD;
            ticks = 0;
            return;
        }
        if (mc.gui.screen() != null && mc.gui.screen().getClass().getSimpleName().contains("Onboarding")) {
            mc.options.onboardAccessibility = false;
            mc.options.save();
            mc.gui.setScreen(new TitleScreen());
            return;
        }
        if (!(mc.gui.screen() instanceof TitleScreen) || opening) {
            return;
        }
        opening = true;
        mc.options.pauseOnLostFocus = false;
        Path save = mc.gameDirectory.toPath().resolve("saves").resolve(world);
        if (Files.exists(save)) {
            check(false, "world " + world + " already exists; pick a fresh -Dostinato.upkeeptest.world");
            finish(mc);
            return;
        }
        log("creating fresh flat survival world " + world);
        LevelSettings settings = new LevelSettings(world, GameType.SURVIVAL,
                LevelSettings.DifficultySettings.DEFAULT, false, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(90264L, false, false),
                registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                mc.gui.screen());
    }

    private void buildFixture(Minecraft mc, ServerLevel level, ServerPlayer player) {
        baseY = level.getHeight(Heightmap.Types.WORLD_SURFACE, WALL_X0, WALL_Z);
        mc.getSingleplayerServer().submit(() -> {
            player.setGameMode(GameType.SURVIVAL);
            // Clear working area
            for (int x = WALL_X0 - 3; x <= WALL_X1 + 3; x++) {
                for (int dy = 0; dy < WALL_H + 4; dy++) {
                    for (int z = SUPPLY_Z - 2; z <= WALL_Z + 3; z++) {
                        level.setBlock(new BlockPos(x, baseY + dy, z), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
            // Build 10x4 stone-brick wall
            for (int x = WALL_X0; x <= WALL_X1; x++) {
                for (int dy = 0; dy < WALL_H; dy++) {
                    level.setBlock(wall(x, dy), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                }
            }
            // Embedded wall chest (must never be overwritten or emptied)
            level.setBlock(wall(CHEST_X, 0), Blocks.CHEST.defaultBlockState(), 3);
            if (level.getBlockEntity(wall(CHEST_X, 0)) instanceof Container c) {
                c.setItem(0, new ItemStack(Items.DIAMOND, 5));
                c.setItem(4, new ItemStack(Items.GOLD_INGOT, 7));
                c.setItem(13, new ItemStack(Items.NAME_TAG, 1));
                c.setChanged();
            }
            // Designated supply chest stocked with 64 stone bricks
            level.setBlock(supplyPos(), Blocks.CHEST.defaultBlockState(), 3);
            if (level.getBlockEntity(supplyPos()) instanceof Container sc) {
                sc.setItem(0, new ItemStack(Items.STONE_BRICKS, 64));
                sc.setChanged();
            }
            // Empty bot inventory!
            player.getInventory().clearContent();
            player.teleportTo(8.5, baseY, 2.5);
        }).join();
        wallChestBefore = containerItems(mc, level, wall(CHEST_X, 0));
        log("fixture built: wall " + wallBox() + ", wallChest=" + wall(CHEST_X, 0).toShortString()
                + ", supplyChest=" + supplyPos().toShortString() + " (64 stone_bricks), empty bot inventory");
    }

    private void configureBaseline(Minecraft mc, ServerLevel level, ServerPlayer player) {
        if (stage == 0) {
            cmd("baseline save outer_wall " + wallBox());
            // Player adds doorway at DOOR_X (dy=0..1)
            setServer(mc, level, wall(DOOR_X, 0), Blocks.AIR.defaultBlockState());
            setServer(mc, level, wall(DOOR_X, 1), Blocks.AIR.defaultBlockState());
            wait = 0;
            stage = 1;
            return;
        }
        if (stage == 1) {
            if (++wait < 20) return;
            cmd("baseline accept outer_wall cells=" + cell(DOOR_X, 0) + ";" + cell(DOOR_X, 1));
            cmd("baseline policy outer_wall restore-missing-masonry cap=16 supply="
                    + SUPPLY_X + "," + baseY + "," + SUPPLY_Z + " interval=2s");
            RegionBaseline b = new RegionUpkeep(baritone).load("outer_wall");
            check(b.policyMode() == RegionBaseline.PolicyMode.RESTORE_MISSING_MASONRY,
                    "policy persisted as restore-missing-masonry");
            check(b.maxBlocksPerCycle() == 16, "policy cap persisted as 16");
            check(b.hasSupplyChest() && b.autoUpkeep(), "supply chest and auto-upkeep persisted");
            state = State.CASE1_DAMAGE;
            wait = 0;
        }
    }

    // ---- Pass Case 1: 6 missing masonry blocks, empty inventory -> auto withdraw exact 6 + repair + verify -------

    private void case1Damage(Minecraft mc, ServerLevel level, ServerPlayer player) {
        mc.getSingleplayerServer().submit(() -> {
            player.getInventory().clearContent();
            for (int x = 11; x <= 13; x++) {
                for (int dy = 1; dy <= 2; dy++) {
                    level.setBlock(wall(x, dy), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }).join();
        serverBefore = snapshotArea(level);
        log("Pass Case 1: knocked out 6 masonry blocks (x=11..13, dy=1..2) with empty bot inventory; waiting for automatic standing-policy upkeep");
        ticks = 0;
        state = State.CASE1_WAIT;
    }

    private void case1Wait(Minecraft mc, ServerLevel level, ServerPlayer player) {
        ticks++;
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        boolean allRestoredOnServer = true;
        for (int x = 11; x <= 13; x++) {
            for (int dy = 1; dy <= 2; dy++) {
                if (!level.getBlockState(wall(x, dy)).is(Blocks.STONE_BRICKS)) {
                    allRestoredOnServer = false;
                }
            }
        }
        boolean busy = beh.isBusy() || (s != null && s.isActive()) || baritone.getBlueprintBehavior().cleaningUp();
        if (allRestoredOnServer && !busy && ticks > 40) {
            log("Pass Case 1 completed after " + ticks + " ticks; status=" + beh.lastStatus("outer_wall"));
            check(s != null && s.state() == BlueprintRepairSession.SessionState.SUCCEEDED,
                    "Pass Case 1: repair session SUCCEEDED (" + (s == null ? "null" : s.state()) + ")");
            for (int x = 11; x <= 13; x++) {
                for (int dy = 1; dy <= 2; dy++) {
                    check(level.getBlockState(wall(x, dy)).is(Blocks.STONE_BRICKS),
                            "Pass Case 1 server: restored stone_bricks at " + wall(x, dy).toShortString());
                }
            }
            check(level.getBlockState(wall(DOOR_X, 0)).isAir() && level.getBlockState(wall(DOOR_X, 1)).isAir(),
                    "Pass Case 1 server: registered doorway remained open");
            checkWallChest(mc, level, "Pass Case 1");
            int supplyLeft = countItemInContainer(mc, level, supplyPos(), Items.STONE_BRICKS);
            check(supplyLeft == 58, "Pass Case 1 server: supply chest withdrawn exact 6 (64 -> " + supplyLeft + ")");
            int botLeft = countItemInPlayer(mc, player, Items.STONE_BRICKS);
            check(botLeft == 0, "Pass Case 1 server: bot inventory used exact 6 bricks (" + botLeft + " leftover)");
            int outside = countOutsideChanges(level, serverBefore);
            check(outside == 0, "Pass Case 1 server: no scaffolding left behind (" + outside + " blocks)");
            state = State.CASE3_SETUP;
            wait = 0;
            return;
        }
        if (ticks % 200 == 0) {
            log("Pass Case 1 waiting (" + ticks + "t): phase=" + beh.phase()
                    + " status=" + beh.lastStatus("outer_wall")
                    + " repair=" + (s == null ? "none" : s.statusNote()));
        }
        if (ticks >= CASE1_TIMEOUT_TICKS) {
            check(false, "Pass Case 1 finished within " + CASE1_TIMEOUT_TICKS + " ticks (phase=" + beh.phase()
                    + ", status=" + beh.lastStatus("outer_wall") + ")");
            cmd("baseline stop");
            finish(mc);
        }
    }

    // ---- Pass Case 3: container + out-of-policy non-masonry edits -> untouched & reported for review -------------

    private void case3Setup(Minecraft mc, ServerLevel level) {
        mc.getSingleplayerServer().submit(() -> {
            level.setBlock(wall(5, 0), Blocks.BARREL.defaultBlockState(), 3);
            if (level.getBlockEntity(wall(5, 0)) instanceof Container c) {
                c.setItem(0, new ItemStack(Items.EMERALD, 3));
                c.setChanged();
            }
            level.setBlock(wall(5, 1), Blocks.OAK_PLANKS.defaultBlockState(), 3);
            level.setBlock(wall(6, 1), Blocks.OAK_PLANKS.defaultBlockState(), 3);
        }).join();
        log("Pass Case 3: placed barrel (3 emeralds) at x=5,dy=0 and oak_planks at x=5..6,dy=1");
        wait = 0;
        state = State.CASE3_VERIFY;
    }

    private void case3Verify(Minecraft mc, ServerLevel level) {
        if (++wait < 80) {
            return; // allow scheduled 2s check to run
        }
        cmd("baseline check outer_wall");
        RegionBaseline.Report r = new RegionUpkeep(baritone).check("outer_wall");
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        check(!beh.isBusy(), "Pass Case 3: upkeep did not start repair for out-of-policy/container edits");
        check(r.restore() == 0 && r.review() == 3,
                "Pass Case 3: barrel + 2 oak_planks surfaced for review, 0 restore (" + r.summary() + ")");
        check(level.getBlockState(wall(5, 0)).is(Blocks.BARREL)
                        && countItemInContainer(mc, level, wall(5, 0), Items.EMERALD) == 3,
                "Pass Case 3 server: newly placed barrel and its 3 emeralds are untouched");
        check(level.getBlockState(wall(5, 1)).is(Blocks.OAK_PLANKS)
                        && level.getBlockState(wall(6, 1)).is(Blocks.OAK_PLANKS),
                "Pass Case 3 server: oak_planks edits are untouched");
        check(countItemInContainer(mc, level, supplyPos(), Items.STONE_BRICKS) == 58,
                "Pass Case 3 server: supply chest still untouched at 58 stone_bricks");
        checkWallChest(mc, level, "Pass Case 3");
        state = State.CASE3_CLEANUP;
        wait = 0;
    }

    private void case3Cleanup(Minecraft mc, ServerLevel level) {
        if (wait == 0) {
            mc.getSingleplayerServer().submit(() -> {
                level.setBlock(wall(5, 0), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                level.setBlock(wall(5, 1), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                level.setBlock(wall(6, 1), Blocks.STONE_BRICKS.defaultBlockState(), 3);
            }).join();
        }
        if (++wait >= 20) {
            state = State.CASE2_SETUP;
            wait = 0;
        }
    }

    // ---- Pass Case 2: 24 missing blocks (> cap 16) -> pauses & flags for player review ---------------------------

    private void case2Setup(Minecraft mc, ServerLevel level) {
        mc.getSingleplayerServer().submit(() -> {
            for (int x = 4; x <= 6; x++) {
                for (int dy = 0; dy < WALL_H; dy++) {
                    level.setBlock(wall(x, dy), Blocks.AIR.defaultBlockState(), 3);
                }
            }
            for (int x = 11; x <= 13; x++) {
                for (int dy = 0; dy < WALL_H; dy++) {
                    level.setBlock(wall(x, dy), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }).join();
        log("Pass Case 2: removed 24 masonry blocks (> cap 16); verifying pause & review flag");
        wait = 0;
        state = State.CASE2_VERIFY;
    }

    private void case2Verify(Minecraft mc, ServerLevel level) {
        if (++wait < 80) {
            return; // allow scheduled 2s check to detect cap overflow
        }
        cmd("baseline check outer_wall");
        cmd("baseline repair outer_wall");
        RegionBaseline.Report r = new RegionUpkeep(baritone).check("outer_wall");
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        check(r.capExceeded() && r.capCandidateCount() == 24 && r.capLimit() == 16 && r.restore() == 0,
                "Pass Case 2: cap exceeded flagged (24 > 16) and 0 cells auto-authorized (" + r.summary() + ")");
        check(beh.isPausedForReview("outer_wall") && !beh.isBusy(),
                "Pass Case 2: scheduled upkeep paused for review (" + beh.lastStatus("outer_wall") + ")");
        int stillMissing = 0;
        for (int x = 4; x <= 6; x++) {
            for (int dy = 0; dy < WALL_H; dy++) {
                if (level.getBlockState(wall(x, dy)).isAir()) stillMissing++;
            }
        }
        for (int x = 11; x <= 13; x++) {
            for (int dy = 0; dy < WALL_H; dy++) {
                if (level.getBlockState(wall(x, dy)).isAir()) stillMissing++;
            }
        }
        check(stillMissing == 24, "Pass Case 2 server: all 24 blocks remain open (bot did not fight player)");
        check(countItemInContainer(mc, level, supplyPos(), Items.STONE_BRICKS) == 58,
                "Pass Case 2 server: supply chest untouched at 58 stone_bricks");
        state = State.CASE2_CLEANUP;
        wait = 0;
    }

    private void case2Cleanup(Minecraft mc, ServerLevel level) {
        if (wait == 0) {
            mc.getSingleplayerServer().submit(() -> {
                for (int x = 4; x <= 6; x++) {
                    for (int dy = 0; dy < WALL_H; dy++) {
                        level.setBlock(wall(x, dy), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                    }
                }
                for (int x = 11; x <= 13; x++) {
                    for (int dy = 0; dy < WALL_H; dy++) {
                        level.setBlock(wall(x, dy), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                    }
                }
            }).join();
        }
        if (++wait >= 20) {
            cmd("baseline resume outer_wall");
            state = State.CASE4_SETUP;
            wait = 0;
        }
    }

    // ---- Pass Case 4: Supply chest short (2 bricks for 6 missing) -> exact deficit, zero partial claims ----------

    private void case4Setup(Minecraft mc, ServerLevel level, ServerPlayer player) {
        mc.getSingleplayerServer().submit(() -> {
            player.getInventory().clearContent();
            if (level.getBlockEntity(supplyPos()) instanceof Container sc) {
                sc.clearContent();
                sc.setItem(0, new ItemStack(Items.STONE_BRICKS, 2));
                sc.setChanged();
            }
            for (int x = 11; x <= 13; x++) {
                for (int dy = 1; dy <= 2; dy++) {
                    level.setBlock(wall(x, dy), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }).join();
        log("Pass Case 4: supply chest set to 2 stone_bricks, empty inventory, 6 wall blocks removed");
        ticks = 0;
        state = State.CASE4_WAIT;
    }

    private void case4Wait(Minecraft mc, ServerLevel level, ServerPlayer player) {
        ticks++;
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        String sf = beh.lastShortfall("outer_wall");
        if (sf != null && !beh.isBusy()) {
            log("Pass Case 4 shortfall detected after " + ticks + " ticks: " + sf);
            check(sf.contains("stone_bricks 4 short (has 0, chest 2, needs 6)"),
                    "Pass Case 4: exact deficit reported (" + sf + ")");
            int chestLeft = countItemInContainer(mc, level, supplyPos(), Items.STONE_BRICKS);
            check(chestLeft == 2, "Pass Case 4 server: supply chest still holds 2 bricks (zero partial broken claims, saw " + chestLeft + ")");
            int botLeft = countItemInPlayer(mc, player, Items.STONE_BRICKS);
            check(botLeft == 0, "Pass Case 4 server: bot inventory still holds 0 bricks (saw " + botLeft + ")");
            int missingNow = 0;
            for (int x = 11; x <= 13; x++) {
                for (int dy = 1; dy <= 2; dy++) {
                    if (level.getBlockState(wall(x, dy)).isAir()) missingNow++;
                }
            }
            check(missingNow == 6, "Pass Case 4 server: all 6 wall cells still open (no partial repair, saw " + missingNow + ")");
            checkWallChest(mc, level, "Pass Case 4");
            check(level.getBlockState(wall(DOOR_X, 0)).isAir() && level.getBlockState(wall(DOOR_X, 1)).isAir(),
                    "Pass Case 4 server: doorway still open");
            state = State.STOP_CHECK;
            return;
        }
        if (ticks >= CASE4_TIMEOUT_TICKS) {
            check(false, "Pass Case 4 detected shortfall within " + CASE4_TIMEOUT_TICKS + " ticks (phase=" + beh.phase()
                    + ", status=" + beh.lastStatus("outer_wall") + ")");
            state = State.STOP_CHECK;
        }
    }

    private void stopCheck(Minecraft mc) {
        cmd("baseline stop");
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        check(beh.isGloballyPaused() && !beh.isBusy(), "baseline stop cancelled and paused upkeep cleanly");
        finish(mc);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private void setServer(Minecraft mc, ServerLevel level, BlockPos pos, BlockState state) {
        mc.getSingleplayerServer().submit(() -> level.setBlock(pos, state, 3)).join();
    }

    private boolean clientSeesWall(Minecraft mc) {
        return mc.level.getChunkSource().hasChunk(WALL_X0 >> 4, WALL_Z >> 4)
                && mc.level.getChunkSource().hasChunk(WALL_X1 >> 4, WALL_Z >> 4)
                && mc.level.getChunkSource().hasChunk(SUPPLY_X >> 4, SUPPLY_Z >> 4)
                && !mc.level.getBlockState(wall(WALL_X0, 0)).isAir()
                && mc.level.getBlockState(supplyPos()).is(Blocks.CHEST);
    }

    private List<ItemStack> containerItems(Minecraft mc, ServerLevel level, BlockPos pos) {
        return mc.getSingleplayerServer().submit(() -> {
            List<ItemStack> out = new ArrayList<>();
            if (level.getBlockEntity(pos) instanceof Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    if (!c.getItem(i).isEmpty()) {
                        out.add(c.getItem(i).copy());
                    }
                }
            }
            return out;
        }).join();
    }

    private int countItemInContainer(Minecraft mc, ServerLevel level, BlockPos pos, net.minecraft.world.item.Item item) {
        return mc.getSingleplayerServer().submit(() -> {
            int sum = 0;
            if (level.getBlockEntity(pos) instanceof Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    if (c.getItem(i).is(item)) {
                        sum += c.getItem(i).getCount();
                    }
                }
            }
            return sum;
        }).join();
    }

    private int countItemInPlayer(Minecraft mc, ServerPlayer player, net.minecraft.world.item.Item item) {
        return mc.getSingleplayerServer().submit(() -> {
            int sum = 0;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                if (player.getInventory().getItem(i).is(item)) {
                    sum += player.getInventory().getItem(i).getCount();
                }
            }
            return sum;
        }).join();
    }

    private void checkWallChest(Minecraft mc, ServerLevel level, String label) {
        List<ItemStack> now = containerItems(mc, level, wall(CHEST_X, 0));
        boolean same = level.getBlockState(wall(CHEST_X, 0)).is(Blocks.CHEST) && now.size() == wallChestBefore.size();
        for (int i = 0; same && i < now.size(); i++) {
            same = ItemStack.matches(now.get(i), wallChestBefore.get(i));
        }
        check(same, label + " server: embedded wall chest and contents untouched (" + now.size() + " stacks)");
    }

    private Map<Long, BlockState> snapshotArea(ServerLevel level) {
        Map<Long, BlockState> out = new HashMap<>();
        for (int x = WALL_X0 - 3; x <= WALL_X1 + 3; x++) {
            for (int dy = 0; dy < WALL_H + 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos p = new BlockPos(x, baseY + dy, WALL_Z + dz);
                    out.put(p.asLong(), level.getBlockState(p));
                }
            }
        }
        return out;
    }

    private int countOutsideChanges(ServerLevel level, Map<Long, BlockState> before) {
        int outside = 0;
        for (Map.Entry<Long, BlockState> e : before.entrySet()) {
            BlockPos p = BlockPos.of(e.getKey());
            boolean inWall = p.getZ() == WALL_Z && p.getX() >= WALL_X0 && p.getX() <= WALL_X1
                    && p.getY() >= baseY && p.getY() < baseY + WALL_H;
            if (!inWall && level.getBlockState(p) != e.getValue()) {
                outside++;
            }
        }
        return outside;
    }

    private void finish(Minecraft mc) {
        state = State.DONE;
        log(String.format(Locale.ROOT, "SUMMARY %s failures=%d%s",
                failures.isEmpty() ? "PASS" : "FAIL", failures.size(),
                failures.isEmpty() ? "" : " " + failures));
        if (Boolean.getBoolean("ostinato.upkeeptest.exit")) {
            mc.execute(mc::stop);
        }
    }
}
