/*
 * Ostinato: public common-side host contract for headless agents (e.g. TenorClef)
 * running directly on a protocol bot without net.minecraft.client.* singletons.
 */
package baritone.api.headless;

import baritone.api.IBaritone;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.IPlayerController;
import baritone.api.utils.input.Input;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;

import java.nio.file.Path;
import java.util.function.Consumer;

public interface IHeadlessHost {

    String botId();

    Player player();

    Level level();

    IBaritone baritone();

    IPlayerContext playerContext();

    IPlayerController playerController();

    Iterable<Entity> worldEntities();

    boolean isChunkLoaded(int chunkX, int chunkZ);

    boolean isConnected();

    default boolean isInGame() {
        return isConnected() && player() != null && level() != null;
    }

    long tickCount();

    void sendChat(String message);

    void setChatReceiveListener(Consumer<String> listener);

    double mouseSensitivity();

    void setInputState(boolean forward, boolean back, boolean left, boolean right,
                       boolean jump, boolean sneak, boolean sprint);

    void setInputOverride(Input input, boolean pressed);

    boolean isInputPressed(Input input);

    void clickContainerSlot(int containerId, int slot, int button, String clickType);

    void clickContainerButton(int containerId, int buttonId);

    void closeContainer();

    void respawn();

    Path configDir();

    void requestStop();

    HitResult rayTrace(double reach, boolean includeFluids);

    // ---- Opt-in light updates, city telemetry, and real-time fleet scaling (default no-ops for legacy mocks) ----

    /** Enables or disables real client light packet decoding ({@code keepLight}) on this bot's chunk store. */
    default void setKeepLight(boolean keepLight) {
    }

    /** True when this bot's chunk store decodes real client block/sky light updates. */
    default boolean isKeepLight() {
        return false;
    }

    /** Monotonic counter incremented each time a server light update packet is applied to this bot. */
    default long lightUpdateVersion() {
        return 0L;
    }

    /** Publishes a pure JSON snapshot of the live Living City & Backrooms coordinator state for Command Center. */
    default void publishCityTelemetry(String json) {
    }

    /** Requests the multi-instance fleet controller to adjust the active bot count to {@code targetCount} in real time. */
    default void requestFleetScale(int targetCount) {
    }

    /** Current number of managed bots in this JVM fleet (or 1 when standalone). */
    default int fleetBotCount() {
        return 1;
    }

    /** Current target bot count configured on this JVM fleet (or {@link #fleetBotCount()} when standalone). */
    default int fleetTargetBotCount() {
        return fleetBotCount();
    }

    /** Ordered list of managed bot IDs in this JVM fleet. */
    default java.util.List<String> fleetBotIds() {
        return java.util.List.of(botId());
    }

    /** Dispatches a command line to another bot in the same JVM fleet (used by the city leader to coordinate roles). */
    default void dispatchFleetCommand(String targetBot, String command) {
    }

    /** Queues a vanilla controls-only block placement at {@code (x, y, z)} using the bot's held/inventory block. */
    default void queuePlaceBlock(int x, int y, int z, String blockId) {
    }

    /** Queues a vanilla controls-only block break at {@code (x, y, z)}. */
    default void queueBreakBlock(int x, int y, int z) {
    }

    /** True while the bot's headless movement/mining/placing/crafting/combat driver is actively executing a command. */
    default boolean isDriverBusy() {
        return false;
    }
}
