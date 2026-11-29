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
import baritone.behavior.BlueprintBehavior;
import baritone.behavior.BlueprintStateHelper;
import baritone.process.BuilderProcess;
import baritone.swarm.center.feed.CenterFeed;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for Wave 2 live blueprints.
 * <pre>
 *   -Dostinato.testHarness=true -Dostinato.blueprinttest=run [-Dostinato.blueprinttest.world=NAME]
 *       [-Dostinato.blueprinttest.only=main,legacy,odd] [-Dostinato.blueprinttest.exit=true]
 * </pre>
 * Creates a fresh Peaceful flat survival world and builds a contraption room on the integrated server: doors, a
 * trapdoor, a double chest, corner stairs, pistons, observers, repeaters with delays, a comparator, a lever, a
 * button, a furnace, a hopper, a fence and a pane, with thirteen cells deliberately wrong (facing, hinge, half,
 * delay, mode, open), and an observer clock that keeps toggling {@code powered} for the whole run. Every player
 * action goes through {@code #blueprint} commands; every pass/fail judgement is read independently from the
 * integrated server's world, never from the bot's own report.
 * <ol>
 *   <li>{@code main}: verify (status file must highlight the wrong cells), repair with a live edit in the middle,
 *       independent server check of every static property, then a soak that proves nothing restarts while the
 *       circuit keeps toggling.</li>
 *   <li>{@code legacy}: legacy name-only and Phase 2.1 files still verify cleanly.</li>
 *   <li>{@code odd}: truly unsupported explicit state stays unresolved and is never built.</li>
 * </ol>
 */
public final class BlueprintStateLiveTest implements AbstractGameEventListener {

    private static final int X0 = 4;
    private static final int Z0 = 4;
    private static final int REPAIR_TIMEOUT_TICKS = 9000;
    private static final int SOAK_TICKS = 400;

    private enum State {
        TITLE, WAIT_WORLD, BUILD, WAIT_SYNC, MAIN_VERIFY, MAIN_REPAIR, MAIN_WAIT, MAIN_CHECK, SOAK,
        EDGE_LEGACY, EDGE_ODD, ODD_WAIT, LIVE_ADJ, DONE
    }

    private record Spec(int dx, int dy, int dz, String spec) {}

    private final Baritone baritone;
    private final String world;
    private final String only;
    private State state = State.TITLE;
    private int ticks;
    private int wait;
    private int stage;
    private boolean opening;
    private BufferedWriter logOut;
    private final List<String> failures = new ArrayList<>();

    private int floorY; // world y of the room floor (the surface block that was replaced)
    private Blueprint mainBp;
    private Blueprint editedBp;
    private boolean liveEditDone;
    private int clockFlips;
    private String lastClock = "";
    private int adjustTicks;
    private int builderTicks;
    private long repairStartMs;

    private BlueprintStateLiveTest(Baritone baritone) {
        this.baritone = baritone;
        this.world = System.getProperty("ostinato.blueprinttest.world", "bpstate_fixture");
        this.only = System.getProperty("ostinato.blueprinttest.only", "main,legacy,odd,live");
    }

    public static void install(Baritone b) {
        String mode = System.getProperty("ostinato.blueprinttest");
        if (mode == null || mode.isEmpty()) {
            return;
        }
        System.out.println("[bpstate] installed mode=" + mode);
        b.getGameEventHandler().registerEventListener(new BlueprintStateLiveTest(b));
    }

    // ---- logging / assertions ------------------------------------------------------------------------------------

    private void log(String line) {
        String tag = "[bpstate] ";
        System.out.println(tag + line);
        try {
            if (logOut == null && Minecraft.getInstance() != null) {
                logOut = Files.newBufferedWriter(Minecraft.getInstance().gameDirectory.toPath().resolve("bpstate-result.txt"),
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

    private boolean waited(int n) {
        return ++wait >= n;
    }

    private void restartWait() {
        wait = 0;
    }

    // ---- the fixture ---------------------------------------------------------------------------------------------

    /** Contraption room: blueprint cells relative to (X0, floor, Z0). Values follow vanilla's own state rules. */
    private static List<Spec> room() {
        List<Spec> c = new ArrayList<>();
        for (int x = 0; x < 12; x++) {
            for (int z = 0; z < 7; z++) {
                c.add(new Spec(x, 0, z, "stone_bricks")); // legacy name-only floor
            }
        }
        c.add(new Spec(5, 1, 0, "stone_bricks"));
        c.add(new Spec(7, 1, 2, "stone_bricks"));
        c.add(new Spec(1, 1, 0, "oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]"));
        c.add(new Spec(1, 2, 0, "oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]"));
        c.add(new Spec(3, 1, 0, "spruce_door[facing=south,half=lower,hinge=right,open=true,powered=false]"));
        c.add(new Spec(3, 2, 0, "spruce_door[facing=south,half=upper,hinge=right,open=true,powered=false]"));
        c.add(new Spec(5, 2, 0, "oak_trapdoor[facing=north,half=top,open=true,powered=false,waterlogged=false]"));
        c.add(new Spec(1, 1, 3, "chest[facing=north,type=left,waterlogged=false]"));
        c.add(new Spec(2, 1, 3, "chest[facing=north,type=right,waterlogged=false]"));
        c.add(new Spec(4, 1, 3, "oak_stairs[facing=north,half=bottom,shape=inner_right,waterlogged=false]"));
        c.add(new Spec(4, 1, 4, "oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"));
        c.add(new Spec(1, 1, 5, "piston[extended=false,facing=up]"));
        c.add(new Spec(2, 1, 5, "sticky_piston[extended=false,facing=east]"));
        c.add(new Spec(3, 1, 5, "observer[facing=north,powered=false]"));
        c.add(new Spec(5, 1, 3, "repeater[delay=3,facing=east,locked=false,powered=false]"));
        c.add(new Spec(5, 1, 5, "repeater[delay=2,facing=west,locked=false,powered=false]"));
        c.add(new Spec(6, 1, 4, "comparator[facing=north,mode=subtract,powered=false]"));
        c.add(new Spec(6, 1, 2, "lever[face=wall,facing=west,powered=false]"));
        c.add(new Spec(7, 1, 5, "stone_button[face=floor,facing=north,powered=false]"));
        c.add(new Spec(6, 1, 6, "furnace[facing=south,lit=true]"));
        c.add(new Spec(5, 1, 6, "hopper[enabled=true,facing=down]"));
        c.add(new Spec(0, 1, 2, "oak_fence[east=false,north=false,south=true,waterlogged=false,west=false]"));
        c.add(new Spec(0, 1, 3, "oak_fence[east=false,north=true,south=true,waterlogged=false,west=false]"));
        c.add(new Spec(0, 1, 4, "oak_fence[east=false,north=true,south=false,waterlogged=false,west=false]"));
        c.add(new Spec(0, 1, 6, "glass_pane[east=false,north=false,south=false,waterlogged=false,west=false]"));
        // the clock: two observers watching each other, isolated from everything else
        c.add(new Spec(10, 1, 0, "observer[facing=east,powered=false]"));
        c.add(new Spec(11, 1, 0, "observer[facing=west,powered=false]"));
        return c;
    }

    /** The cells the fixture places wrong, as the world will hold them. */
    private static List<Spec> wrong() {
        List<Spec> w = new ArrayList<>();
        w.add(new Spec(1, 1, 0, "oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]"));
        w.add(new Spec(1, 2, 0, "oak_door[facing=north,half=upper,hinge=left,open=false,powered=false]"));
        w.add(new Spec(3, 1, 0, "spruce_door[facing=south,half=lower,hinge=left,open=true,powered=false]"));
        w.add(new Spec(3, 2, 0, "spruce_door[facing=south,half=upper,hinge=left,open=true,powered=false]"));
        w.add(new Spec(5, 2, 0, "oak_trapdoor[facing=north,half=top,open=false,powered=false,waterlogged=false]"));
        w.add(new Spec(1, 1, 3, "chest[facing=south,type=right,waterlogged=false]"));
        w.add(new Spec(2, 1, 3, "chest[facing=south,type=left,waterlogged=false]"));
        w.add(new Spec(4, 1, 3, "oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]"));
        w.add(new Spec(1, 1, 5, "piston[extended=false,facing=down]"));
        w.add(new Spec(3, 1, 5, "observer[facing=south,powered=false]"));
        w.add(new Spec(5, 1, 3, "repeater[delay=1,facing=east,locked=false,powered=false]"));
        w.add(new Spec(5, 1, 5, "repeater[delay=2,facing=east,locked=false,powered=false]"));
        w.add(new Spec(6, 1, 4, "comparator[facing=north,mode=compare,powered=false]"));
        // nine kinds that must be placed again plus two tools: more than the hotbar holds, so the repair has to batch
        w.add(new Spec(6, 1, 2, "lever[face=floor,facing=west,powered=false]"));
        w.add(new Spec(6, 1, 6, "furnace[facing=north,lit=false]"));
        w.add(new Spec(2, 1, 5, "sticky_piston[extended=false,facing=west]"));
        return w;
    }

    private BlockPos at(Spec s) {
        return new BlockPos(X0 + s.dx(), floorY + s.dy(), Z0 + s.dz());
    }

    private Blueprint blueprintOf(String name, List<Spec> cells, int ox, int oy, int oz) {
        Blueprint bp = new Blueprint(name);
        for (Spec s : cells) {
            bp.paint(ox + s.dx(), oy + s.dy(), oz + s.dz(), s.spec());
        }
        return bp;
    }

    private BlockState stateOf(String spec) {
        BlockStateSpec.Parsed p = BlockStateSpec.parse(spec);
        Block block = BlueprintStateHelper.lookupBlock(p.block());
        return BlueprintStateHelper.applyProperties(block.defaultBlockState(), p.properties());
    }

    /** Server write without neighbour shape updates, so the exact states set here are what the world holds. */
    private void put(ServerLevel level, BlockPos pos, BlockState s) {
        level.setBlock(pos, s, 2 | 16);
    }

    private void writeBlueprint(Blueprint bp) {
        try {
            Path dir = BlueprintBehavior.dir();
            Files.createDirectories(dir);
            CenterFeed.writeAtomic(dir.resolve(Blueprint.fileName(bp.name())), bp.write());
        } catch (IOException e) {
            throw new IllegalStateException("cannot write blueprint " + bp.name() + ": " + e.getMessage());
        }
    }

    private Blueprint.Status readStatus(String name) {
        try {
            Path f = BlueprintBehavior.dir().resolve(Blueprint.statusName(name));
            return Files.isRegularFile(f) ? Blueprint.readStatus(Files.readString(f)) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** What the integrated server holds at {@code pos}, as the comparison sees a block. */
    private BlueprintRepairSession.CellObservation serverCell(ServerLevel level, int x, int y, int z) {
        return BlueprintStateHelper.observeState(level.getBlockState(new BlockPos(x, y, z)));
    }

    /** Independent oracle: every cell of {@code bp} against the server's own block states. Returns the mismatches. */
    private List<String> serverMismatches(ServerLevel level, Blueprint bp) {
        List<String> out = new ArrayList<>();
        for (Blueprint.Cell c : bp.cells()) {
            BlueprintRepairSession.CellObservation o = serverCell(level, c.x(), c.y(), c.z());
            if (!BlockStateSpec.matches(c.block(), c.properties(), o.block(), o.properties())) {
                out.add(c.x() + "," + c.y() + "," + c.z() + " want " + c.spec() + " has "
                        + BlockStateSpec.format(o.isAir() ? "air_" : o.block(), o.properties()));
            }
        }
        return out;
    }

    // ---- tick ----------------------------------------------------------------------------------------------------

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
        trackClock(level);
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
                if (++wait < 40 || !clientSeesRoom(mc)) {
                    if (wait > 400) {
                        check(false, "client never loaded the room");
                        finish(mc);
                    }
                    return;
                }
                state = only.contains("main") ? State.MAIN_VERIFY : nextAfterMain();
                stage = 0;
            }
            case MAIN_VERIFY -> mainVerify(mc, level);
            case MAIN_REPAIR -> mainRepair(mc, level);
            case MAIN_WAIT -> mainWait(mc, level);
            case MAIN_CHECK -> mainCheck(mc, level);
            case SOAK -> soak(mc, level);
            case EDGE_LEGACY -> edgeLegacy(mc, level);
            case EDGE_ODD -> edgeOdd(mc, level);
            case ODD_WAIT -> oddWait(mc, level);
            case LIVE_ADJ -> liveAdjust(mc, level);
            default -> {
            }
        }
    }

    private State nextAfterMain() {
        return only.contains("legacy") ? State.EDGE_LEGACY : nextAfterLegacy();
    }

    private State nextAfterLegacy() {
        return only.contains("odd") ? State.EDGE_ODD : nextAfterOdd();
    }

    private State nextAfterOdd() {
        return only.contains("live") ? State.LIVE_ADJ : State.DONE;
    }

    // ---- title / world -------------------------------------------------------------------------------------------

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
            if (opening && ++wait % 40 == 0 && mc.gui.screen() != null) {
                log("waiting for world; screen=" + mc.gui.screen().getClass().getSimpleName());
            }
            return;
        }
        opening = true;
        mc.options.pauseOnLostFocus = false;
        Path save = mc.gameDirectory.toPath().resolve("saves").resolve(world);
        if (Files.exists(save)) {
            failures.add("world " + world + " already exists; pick a new -Dostinato.blueprinttest.world");
            log("FAIL world " + world + " already exists; pick a new -Dostinato.blueprinttest.world");
            finish(mc);
            return;
        }
        log("creating fresh flat survival world " + world);
        LevelSettings settings = new LevelSettings(world, GameType.SURVIVAL,
                LevelSettings.DifficultySettings.DEFAULT, false, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(90263L, false, false),
                registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                mc.gui.screen());
    }

    // ---- fixture build ---------------------------------------------------------------------------------------------

    private void buildFixture(Minecraft mc, ServerLevel level, ServerPlayer player) {
        floorY = level.getHeight(Heightmap.Types.WORLD_SURFACE, X0, Z0) - 1;
        mainBp = blueprintOf("room", room(), X0, floorY, Z0);
        mc.getSingleplayerServer().submit(() -> {
            player.setGameMode(GameType.SURVIVAL);
            // clear a generous box above the floor, then lay the room exactly as the blueprint says
            for (int x = X0 - 6; x <= X0 + 24; x++) {
                for (int z = Z0 - 8; z <= Z0 + 22; z++) {
                    for (int dy = 1; dy <= 5; dy++) {
                        level.setBlock(new BlockPos(x, floorY + dy, z), Blocks.AIR.defaultBlockState(), 2 | 16);
                    }
                    level.setBlock(new BlockPos(x, floorY, z), Blocks.GRASS_BLOCK.defaultBlockState(), 2 | 16);
                }
            }
            for (Blueprint.Cell c : mainBp.cells()) {
                put(level, new BlockPos(c.x(), c.y(), c.z()), stateOf(c.spec()));
            }
            for (Spec w : wrong()) {
                put(level, at(w), stateOf(w.spec()));
            }
            player.getInventory().clearContent();
            // what a player carries: two of everything the repair may need, plus scaffolding
            ItemStack[] kit = {
                    new ItemStack(Items.DIAMOND_AXE), new ItemStack(Items.DIAMOND_PICKAXE),
                    new ItemStack(Items.OAK_DOOR, 2), new ItemStack(Items.SPRUCE_DOOR, 2), new ItemStack(Items.CHEST, 3),
                    new ItemStack(Items.OAK_STAIRS, 2), new ItemStack(Items.PISTON, 2), new ItemStack(Items.OBSERVER, 2),
                    new ItemStack(Items.STONE_BRICKS, 32), new ItemStack(Items.OAK_TRAPDOOR, 2), // no sticky piston: the bot must pick up the one it breaks
                    new ItemStack(Items.REPEATER, 3), new ItemStack(Items.COMPARATOR, 2), new ItemStack(Items.LEVER, 2),
                    new ItemStack(Items.STONE_BUTTON, 2), new ItemStack(Items.FURNACE, 2), new ItemStack(Items.HOPPER, 2),
                    new ItemStack(Items.OAK_FENCE, 3), new ItemStack(Items.GLASS_PANE, 2), new ItemStack(Items.COBBLESTONE, 32),
                    new ItemStack(Items.DIRT, 32)};
            for (ItemStack s : kit) {
                player.getInventory().add(s);
            }
            player.teleportTo(X0 + 4.5, floorY + 1.0, Z0 - 4.5);
        }).join();
        log("fixture: room x" + X0 + ".." + (X0 + 11) + " z" + Z0 + ".." + (Z0 + 6) + " floor y" + floorY + ", "
                + mainBp.size() + " blueprint cells, " + wrong().size() + " placed wrong");
    }

    private boolean clientSeesRoom(Minecraft mc) {
        BlockPos p = new BlockPos(X0 + 7, floorY + 1, Z0 + 2);
        return mc.level.getChunkSource().hasChunk(p.getX() >> 4, p.getZ() >> 4) && !mc.level.getBlockState(p).isAir()
                && !mc.level.getBlockState(new BlockPos(X0 + 11, floorY + 1, Z0)).isAir();
    }

    private void trackClock(ServerLevel level) {
        if (mainBp == null) {
            return;
        }
        BlockState a = level.getBlockState(new BlockPos(X0 + 10, floorY + 1, Z0));
        BlockState b = level.getBlockState(new BlockPos(X0 + 11, floorY + 1, Z0));
        String now = BlueprintStateHelper.valueOf(a, "powered") + BlueprintStateHelper.valueOf(b, "powered");
        if (!now.equals(lastClock)) {
            if (!lastClock.isEmpty()) {
                clockFlips++;
            }
            lastClock = now;
        }
        if (baritone.getBuilderProcess().isActive()) {
            builderTicks++;
        }
        if (baritone.getBlueprintAdjustProcess().isActive()) {
            adjustTicks++;
        }
    }

    // ---- main: verify -> repair (live edit) -> independent check -> soak -----------------------------------------------

    private void mainVerify(Minecraft mc, ServerLevel level) {
        if (stage == 0) {
            writeBlueprint(mainBp);
            List<String> bad = serverMismatches(level, mainBp);
            log("server oracle before: " + bad.size() + " mismatching cells");
            check(bad.size() >= 8, "fixture placed at least 8 wrong-state cells (server sees " + bad.size() + ")");
            // start the observer clock: a state change at one end is seen by the other
            kickClock(mc, level);
            cmd("blueprint verify room");
            restartWait();
            stage = 1;
            return;
        }
        if (!waited(30)) {
            return;
        }
        Blueprint.Status st = readStatus("room");
        check(st != null, "the bot wrote a status file for room");
        if (st != null) {
            long wrongState = st.discrepancies().stream().filter(d -> d.kind() == Blueprint.DiscrepancyKind.WRONG_STATE).count();
            log("status: " + st.placed() + "/" + st.total() + " placed, " + st.discrepancies().size() + " discrepancies, note " + st.note());
            check(wrongState >= 8, "status file highlights at least 8 wrong-state cells (" + wrongState + ")");
            check(st.discrepancies().stream().noneMatch(d -> d.kind() == Blueprint.DiscrepancyKind.UNSUPPORTED),
                    "no cell of the room is reported unsupported");
            check(!st.note().startsWith("done"), "the bot does not call a room with wrong cells done (" + st.note() + ")");
            for (Blueprint.Discrepancy d : st.discrepancies()) {
                log("  " + d.kind() + " " + d.x() + "," + d.y() + "," + d.z() + " " + d.expected() + " actual " + d.actual() + " (" + d.reason() + ")");
            }
            check(st.discrepancies().stream().noneMatch(d -> d.reason().contains("powered") || d.reason().contains("lit=")),
                    "no discrepancy blames a runtime property while the clock runs");
        }
        state = State.MAIN_REPAIR;
    }

    private void kickClock(Minecraft mc, ServerLevel level) {
        mc.getSingleplayerServer().submit(() -> {
            // one scheduled tick makes one observer pulse; its neighbour is watching, so the pair keeps each other going
            BlockPos b = new BlockPos(X0 + 11, floorY + 1, Z0);
            level.scheduleTick(b, level.getBlockState(b).getBlock(), 2);
        }).join();
    }

    private void mainRepair(Minecraft mc, ServerLevel level) {
        editedBp = null;
        liveEditDone = false;
        ticks = 0;
        repairStartMs = System.currentTimeMillis();
        cmd("set allowInventory false"); // the default: the repair must turn it on itself and put it back
        cmd("blueprint repair room wrong-state");
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        check(s != null && s.isActive(), "a scoped repair session started (" + (s == null ? "none" : s.state()) + ")");
        state = State.MAIN_WAIT;
    }

    private void mainWait(Minecraft mc, ServerLevel level) {
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        if (s == null) {
            check(false, "repair session exists while waiting");
            finish(mc);
            return;
        }
        ticks++;
        // the owner edits the blueprint while the bot works: one pending cell is erased, another is changed
        if (!liveEditDone && ticks >= 25 && s.isActive()) {
            liveEdit();
        }
        if (ticks % 40 == 0 && ticks <= 1600) {
            var p = mc.player;
            log("diag t" + ticks + " phase=" + BuilderProcess.lastPlacePhase
                    + " yawErr=" + (int) BuilderProcess.lastPlaceYawErr
                    + " pitchErr=" + (int) BuilderProcess.lastPlacePitchErr
                    + " blocked=" + BuilderProcess.lastPlaceBlocked
                    + " pos=" + p.blockPosition().toShortString() + " yaw=" + (int) p.getYRot() + " pitch=" + (int) p.getXRot()
                    + " slot=" + p.getInventory().getSelectedSlot() + " held=" + p.getMainHandItem().getItem()
                    + " sneak=" + p.isCrouching() + " builder=" + baritone.getBuilderProcess().isActive()
                    + " " + s.statusNote()
                    + " goal=" + baritone.getPathingBehavior().getGoal());
            if (ticks == 320 || ticks == 700 || ticks == 880) {
                probeStands(mc, mc.getSingleplayerServer().overworld());
            }
            if (ticks % 120 == 0) {
                List<String> bad = serverMismatches(mc.getSingleplayerServer().overworld(), editedBp != null ? editedBp : mainBp);
                StringBuilder sb = new StringBuilder("  still wrong on the server (" + bad.size() + "):");
                for (String m : bad) {
                    sb.append(" [").append(m.length() > 70 ? m.substring(0, 70) : m).append(']');
                }
                log(sb.toString());
            }
        }
        if (ticks % 200 == 0) {
            log("repairing... t" + ticks + " " + s.statusNote() + " builder=" + baritone.getBuilderProcess().isActive()
                    + " adjust=" + baritone.getBlueprintAdjustProcess().isActive()
                    + " pending=" + s.pendingKeys().size() + " at " + mc.player.blockPosition().toShortString());
        }
        if (s.isActive() && ticks < REPAIR_TIMEOUT_TICKS) {
            return;
        }
        if (s.isActive()) {
            cmd("blueprint stop");
            check(false, "repair finished within " + REPAIR_TIMEOUT_TICKS + " ticks (stopped via #blueprint stop)");
            finish(mc);
            return;
        }
        log("repair ended after " + ticks + " ticks: " + s.statusNote() + " (" + (System.currentTimeMillis() - repairStartMs) / 1000 + " s)");
        for (Blueprint.Discrepancy f : s.failedDiscrepancies()) {
            log("  failed " + f.x() + "," + f.y() + "," + f.z() + " " + f.expected() + ": " + f.reason());
        }
        check(s.state() == BlueprintRepairSession.SessionState.SUCCEEDED, "repair session SUCCEEDED (" + s.state() + ")");
        state = State.MAIN_CHECK;
        stage = 0;
    }

    /** Asks the builder's own stand search where each still-wrong cell can be placed from. */
    private void probeStands(Minecraft mc, ServerLevel level) {
        Blueprint want = editedBp != null ? editedBp : mainBp;
        var bsi = new baritone.utils.BlockStateInterface(baritone.getPlayerContext());
        var schem = BlueprintStateHelper.toSchematic(want, null, java.util.Set.of());
        int[] o = want.origin();
        for (Blueprint.Cell c : want.cells()) {
            BlockPos pos = new BlockPos(c.x(), c.y(), c.z());
            BlueprintRepairSession.CellObservation obs = serverCell(level, c.x(), c.y(), c.z());
            if (BlockStateSpec.matches(c.block(), c.properties(), obs.block(), obs.properties())
                    || !BlueprintStateHelper.isSimulatedFamily(BlueprintStateHelper.lookupBlock(c.block()))) {
                continue;
            }
            BlockState desired = schem.desiredState(c.x() - o[0], c.y() - o[1], c.z() - o[2], Blocks.AIR.defaultBlockState(), List.of());
            var stands = BlueprintStateHelper.feasibleOrientationStands(baritone.getPlayerContext(), bsi, pos, desired,
                    schem.placementTest(desired, pos, mc.level));
            boolean plausible = desired.getCollisionShape(mc.level, pos).isEmpty()
                    || mc.level.isUnobstructed(mc.player, desired.getCollisionShape(mc.level, pos).move(pos.getX(), pos.getY(), pos.getZ()));
            log("probe t" + ticks + " " + c.spec() + " at " + pos.toShortString() + " occupied=" + !obs.isAir() + " plausible=" + plausible
                    + " player=" + mc.player.blockPosition().toShortString() + ": " + stands.size() + " stands "
                    + (stands.size() > 4 ? stands.subList(0, 4) : stands));
        }
    }

    private void liveEdit() {
        liveEditDone = true;
        editedBp = Blueprint.read("room", mainBp.write());
        int rx = X0 + 5, ry = floorY + 1, rz = Z0 + 5;
        editedBp.erase(rx, ry, rz);                                                  // the turned repeater is no longer wanted
        editedBp.paint(X0 + 1, floorY + 1, Z0 + 5, "piston[extended=false,facing=north]"); // and the piston should face north
        writeBlueprint(editedBp);
        log("live edit written: repeater " + rx + "," + ry + "," + rz + " erased, piston turned north (v" + editedBp.version() + ")");
    }

    private void mainCheck(Minecraft mc, ServerLevel level) {
        Blueprint want = editedBp != null ? editedBp : mainBp;
        List<String> bad = serverMismatches(level, want);
        for (String m : bad) {
            log("  server mismatch: " + m);
        }
        check(bad.isEmpty(), "server: every static property of every cell matches the (edited) blueprint (" + bad.size() + " mismatches)");
        // spot checks that name the families the player asked for
        check("south".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(1, 1, 0, ""))), "facing")), "server: door A faces south");
        check("right".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(3, 1, 0, ""))), "hinge"))
                && "true".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(3, 1, 0, ""))), "open")),
                "server: door B hinge right and open");
        check("true".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(5, 2, 0, ""))), "open")), "server: trapdoor open");
        check("north".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(1, 1, 3, ""))), "facing"))
                && "left".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(1, 1, 3, ""))), "type"))
                && "right".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(2, 1, 3, ""))), "type")),
                "server: double chest faces north, left + right");
        check("3".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(5, 1, 3, ""))), "delay")), "server: repeater delay 3");
        check("subtract".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(6, 1, 4, ""))), "mode")), "server: comparator subtract");
        check("north".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(1, 1, 5, ""))), "facing")), "server: piston faces north after the live edit");
        check("north".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(3, 1, 5, ""))), "facing")), "server: observer faces north");
        check("wall".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(6, 1, 2, ""))), "face")), "server: lever on the wall");
        check("west".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(6, 1, 2, ""))), "facing")), "server: lever faces west");
        check("south".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(6, 1, 6, ""))), "facing")), "server: furnace faces south");
        check("east".equals(BlueprintStateHelper.valueOf(level.getBlockState(at(new Spec(2, 1, 5, ""))), "facing")), "server: sticky piston faces east");
        check(!Baritone.settings().allowInventory.value, "allowInventory is back to off after the repair");
        // the live edit erased the repeater: it must NOT have been restored or touched
        BlockState erased = level.getBlockState(at(new Spec(5, 1, 5, "")));
        check(erased.is(Blocks.REPEATER) && "east".equals(BlueprintStateHelper.valueOf(erased, "facing")),
                "server: the erased cell's repeater was left exactly as it was found (" + erased + ")");
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        check(s != null && s.failedKeys().isEmpty(), "no cell failed its repair");
        log("clock flips so far: " + clockFlips + ", builder ticks " + builderTicks + ", adjust ticks " + adjustTicks);
        check(clockFlips >= 2, "the observer clock kept toggling powered during the repair (" + clockFlips + " flips)");
        ticks = 0;
        builderTicks = 0;
        adjustTicks = 0;
        state = State.SOAK;
    }

    private void soak(Minecraft mc, ServerLevel level) {
        if (++ticks < SOAK_TICKS) {
            return;
        }
        check(builderTicks == 0, "soak: the builder never restarted while the circuit kept toggling (" + builderTicks + " active ticks)");
        check(adjustTicks == 0, "soak: nothing was right-clicked again while the circuit kept toggling (" + adjustTicks + " active ticks)");
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        check(s != null && !s.isActive(), "soak: the repair session stayed finished");
        cmd("blueprint verify room");
        stage = 0;
        restartWait();
        state = State.EDGE_LEGACY; // verify result is read at the start of the next state
        stage = 100;
    }

    // ---- edge: legacy name-only and Phase 2.1 files ------------------------------------------------------------------------------

    private void edgeLegacy(Minecraft mc, ServerLevel level) {
        if (stage == 100) {
            if (!waited(30)) {
                return;
            }
            Blueprint.Status st = readStatus("room");
            Blueprint want = editedBp != null ? editedBp : mainBp;
            check(st != null && st.discrepancies().isEmpty() && st.placed() == want.size(),
                    "re-verify after the soak: every cell matches while the clock toggles (" + (st == null ? "no status"
                            : st.placed() + "/" + st.total() + " " + st.note() + ", " + st.discrepancies().size() + " discrepancies") + ")");
            if (!only.contains("legacy")) {
                state = nextAfterLegacy();
                if (state == State.DONE) {
                    finish(mc);
                }
                stage = 0;
                return;
            }
            stage = 0;
        }
        if (stage == 0) {
            // two small lines of blocks: one name-only file, one Phase 2.1 file with explicit log / slab / straight stair states
            int oz = Z0 + 12;
            mc.getSingleplayerServer().submit(() -> {
                put(level, new BlockPos(X0, floorY + 1, oz), stateOf("oak_log[axis=x]"));
                put(level, new BlockPos(X0 + 1, floorY + 1, oz), stateOf("oak_slab[type=top,waterlogged=false]"));
                put(level, new BlockPos(X0 + 2, floorY + 1, oz), stateOf("oak_stairs[facing=west,half=top,shape=inner_left,waterlogged=false]"));
                put(level, new BlockPos(X0, floorY + 1, oz + 2), stateOf("oak_log[axis=y]"));
                put(level, new BlockPos(X0 + 1, floorY + 1, oz + 2), stateOf("oak_slab[type=bottom,waterlogged=false]"));
                put(level, new BlockPos(X0 + 2, floorY + 1, oz + 2), stateOf("oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]"));
            }).join();
            String legacy = "ost1\n3 1 1\n# blueprint legacy origin " + X0 + " " + (floorY + 1) + " " + oz + " version 4\n"
                    + "0 0 0 oak_log\n1 0 0 oak_slab\n2 0 0 oak_stairs\n";
            String p21 = "ost1\n3 1 1\n# blueprint p21 origin " + X0 + " " + (floorY + 1) + " " + (oz + 2) + " version 9\n"
                    + "0 0 0 oak_log[axis=y]\n1 0 0 oak_slab[type=bottom,waterlogged=false]\n"
                    + "2 0 0 oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]\n";
            try {
                Path dir = BlueprintBehavior.dir();
                CenterFeed.writeAtomic(dir.resolve("legacy.ost"), legacy);
                CenterFeed.writeAtomic(dir.resolve("p21.ost"), p21);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            restartWait();
            stage = 10; // let the client receive the new blocks before anyone looks at them
            return;
        }
        if (stage == 10) {
            if (!waited(20)) {
                return;
            }
            cmd("blueprint verify legacy");
            restartWait();
            stage = 1;
            return;
        }
        if (stage == 1) {
            if (!waited(30)) {
                return;
            }
            Blueprint.Status st = readStatus("legacy");
            check(st != null && st.discrepancies().isEmpty() && st.placed() == 3,
                    "legacy name-only file verifies cleanly against differently oriented blocks (" + (st == null ? "no status"
                            : st.placed() + "/" + st.total() + " " + st.note()) + ")");
            cmd("blueprint verify p21");
            restartWait();
            stage = 2;
            return;
        }
        if (stage == 2) {
            if (!waited(30)) {
                return;
            }
            Blueprint.Status st = readStatus("p21");
            check(st != null && st.discrepancies().isEmpty() && st.placed() == 3,
                    "Phase 2.1 file verifies cleanly (" + (st == null ? "no status" : st.placed() + "/" + st.total() + " " + st.note()) + ")");
            // and one wrong Phase 2.1 cell is still reported the old way
            int oz = Z0 + 12;
            mc.getSingleplayerServer().submit(() -> put(level, new BlockPos(X0, floorY + 1, oz + 2), stateOf("oak_log[axis=x]"))).join();
            restartWait();
            stage = 20;
            return;
        }
        if (stage == 20) {
            if (!waited(20)) {
                return;
            }
            cmd("blueprint verify p21");
            restartWait();
            stage = 3;
            return;
        }
        if (stage == 3) {
            if (!waited(30)) {
                return;
            }
            Blueprint.Status st = readStatus("p21");
            check(st != null && st.discrepancies().size() == 1
                            && st.discrepancies().get(0).kind() == Blueprint.DiscrepancyKind.WRONG_STATE,
                    "a wrong Phase 2.1 cell is still one WRONG_STATE discrepancy (" + (st == null ? "no status" : st.discrepancies().size()) + ")");
            state = nextAfterLegacy();
                if (state == State.DONE) {
                    finish(mc);
                }
            stage = 0;
        }
    }

    // ---- edge: unsupported stays unresolved ---------------------------------------------------------------------------------------

    private List<Spec> oddCells() {
        return List.of(
                new Spec(0, 0, 0, "oak_door[facing=north,half=lower,hinge=left,open=false,sparkle=yes]"),
                new Spec(2, 0, 0, "oak_trapdoor[facing=north,half=top,open=false,waterlogged=true]"),
                new Spec(4, 1, 0, "oak_door[facing=north,half=upper,hinge=left,open=false]"));
    }

    private void edgeOdd(Minecraft mc, ServerLevel level) {
        int oz = Z0 + 18;
        if (stage == 0) {
            Blueprint odd = blueprintOf("odd", oddCells(), X0, floorY + 1, oz);
            writeBlueprint(odd);
            mc.getSingleplayerServer().submit(() -> {
                // the world holds blocks of the same kinds, so only the file's explicit state can be the problem
                put(level, new BlockPos(X0, floorY + 1, oz), Blocks.OAK_DOOR.defaultBlockState());
                put(level, new BlockPos(X0 + 2, floorY + 1, oz), Blocks.OAK_TRAPDOOR.defaultBlockState());
            }).join();
            cmd("blueprint verify odd");
            restartWait();
            stage = 1;
            return;
        }
        if (stage == 1) {
            if (!waited(30)) {
                return;
            }
            Blueprint.Status st = readStatus("odd");
            long unsupported = st == null ? -1 : st.discrepancies().stream().filter(d -> d.kind() == Blueprint.DiscrepancyKind.UNSUPPORTED).count();
            check(unsupported == 3, "all three unsupported cells are reported UNSUPPORTED (" + unsupported + ")");
            check(st != null && !st.note().startsWith("done") && st.placed() == 0, "unsupported cells are never counted as placed or done ("
                    + (st == null ? "no status" : st.placed() + " placed, " + st.note()) + ")");
            if (st != null) {
                for (Blueprint.Discrepancy d : st.discrepancies()) {
                    log("  " + d.kind() + " " + d.x() + "," + d.y() + "," + d.z() + " " + d.expected() + " (" + d.reason() + ")");
                }
            }
            snapshotOdd = oddSnapshot(level, oz);
            cmd("blueprint repair odd all");
            ticks = 0;
            state = State.ODD_WAIT;
        }
    }

    private String snapshotOdd;

    private String oddSnapshot(ServerLevel level, int oz) {
        return level.getBlockState(new BlockPos(X0, floorY + 1, oz)) + "|" + level.getBlockState(new BlockPos(X0 + 2, floorY + 1, oz))
                + "|" + level.getBlockState(new BlockPos(X0 + 4, floorY + 2, oz)) + "|" + level.getBlockState(new BlockPos(X0 + 4, floorY + 1, oz));
    }

    private void oddWait(Minecraft mc, ServerLevel level) {
        if (++ticks < 60) {
            return;
        }
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        check(s != null && !s.isActive() && s.state() == BlueprintRepairSession.SessionState.PARTIAL,
                "repair of only-unsupported cells ends PARTIAL, nothing to build (" + (s == null ? "no session" : s.state()) + ")");
        check(!baritone.getBuilderProcess().isActive() && !baritone.getBlueprintAdjustProcess().isActive(), "no builder or adjuster started for unsupported cells");
        check(snapshotOdd.equals(oddSnapshot(level, Z0 + 18)), "server: the blocks of the unsupported cells were not touched");
        if (nextAfterOdd() == State.DONE) {
            finish(mc);
            return;
        }
        stage = 0;
        state = State.LIVE_ADJ;
    }

    // ---- live build: right-click adjustments without a repair ----------------------------------------------------------------

    private void liveAdjust(Minecraft mc, ServerLevel level) {
        int oz = Z0 + 24;
        BlockPos rep = new BlockPos(X0 + 1, floorY + 1, oz);
        BlockPos cmpPos = new BlockPos(X0 + 3, floorY + 1, oz);
        BlockPos trap = new BlockPos(X0 + 5, floorY + 1, oz);
        if (stage == 0) {
            List<Spec> cells = new ArrayList<>();
            cells.add(new Spec(1, 0, 0, "repeater[delay=4,facing=east,locked=false,powered=false]"));
            cells.add(new Spec(3, 0, 0, "comparator[facing=north,mode=subtract,powered=false]"));
            cells.add(new Spec(5, 0, 0, "oak_trapdoor[facing=north,half=bottom,open=true,powered=false,waterlogged=false]"));
            writeBlueprint(blueprintOf("lv", cells, X0, floorY + 1, oz));
            mc.getSingleplayerServer().submit(() -> {
                for (int dx = 0; dx <= 6; dx++) {
                    put(level, new BlockPos(X0 + dx, floorY, oz), Blocks.STONE_BRICKS.defaultBlockState());
                }
                // the right blocks, placed right, with only the right-click state wrong
                put(level, rep, stateOf("repeater[delay=1,facing=east,locked=false,powered=false]"));
                put(level, cmpPos, stateOf("comparator[facing=north,mode=compare,powered=false]"));
                put(level, trap, stateOf("oak_trapdoor[facing=north,half=bottom,open=false,powered=false,waterlogged=false]"));
            }).join();
            restartWait();
            stage = 1;
            return;
        }
        if (stage == 1) {
            if (!waited(30)) {
                return;
            }
            cmd("blueprint live lv");
            ticks = 0;
            stage = 2;
            return;
        }
        boolean right = "4".equals(BlueprintStateHelper.valueOf(level.getBlockState(rep), "delay"))
                && "subtract".equals(BlueprintStateHelper.valueOf(level.getBlockState(cmpPos), "mode"))
                && "true".equals(BlueprintStateHelper.valueOf(level.getBlockState(trap), "open"));
        if (!right && ++ticks < 1200) {
            return;
        }
        log("live adjust: " + ticks + " ticks, repeater " + level.getBlockState(rep) + ", comparator " + level.getBlockState(cmpPos)
                + ", trapdoor " + level.getBlockState(trap));
        check(right, "live build: repeater delay 4, comparator subtract and trapdoor open set by right-click (" + ticks + " ticks)");
        cmd("blueprint stop");
        finish(mc);
    }

    // ---- end ---------------------------------------------------------------------------------------------------------------------

    private void finish(Minecraft mc) {
        state = State.DONE;
        log(String.format(Locale.ROOT, "SUMMARY %s failures=%d%s", failures.isEmpty() ? "PASS" : "FAIL", failures.size(),
                failures.isEmpty() ? "" : " " + failures));
        if (Boolean.getBoolean("ostinato.blueprinttest.exit")) {
            mc.execute(mc::stop);
        }
    }
}
