/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * PvpProcess on a headless bot. The process is the client's own, unforked: it runs against this bot's ICombatInput
 * (HeadlessCombatInput), ICombatWorld (tab list) and entity mirror. The one thing the client has and this bot does not
 * is the PathingControlManager, so this applies the PathingCommand a tick returns the way that manager would.
 */
package baritone.headless;

import baritone.api.pathing.goals.Goal;
import baritone.api.process.PathingCommand;
import baritone.process.PvpProcess;

final class HeadlessPvp {

    /** A goal is replanned at most this often while a path is running (A* every tick would never get anywhere). */
    private static final int REPLAN_TICKS = 20;

    private final HeadlessBot bot;
    private final HeadlessBaritone host;
    private final HeadlessCombatInput input;
    /** Built on first use: an idle bot (almost all of a fleet's life) carries none of the fight stack. */
    private PvpProcess process;

    private Goal lastGoal;
    private long lastPlanTick = Long.MIN_VALUE;
    private boolean running;
    private String lastCommand = "-";

    HeadlessPvp(HeadlessBot bot, HeadlessBaritone host, HeadlessCombatInput input) {
        this.bot = bot;
        this.host = host;
        this.input = input;
    }

    /** The bot's PvpProcess, the client's own, built the first time it is asked for (inside the bot's context scope). */
    synchronized PvpProcess process() {
        if (process == null) {
            process = new PvpProcess(host);
        }
        return process;
    }

    private synchronized PvpProcess built() {
        return process;
    }

    /** Whether the fight stack exists yet (it should not for a bot that never fought). */
    boolean processBuilt() {
        return built() != null;
    }

    HeadlessCombatInput input() {
        return input;
    }

    /** Fights {@code name}; null fights every other player in range. */
    void start(String name) {
        if (name == null || name.isBlank()) {
            process().attackPlayers();
        } else {
            process().attackPlayer(name);
        }
        begin();
    }

    private void begin() {
        input.controller().assumeCarriedIfUnsent();
        running = true;
        lastGoal = null;
        lastPlanTick = Long.MIN_VALUE;
    }

    /** Mobs rather than players. */
    void startHostiles() {
        process().attackHostiles();
        begin();
    }

    /** Non-creeper survival hostiles (skeletons, zombies, spiders, blazes, wither skeletons, shulkers, etc.). */
    void startSurvivalMobs() {
        process().attackSurvivalMobs();
        begin();
    }

    void cancel() {
        if (running && built() != null) {
            built().onLostControl();
        }
        input.reset();
        running = false;
        lastGoal = null;
    }

    boolean active() {
        return running && built() != null && built().isActive();
    }

    String status() {
        PvpProcess p = built();
        return running && p != null ? p.displayName() + " " + p.stats() + " last=" + lastCommand + " dec=" + p.traceDec() : "idle";
    }

    /** The head of the fight's tick: pick the crosshair from the look already sent, run the process, apply its command. */
    void tick(float sentYaw, float sentPitch) {
        input.beginTick(sentYaw, sentPitch);
        PathingCommand command = process().onTick(false, true);
        apply(command);
    }

    /** Sends the tick's actions; the caller holds the last-sent look around this and restores the new one after. */
    void flush() {
        input.flush();
    }

    private void apply(PathingCommand command) {
        lastCommand = command == null ? "-" : command.commandType.name();
        if (command == null) {
            return;
        }
        var pathing = host.getPathingBehavior();
        switch (command.commandType) {
            case REQUEST_PAUSE, SET_GOAL_AND_PAUSE -> {
                // The process steers by keys this tick; a path that is running would fight them.
                if (pathing.isPathing()) {
                    pathing.cancelEverything();
                    lastGoal = null;
                }
            }
            case SET_GOAL_AND_PATH, CANCEL_AND_SET_GOAL, REVALIDATE_GOAL_AND_PATH, FORCE_REVALIDATE_GOAL_AND_PATH -> {
                Goal goal = command.goal;
                if (goal == null) {
                    return;
                }
                long now = bot.ticks();
                boolean idle = !pathing.isPathing();
                boolean changed = lastGoal == null || !lastGoal.equals(goal);
                if (idle || (changed && now - lastPlanTick >= REPLAN_TICKS)) {
                    pathing.gotoGoal(goal);
                    lastGoal = goal;
                    lastPlanTick = now;
                }
            }
            case DEFER -> {
            }
        }
    }
}
