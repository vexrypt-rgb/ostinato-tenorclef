/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 3). New file, replaces no Baritone code.
 *
 * A Level that reads its blocks from the bot's decoded chunk store instead of a ClientLevel's
 * ClientChunkCache. Vanilla Player construction, collision queries, ray traces and the movement
 * helpers all take a Level; this is that Level, with every world-mutating, lighting, sound and
 * entity-tracking method reduced to a no-op. Nothing here ticks, renders or talks to a server.
 */
package baritone.headless;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Continuation;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.Difficulty;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.client.multiplayer.ClientRecipeContainer;
import net.minecraft.world.item.crafting.RecipeAccess;
import net.minecraft.world.item.crafting.SelectableRecipe;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class HeadlessLevel extends Level {

    private final HeadlessChunkStore store;
    private final HeadlessChunkSource chunkSource;
    private volatile HeadlessEntityTracker entityTracker;
    private volatile ResourceKey<Level> currentDimension;
    private volatile Holder<DimensionType> dimensionType;
    private final RegistryAccess registryAccess;
    private final TickRateManager tickRateManager = new TickRateManager();
    private final Scoreboard scoreboard = new Scoreboard();
    private final net.minecraft.client.ClientClockManager clockManager = new net.minecraft.client.ClientClockManager();
    // Ostinato: furnace menus read property sets from this on construction. Empty until UpdateRecipes.
    private RecipeAccess recipes = new ClientRecipeContainer(java.util.Map.of(), SelectableRecipe.SingleInputSet.empty());
    private final LevelEntityGetter<Entity> entities = new LevelEntityGetter<>() {
        @Override
        public Entity get(int id) {
            return entityTracker == null ? null : entityTracker.commonEntity(id);
        }

        @Override
        public Entity get(UUID uuid) {
            if (entityTracker == null || uuid == null) {
                return null;
            }
            for (Entity e : entityTracker.commonEntities()) {
                if (uuid.equals(e.getUUID())) {
                    return e;
                }
            }
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return commonEntities();
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> type, AbortableIterationConsumer<U> consumer) {
            for (Entity e : commonEntities()) {
                U cast = type.tryCast(e);
                if (cast != null && consumer.accept(cast) == Continuation.ABORT) {
                    return;
                }
            }
        }

        @Override
        public void get(AABB area, java.util.function.Consumer<Entity> consumer) {
            for (Entity e : commonEntities()) {
                if (e.getBoundingBox().intersects(area)) {
                    consumer.accept(e);
                }
            }
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> type, AABB area,
                                           AbortableIterationConsumer<U> consumer) {
            for (Entity e : commonEntities()) {
                U cast = type.tryCast(e);
                if (cast != null && e.getBoundingBox().intersects(area)
                        && consumer.accept(cast) == Continuation.ABORT) {
                    return;
                }
            }
        }
    };
    private LevelData.RespawnData respawnData = LevelData.RespawnData.DEFAULT;
    private final net.minecraft.world.level.border.WorldBorder worldBorder = new net.minecraft.world.level.border.WorldBorder();
    /** Nothing is ever scheduled: the bot never ticks the world, it only reads blocks. */
    private final EmptyTicks<net.minecraft.world.level.block.Block> blockTicks = new EmptyTicks<>();
    private final EmptyTicks<net.minecraft.world.level.material.Fluid> fluidTicks = new EmptyTicks<>();

    private static final class EmptyTicks<T> implements net.minecraft.world.ticks.LevelTickAccess<T> {
        @Override
        public void schedule(net.minecraft.world.ticks.ScheduledTick<T> tick) {
        }

        @Override
        public boolean hasScheduledTick(BlockPos pos, T type) {
            return false;
        }

        @Override
        public int count() {
            return 0;
        }

        @Override
        public boolean willTickThisTick(BlockPos pos, T type) {
            return false;
        }
    }

    public HeadlessLevel(HeadlessChunkStore store, ResourceKey<Level> dimension,
                         RegistryAccess registryAccess, Holder<DimensionType> dimensionType) {
        super(new HeadlessLevelData(), dimension, registryAccess, dimensionType, false, false, 0L, 1);
        this.store = store;
        this.chunkSource = new HeadlessChunkSource(this, store);
        this.currentDimension = dimension;
        this.dimensionType = dimensionType;
        this.registryAccess = registryAccess;
    }

    /** Ostinato: resolves a wire dimension identifier (e.g. {@code minecraft:the_nether}) to its vanilla ResourceKey. */
    public static ResourceKey<Level> resolveDimensionKey(String dimensionId) {
        if (dimensionId != null) {
            String low = dimensionId.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("nether")) {
                return Level.NETHER;
            }
            if (low.contains("end")) {
                return Level.END;
            }
        }
        return Level.OVERWORLD;
    }

    private static DimensionType buildDimensionType(ResourceKey<Level> key, int minY, int height) {
        boolean nether = key == Level.NETHER;
        boolean end = key == Level.END;
        DimensionType.Skybox skybox = nether ? DimensionType.Skybox.NONE
                : (end ? DimensionType.Skybox.END : DimensionType.Skybox.OVERWORLD);
        double coordScale = nether ? 8.0 : 1.0;
        return new DimensionType(nether || end, !nether && !end, nether, false, coordScale, minY, height, height,
                HolderSet.direct(), nether ? 0.1f : 0.0f, new DimensionType.MonsterSettings(ConstantInt.of(0), 0),
                skybox, CardinalLighting.Type.DEFAULT, EnvironmentAttributeMap.EMPTY,
                HolderSet.direct(), Optional.empty());
    }

    /** Updates this headless level's active dimension &amp; Y bounds on cross-dimension respawn without replacing references. */
    public synchronized void setDimension(String dimensionId, int minY, int height) {
        ResourceKey<Level> key = resolveDimensionKey(dimensionId);
        int safeHeight = Math.max(16, height);
        this.currentDimension = key;
        this.dimensionType = Holder.direct(buildDimensionType(key, minY, safeHeight));
        this.chunkViews.clear();
        this.emptyChunk = null;
    }

    /**
     * Ostinato: set while remote entities are ticked, so they take the client branches (no server-side AI, damage or
     * effects) as a vanilla client's ClientLevel does. Everything else keeps this level's own answer.
     */
    private volatile boolean clientView;

    @Override
    public boolean isClientSide() {
        return clientView || super.isClientSide();
    }

    /** Runs {@code task} with this level answering as a client level. The tick thread only; not re-entrant across threads. */
    void asClient(Runnable task) {
        boolean was = clientView;
        clientView = true;
        try {
            task.run();
        } finally {
            clientView = was;
        }
    }

    /** ClientPacketListener.handleChangeDifficulty: the server's difficulty, which scales the damage the fight forecasts. */
    public void setDifficulty(Difficulty difficulty, boolean locked) {
        HeadlessLevelData data = (HeadlessLevelData) this.levelData;
        data.difficulty = difficulty;
        data.difficultyLocked = locked;
    }

    public void bindEntityTracker(HeadlessEntityTracker tracker) {
        this.entityTracker = tracker;
        if (tracker != null) {
            tracker.bindLevel(this);
        }
    }

    public Iterable<Entity> commonEntities() {
        return entityTracker == null ? List.of() : entityTracker.commonEntities();
    }

    /**
     * Ostinato: a level whose height matches the chunk store. Built without a server dimension registry so a
     * plain JVM can construct the pathing body after spawn.
     */
    public static HeadlessLevel create(HeadlessChunkStore store, RegistryAccess registryAccess) {
        return create(store, registryAccess, "minecraft:overworld");
    }

    public static HeadlessLevel create(HeadlessChunkStore store, RegistryAccess registryAccess, String dimensionId) {
        int minY = store.minSection() << 4;
        int height = store.expectedSections() << 4;
        ResourceKey<Level> key = resolveDimensionKey(dimensionId);
        DimensionType type = buildDimensionType(key, minY, height);
        return new HeadlessLevel(store, key, HeadlessRegistries.forLevel(registryAccess), Holder.direct(type));
    }

    // ------------------------------------------------------------------ world reads

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** Ostinato: the same store PlayerSim reads and placement prediction writes. */
    public HeadlessChunkStore chunks() {
        return store;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        int y = pos.getY();
        if (y < getMinY() || y >= getMinY() + getHeight()) {
            return AIR;
        }
        BlockState state = store.getBlockState(pos.getX(), y, pos.getZ());
        // VOID_AIR marks a cell whose chunk was never sent. For collision, fluid and ray traces that is air.
        return state.is(Blocks.VOID_AIR) ? AIR : state;
    }

    @Override
    public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
        return worldBorder;
    }

    @Override
    public List<net.minecraft.world.phys.shapes.VoxelShape> getEntityCollisions(Entity entity, AABB area) {
        // No entities exist headlessly, so nothing can obstruct a move.
        return List.of();
    }

    @Override
    public boolean hasChunk(int chunkX, int chunkZ) {
        return store.isChunkLoaded(chunkX, chunkZ);
    }

    @Override
    public boolean isLoaded(BlockPos pos) {
        return store.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /**
     * Ostinato: a vanilla chunk over the store's sections, for the entity code that asks a chunk before it reads
     * blocks (EntityFluidInteraction.hasFluidAndLoaded reads each section's fluid count). Returning null made every
     * vanilla entity here (the self mirror, the remote players) blind to water: never isInWater, never swimming,
     * a crit check that passed in a pool. Kept per column until the store says the column changed. A read view:
     * blocks are written through the store, never through it.
     */
    @Override
    public synchronized ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean load) {
        long version = store.chunkVersion(chunkX, chunkZ);
        long key = net.minecraft.world.level.ChunkPos.pack(chunkX, chunkZ);
        if (version < 0) {
            chunkViews.remove(key);
            // ClientChunkCache.getChunk: a missing column is the empty chunk when the caller asks to load
            if (!load) {
                return null;
            }
            if (emptyChunk == null) {
                emptyChunk = new LevelChunk(this, new net.minecraft.world.level.ChunkPos(0, 0));
            }
            return emptyChunk;
        }
        ChunkView view = chunkViews.get(key);
        if (view == null || view.version != version) {
            net.minecraft.world.level.chunk.LevelChunkSection[] sections =
                    store.viewSections(chunkX, chunkZ, () -> palettedContainerFactory().createForBiomes());
            if (sections == null) {
                return null;
            }
            view = new ChunkView(version, new LevelChunk(this, new net.minecraft.world.level.ChunkPos(chunkX, chunkZ),
                    net.minecraft.world.level.chunk.UpgradeData.EMPTY, new net.minecraft.world.ticks.LevelChunkTicks<>(),
                    new net.minecraft.world.ticks.LevelChunkTicks<>(), 0L, sections, null, null));
            chunkViews.put(key, view);
            if (chunkViews.size() > 1024) {
                chunkViews.clear();
                chunkViews.put(key, view);
            }
        }
        return view.chunk;
    }

    private record ChunkView(long version, LevelChunk chunk) {
    }

    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ChunkView> chunkViews = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private LevelChunk emptyChunk;

    /** Ostinato: Level.getChunk: the column with FULL status, loading it (the empty chunk when absent). */
    @Override
    public LevelChunk getChunk(int chunkX, int chunkZ) {
        return (LevelChunk) getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
    }

    @Override
    public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
        return this;
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        // Nothing headless samples heightmaps; the top of the build range is the neutral answer.
        return getMinY() + getHeight() - 1;
    }

    @Override
    public int getSkyDarken() {
        return 0;
    }

    @Override
    public int getBrightness(net.minecraft.world.level.LightLayer layer, BlockPos pos) {
        if (!store.isKeepLight() || pos == null) {
            return 0;
        }
        return layer == net.minecraft.world.level.LightLayer.BLOCK
                ? store.getBlockLight(pos.getX(), pos.getY(), pos.getZ())
                : store.getSkyLight(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public int getRawBrightness(BlockPos pos, int skyDarken) {
        if (!store.isKeepLight() || pos == null) {
            return 0;
        }
        int sky = Math.max(0, store.getSkyLight(pos.getX(), pos.getY(), pos.getZ()) - skyDarken);
        int blk = store.getBlockLight(pos.getX(), pos.getY(), pos.getZ());
        return Math.max(sky, blk);
    }

    @Override
    public BiomeManager getBiomeManager() {
        return null;
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return null;
    }

    @Override
    public int getSeaLevel() {
        return 63;
    }

    @Override
    public ResourceKey<Level> dimension() {
        return currentDimension;
    }

    @Override
    public DimensionType dimensionType() {
        return dimensionType.value();
    }

    @Override
    public Holder<DimensionType> dimensionTypeRegistration() {
        return dimensionType;
    }

    @Override
    public int getMinY() {
        return dimensionType.value().minY();
    }

    @Override
    public int getHeight() {
        return dimensionType.value().height();
    }

    @Override
    public RegistryAccess registryAccess() {
        return registryAccess;
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return FeatureFlags.VANILLA_SET;
    }

    /**
     * Ostinato: the dimension's constant attributes, as vanilla's own levels start from (addDimensionLayer). The entity
     * tick reads one in lava (FAST_LAVA, Entity.updateFluidInteraction); null threw there and cancelled the fight. Built on
     * first use: the dimension type is set by the constructor, after Level's.
     */
    private EnvironmentAttributeSystem environment;

    @Override
    public EnvironmentAttributeSystem environmentAttributes() {
        EnvironmentAttributeSystem e = environment;
        if (e == null) {
            e = EnvironmentAttributeSystem.builder().addConstantLayer(dimensionType().attributes()).build();
            environment = e;
        }
        return e;
    }

    // ------------------------------------------------------------------ level data / services

    @Override
    public ChunkSource getChunkSource() {
        return chunkSource;
    }

    private static final class HeadlessChunkSource extends ChunkSource {
        private final HeadlessLevel level;
        private final HeadlessChunkStore store;

        HeadlessChunkSource(HeadlessLevel level, HeadlessChunkStore store) {
            this.level = level;
            this.store = store;
        }

        @Override
        public BlockGetter getLevel() {
            return level;
        }

        @Override
        public boolean hasChunk(int chunkX, int chunkZ) {
            return store.isChunkLoaded(chunkX, chunkZ);
        }

        @Override
        public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean load) {
            return level.getChunk(chunkX, chunkZ, status, load);
        }

        @Override
        public void tick(java.util.function.BooleanSupplier hasTimeLeft, boolean tickChunks) {
        }

        @Override
        public String gatherStats() {
            return "headless:" + store.chunkCount();
        }

        @Override
        public int getLoadedChunksCount() {
            return store.chunkCount();
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }
    }

    @Override
    public MinecraftServer getServer() {
        return null;
    }

    @Override
    public RandomSource getRandom() {
        return this.random;
    }

    @Override
    public long nextSubTickCount() {
        return 0L;
    }

    @Override
    public LevelData getLevelData() {
        return this.levelData;
    }

    @Override
    public TickRateManager tickRateManager() {
        return tickRateManager;
    }

    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }

    @Override
    public RecipeAccess recipeAccess() {
        return recipes;
    }

    void setRecipeAccess(RecipeAccess recipes) {
        if (recipes != null) {
            this.recipes = recipes;
        }
    }

    @Override
    public ClockManager clockManager() {
        return clockManager;
    }

    /** Syncs server world clock updates ({@code ClientboundSetTimePacket}) into this headless level. */
    public void handleSetTime(long gameTime,
                              java.util.Map<Holder<net.minecraft.world.clock.WorldClock>, net.minecraft.world.clock.ClockNetworkState> updates) {
        if (updates != null && !updates.isEmpty()) {
            clockManager.handleUpdates(gameTime, updates);
        } else {
            clockManager.tick(gameTime);
        }
    }

    @Override
    public MapItemSavedData getMapData(MapId id) {
        return null;
    }

    @Override
    public void destroyBlockProgress(int breakerId, BlockPos pos, int progress) {
    }

    @Override
    public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {
    }

    @Override
    public void playSeededSound(Entity source, double x, double y, double z, Holder<SoundEvent> sound,
                                SoundSource category, float volume, float pitch, long seed) {
    }

    @Override
    public void playSeededSound(Entity source, Entity entity, Holder<SoundEvent> sound,
                                SoundSource category, float volume, float pitch, long seed) {
    }

    @Override
    public void playSound(Entity entity, BlockPos pos, SoundEvent sound, SoundSource category,
                          float volume, float pitch) {
    }

    @Override
    public void addParticle(ParticleOptions particle, double x, double y, double z,
                            double xSpeed, double ySpeed, double zSpeed) {
    }

    @Override
    public void levelEvent(Entity source, int type, BlockPos pos, int data) {
    }

    @Override
    public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
    }

    @Override
    public void explode(Entity source, DamageSource damageSource, ExplosionDamageCalculator calculator,
                        double x, double y, double z, float radius, boolean fire,
                        ExplosionInteraction interaction, ParticleOptions smallExplosionParticles,
                        ParticleOptions largeExplosionParticles,
                        WeightedList<ExplosionParticleInfo> blockParticles, Holder<SoundEvent> explosionSound) {
    }

    @Override
    public String gatherChunkSourceStats() {
        return "headless";
    }

    @Override
    public void setRespawnData(LevelData.RespawnData data) {
        this.respawnData = data;
    }

    @Override
    public LevelData.RespawnData getRespawnData() {
        return respawnData;
    }

    @Override
    public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
        return blockTicks;
    }

    @Override
    public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.material.Fluid> getFluidTicks() {
        return fluidTicks;
    }

    @Override
    public List<? extends net.minecraft.world.entity.player.Player> players() {
        // No client player entity and no tracked players headlessly: the bot's own body is a plain Player.
        return List.of();
    }

    @Override
    public Entity getEntity(int id) {
        return entityTracker == null ? null : entityTracker.commonEntity(id);
    }

    @Override
    protected LevelEntityGetter<Entity> getEntities() {
        return entities;
    }

    @Override
    public Collection<EnderDragonPart> dragonParts() {
        HeadlessEntityTracker tracker = entityTracker;
        if (tracker == null) {
            return List.of();
        }
        java.util.ArrayList<EnderDragonPart> parts = new java.util.ArrayList<>();
        for (Entity e : tracker.commonEntities()) {
            if (e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon dragon && !dragon.isRemoved()) {
                for (EnderDragonPart part : dragon.getSubEntities()) {
                    if (part != null) {
                        parts.add(part);
                    }
                }
            }
        }
        return parts;
    }

    /** LevelData with the neutral values of a fresh survival world. */
    private static final class HeadlessLevelData implements WritableLevelData {
        private LevelData.RespawnData spawn = LevelData.RespawnData.DEFAULT;
        private long gameTime;
        /** ClientLevel.ClientLevelData's difficulty: what the server last sent (ClientboundChangeDifficultyPacket). */
        private volatile Difficulty difficulty = Difficulty.NORMAL;
        private volatile boolean difficultyLocked;

        @Override
        public LevelData.RespawnData getRespawnData() {
            return spawn;
        }

        @Override
        public long getGameTime() {
            return gameTime++;
        }

        @Override
        public boolean isHardcore() {
            return false;
        }

        @Override
        public Difficulty getDifficulty() {
            return difficulty;
        }

        @Override
        public boolean isDifficultyLocked() {
            return difficultyLocked;
        }

        @Override
        public void setSpawn(LevelData.RespawnData data) {
            this.spawn = data;
        }
    }
}
