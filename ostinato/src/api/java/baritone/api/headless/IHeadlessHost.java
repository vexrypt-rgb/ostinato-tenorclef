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

    // ---- Competition, Team-Aware PvP, Multi-Dimension, & Merchant Trading ----

    /** Current scoreboard team name synced from the server (or null if unteamed). */
    default String teamName() {
        return null;
    }

    /** Scoreboard team name of another player (or null if unteamed). */
    default String teamOf(String playerName) {
        return null;
    }

    /** Configures neutral team names (e.g. {@code guild}) that PvP must never target. */
    default void setNeutralTeams(java.util.Collection<String> teamNames) {
    }

    /** Configures an Overworld sanctuary rectangle where PvP is suppressed. */
    default void setSanctuaryBounds(int minX, int minZ, int maxX, int maxZ) {
    }

    /** Starts native headless PvP targeting ({@code @players}, {@code @hostiles}, or specific player name). */
    default void startPvp(String targetSpec) {
    }

    /** Stops native headless PvP targeting. */
    default void stopPvp() {
    }

    /** True while native headless PvP is active. */
    default boolean isPvpActive() {
        return false;
    }

    /** Compact dimension character ({@code 'o'} Overworld, {@code 'n'} Nether, {@code 'e'} End). */
    default char dimensionChar() {
        return 'o';
    }

    /** Synced vanilla experience level (from {@code ClientboundSetExperiencePacket}). */
    default int experienceLevel() {
        return 0;
    }

    /** Publishes pure JSON telemetry for the 3-faction Competition &amp; Manhunt HUD in Command Center. */
    default void publishCompetitionTelemetry(String json) {
    }

    /** Selects a merchant trade offer index on an open {@code MerchantMenu} via {@code ServerboundSelectTradePacket}. */
    default void selectMerchantTrade(int offerIndex) {
    }

    /** Current bot world X/Y/Z snapshot for another fleet member, or null if offline/unknown. */
    default double[] fleetBotPosition(String targetBot) {
        return null;
    }

    /** Compact dimension char for another fleet member ({@code 'o'|'n'|'e'|'?'}). */
    default char fleetBotDimension(String targetBot) {
        return '?';
    }

    /** Total death count observed for this bot. */
    default int deathCount() {
        return 0;
    }

    /** Sends a vanilla entity attack + punch packet for {@code target} after syncing the held slot. */
    default void attackEntity(Entity target) {
    }

    /** Sends a vanilla held-item use packet (e.g. throw Ender Pearl, eat food, fire bow) along the current look. */
    default void useHeldItem() {
    }

    /** Drops one item (or the full held stack when {@code all} is true) via vanilla {@code DROP_ITEM}. */
    default void dropHeldItem(boolean all) {
    }

    /**
     * Real vanilla advancements completed by this bot (synced from {@code ClientboundUpdateAdvancementsPacket}),
     * mapping advancement path (e.g. {@code story/enter_the_nether}) to {@code "<TYPE>|<Title>"}
     * where {@code TYPE} is {@code TASK}, {@code GOAL}, or {@code CHALLENGE}.
     */
    default java.util.Map<String, String> completedAdvancements() {
        return java.util.Map.of();
    }
}
