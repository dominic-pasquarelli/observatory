package dev.observatory.server;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.SpawnUtil;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Tick-budgeted sampling of a loaded horizontal world slice. */
final class WorldAreaScan implements WorldScan {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldAreaScan.class);
    static final int SPAWN_UNKNOWN = 0;
    static final int SPAWN_BLOCKED = 1;
    static final int SPAWN_LIT = 2;
    static final int SPAWN_CANDIDATE = 3;
    static final int SPAWN_SUPPRESSED = 4;
    static final int LIGHT_UNKNOWN = 16;
    static final int CHUNK_UNAVAILABLE = 0;
    static final int CHUNK_LOADED = 1;
    static final int CHUNK_BLOCK_TICKING = 2;
    static final int CHUNK_ENTITY_TICKING = 3;
    static final int SLIME_UNAVAILABLE = 0;
    static final int SLIME_ORDINARY = 1;
    static final int SLIME_CHUNK = 2;
    static final int GOLEM_UNKNOWN = 0;
    static final int GOLEM_NO_SURFACE = 1;
    static final int GOLEM_HIGHER_SURFACE = 2;
    static final int GOLEM_BLOCKED = 3;
    static final int GOLEM_CANDIDATE = 4;

    private final BlockPos origin;
    private final int radius;
    private final WorldLayer layer;
    private final int coordinateShift;
    private final int startX;
    private final int startZ;
    private final int columns;
    private final int sampleCount;
    private final int golemAnchorY;
    private final BlockPos viewer;
    private final double viewerRadiusSquared;
    private final String layerNote;
    private final String spawnRestriction;
    private final List<WorldTile> tiles = new ArrayList<>();
    private boolean unsupportedCells;

    WorldAreaScan(ServerLevel level, BlockPos origin, int radius, WorldLayer layer) {
        this(level, origin, radius, layer, origin.getY(), origin, radius);
    }

    WorldAreaScan(ServerLevel level, BlockPos origin, int radius, WorldLayer layer, int golemAnchorY,
            BlockPos viewer, int viewerRadius) {
        this.origin = origin.immutable();
        int maximum = layer == WorldLayer.GOLEM_SPAWN ? InspectionLimits.GOLEM_RADIUS : InspectionLimits.MAX_WORLD_RADIUS;
        this.radius = Math.clamp(radius, 0, maximum);
        this.layer = layer;
        this.golemAnchorY = golemAnchorY;
        this.viewer = viewer.immutable();
        viewerRadiusSquared = (double) viewerRadius * viewerRadius;
        coordinateShift = layer.chunkTiles() ? 4 : 0;
        startX = (origin.getX() - this.radius) >> coordinateShift;
        startZ = (origin.getZ() - this.radius) >> coordinateShift;
        columns = ((origin.getX() + this.radius) >> coordinateShift) - startX + 1;
        int rows = ((origin.getZ() + this.radius) >> coordinateShift) - startZ + 1;
        sampleCount = layer == WorldLayer.NONE || layer == WorldLayer.STRUCTURES || layer.farmTiles() ? 0 : columns * rows;
        spawnRestriction = layer == WorldLayer.HOSTILE_SPAWN ? spawnRestriction(level) : "";
        layerNote = describeLayer(level).stripTrailing();
    }

    @Override public boolean complete() { return tiles.size() == sampleCount; }

    @Override public void advance(ServerLevel level, long deadline, int maxSteps) {
        LoadedTerrain terrain = new LoadedTerrain(level, layer == WorldLayer.GOLEM_SPAWN ? viewer : null, viewerRadiusSquared);
        for (int step = 0; step < maxSteps && !complete() && System.nanoTime() < deadline; step++) {
            int index = tiles.size();
            int x = startX + index % columns;
            int z = startZ + index / columns;
            BlockPos pos = new BlockPos(x << coordinateShift, origin.getY(), z << coordinateShift);
            int value;
            try {
                value = sampleTile(terrain, pos);
            } catch (RuntimeException exception) {
                // A custom block can require a live Level in its placement or collision hook.
                if (!unsupportedCells) LOGGER.debug("Unable to sample world overlay at {}", pos, exception);
                unsupportedCells = true;
                value = switch (layer) {
                    case BLOCK_LIGHT, SKY_LIGHT -> LIGHT_UNKNOWN;
                    case HOSTILE_SPAWN -> SPAWN_UNKNOWN;
                    case CHUNKS -> CHUNK_UNAVAILABLE;
                    case SLIME_CHUNKS -> SLIME_UNAVAILABLE;
                    case GOLEM_SPAWN -> GOLEM_UNKNOWN;
                    case NONE, STRUCTURES, GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN, SPAWNER -> throw exception;
                };
            }
            tiles.add(new WorldTile(pos.getX(), pos.getY(), pos.getZ(), value));
        }
    }

    @Override public WorldOverlay snapshot() {
        String note = unsupportedCells ? layerNote + " Some cells could not be sampled safely." : layerNote;
        return new WorldOverlay(layer, new Point(origin.getX(), origin.getY(), origin.getZ()),
                radius, tiles, complete(), InspectionLimits.text(note));
    }

    private String describeLayer(ServerLevel level) {
        return switch (layer) {
            case HOSTILE_SPAWN -> "Zombie-sized ground and current lighting estimate. Biome, species, cap, "
                    + "player distance, random rolls, and mod spawn rules vary. " + spawnRestriction;
            case BLOCK_LIGHT -> "Block light at this Y level. Unavailable cells have no reliable loaded light data.";
            case SKY_LIGHT -> level.dimensionType().hasSkyLight()
                    ? "Stored sky light at this Y level before time and weather darkening."
                    : "This dimension has no sky light. Loaded cells report zero.";
            case CHUNKS -> "Current server chunk status. Each tile covers one 16 × 16 chunk.";
            case SLIME_CHUNKS -> describeSlimeChunks(level);
            case GOLEM_SPAWN -> "Vanilla golem attempts search columns from +6 to -6 Y around the villager. "
                    + "This slice estimates the first floor and its clearance. Group eligibility, nearby entities, random attempts and mod hooks can affect spawning.";
            case NONE, STRUCTURES, GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN, SPAWNER -> "";
        };
    }

    private int sampleTile(LoadedTerrain terrain, BlockPos pos) {
        LevelChunk chunk = terrain.chunk(pos.getX() >> 4, pos.getZ() >> 4);
        return switch (layer) {
            case HOSTILE_SPAWN -> hostileSpawn(terrain, chunk, pos);
            case BLOCK_LIGHT -> light(terrain.level, chunk, pos, LightLayer.BLOCK);
            case SKY_LIGHT -> light(terrain.level, chunk, pos, LightLayer.SKY);
            case CHUNKS -> chunk == null ? CHUNK_UNAVAILABLE : chunkStatus(terrain.level, pos);
            case SLIME_CHUNKS -> chunk == null ? SLIME_UNAVAILABLE : slimeChunk(terrain.level, chunk.getPos());
            case GOLEM_SPAWN -> chunk == null ? GOLEM_UNKNOWN : golemSpawn(terrain, pos);
            case NONE, STRUCTURES, GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN, SPAWNER ->
                    throw new IllegalStateException("No raster layer to sample");
        };
    }

    private static String spawnRestriction(ServerLevel level) {
        if (level.getDifficulty() == Difficulty.PEACEFUL) return "Peaceful difficulty disables hostile spawning.";
        if (!level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)) {
            return "Natural spawning is disabled by doMobSpawning.";
        }
        if (SpawnPlacements.getPlacementType(EntityType.ZOMBIE) != SpawnPlacementTypes.ON_GROUND) {
            return "The zombie uses a custom spawn placement.";
        }
        return "";
    }

    private static int chunkStatus(ServerLevel level, BlockPos pos) {
        if (level.isPositionEntityTicking(pos)) return CHUNK_ENTITY_TICKING;
        if (level.getChunkSource().isPositionTicking(ChunkPos.asLong(pos))) return CHUNK_BLOCK_TICKING;
        return CHUNK_LOADED;
    }

    private static int light(ServerLevel level, @Nullable LevelChunk chunk, BlockPos pos, LightLayer layer) {
        if (chunk == null || !chunk.isLightCorrect() || level.isOutsideBuildHeight(pos)) return LIGHT_UNKNOWN;
        return level.getBrightness(layer, pos);
    }

    private static int slimeChunk(ServerLevel level, ChunkPos pos) {
        if (!Level.OVERWORLD.equals(level.dimension())) return SLIME_UNAVAILABLE;
        return WorldgenRandom.seedSlimeChunk(pos.x, pos.z, level.getSeed(), 987234911L).nextInt(10) == 0
                ? SLIME_CHUNK : SLIME_ORDINARY;
    }

    private static String describeSlimeChunks(ServerLevel level) {
        if (!Level.OVERWORLD.equals(level.dimension())) return "Slime chunk estimates are available in the Overworld.";
        String description = "Vanilla underground slime chunk rule applies below Y 40. "
                + "Terrain, mob caps and mod rules can affect spawning. Swamp spawning uses separate rules.";
        if (level.getDifficulty() == Difficulty.PEACEFUL) return description + " Peaceful disables hostile spawning.";
        if (!level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)) {
            return description + " Natural spawning is disabled by doMobSpawning.";
        }
        return description;
    }

    @SuppressWarnings("deprecation") // This is the strategy used by Villager.spawnGolemIfNeeded in the target version.
    private int golemSpawn(LoadedTerrain terrain, BlockPos slice) {
        int top = golemAnchorY + InspectionLimits.GOLEM_VERTICAL_RANGE;
        int bottom = golemAnchorY - InspectionLimits.GOLEM_VERTICAL_RANGE;
        if (slice.getY() > top || slice.getY() < bottom || terrain.isOutsideBuildHeight(slice)) return GOLEM_UNKNOWN;
        if (!terrain.getWorldBorder().isWithinBounds(slice)) return GOLEM_NO_SURFACE;

        terrain.missing = false;
        BlockPos.MutableBlockPos feet = slice.mutable().setY(top);
        BlockState space = terrain.getBlockState(feet);
        // Vanilla stops at the first suitable floor even if its later obstruction check fails.
        while (feet.getY() >= slice.getY()) {
            BlockPos floor = feet.below();
            BlockState support = terrain.getBlockState(floor);
            if (terrain.missing) return GOLEM_UNKNOWN;
            if (SpawnUtil.Strategy.LEGACY_IRON_GOLEM.canSpawnOn(terrain.level, floor, support, feet, space)) {
                if (feet.getY() != slice.getY()) return GOLEM_HIGHER_SURFACE;
                boolean clear = golemClearance(terrain, floor, support, slice, space);
                if (terrain.missing) return GOLEM_UNKNOWN;
                return clear ? GOLEM_CANDIDATE : GOLEM_BLOCKED;
            }
            space = support;
            feet.move(Direction.DOWN);
        }
        return GOLEM_NO_SURFACE;
    }

    private static boolean golemClearance(LoadedTerrain terrain, BlockPos floor, BlockState support,
            BlockPos feet, BlockState space) {
        if (!Block.isFaceFull(support.getCollisionShape(terrain, floor), Direction.UP)) return false;
        for (int offset = 1; offset <= 2; offset++) {
            BlockPos head = feet.above(offset);
            BlockState state = terrain.getBlockState(head);
            if (!NaturalSpawner.isValidEmptySpawnBlock(terrain, head, state, state.getFluidState(), EntityType.IRON_GOLEM)) {
                return false;
            }
        }
        // The summoned golem's feet may be in liquid. The head checks still use the real fluid states.
        return NaturalSpawner.isValidEmptySpawnBlock(terrain, feet, space, Fluids.EMPTY.defaultFluidState(), EntityType.IRON_GOLEM);
    }

    private int hostileSpawn(LoadedTerrain terrain, @Nullable LevelChunk chunk, BlockPos pos) {
        if (chunk == null) return SPAWN_UNKNOWN;
        BlockPos floor = pos.below();
        BlockPos head = pos.above();
        if (terrain.isOutsideBuildHeight(floor) || terrain.isOutsideBuildHeight(head)
                || !terrain.getWorldBorder().isWithinBounds(pos)) return SPAWN_BLOCKED;

        // Use the ON_GROUND block checks with a loaded-only view. Also check
        // the body volume, because a partial block can pass the empty-block test.
        terrain.missing = false;
        boolean blocked = !terrain.getBlockState(floor).isValidSpawn(terrain, floor, EntityType.ZOMBIE)
                || !validEmptyBlock(terrain, pos) || !validEmptyBlock(terrain, head)
                || !terrain.noBlockCollision(null, EntityType.ZOMBIE.getSpawnAABB(
                        pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
        if (terrain.missing) return SPAWN_UNKNOWN;
        if (blocked) return SPAWN_BLOCKED;

        ServerLevel level = terrain.level;
        int blockLight = light(level, chunk, pos, LightLayer.BLOCK);
        if (blockLight == LIGHT_UNKNOWN) return SPAWN_UNKNOWN;
        var dimension = level.dimensionType();
        // Vanilla's sky-light roll always has a possible passing result. The
        // dimension's maximum roll tells us when raw light makes spawning impossible.
        int rawLight = level.getLightEngine().getRawBrightness(pos, level.isThundering() ? 10 : level.getSkyDarken());
        if (blockLight > dimension.monsterSpawnBlockLightLimit()
                || rawLight > dimension.monsterSpawnLightTest().getMaxValue()) return SPAWN_LIT;
        return spawnRestriction.isEmpty() ? SPAWN_CANDIDATE : SPAWN_SUPPRESSED;
    }

    private static boolean validEmptyBlock(LoadedTerrain terrain, BlockPos pos) {
        BlockState state = terrain.getBlockState(pos);
        return NaturalSpawner.isValidEmptySpawnBlock(terrain, pos, state, state.getFluidState(), EntityType.ZOMBIE);
    }

    static final class LoadedTerrain implements CollisionGetter {
        private final ServerLevel level;
        @Nullable private final BlockPos viewer;
        private final double viewerRadiusSquared;
        // Scans read neighboring blocks in the same chunk, so remember the last lookup.
        private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<LevelChunk> chunks =
                new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        private long lastKey;
        private boolean hasLast;
        @Nullable private LevelChunk lastChunk;
        private boolean missing;

        LoadedTerrain(ServerLevel level, @Nullable BlockPos viewer, double viewerRadiusSquared) {
            this.level = level;
            this.viewer = viewer;
            this.viewerRadiusSquared = viewerRadiusSquared;
        }

        @Nullable
        LevelChunk chunk(int x, int z) {
            long key = ChunkPos.asLong(x, z);
            if (hasLast && key == lastKey) return lastChunk;
            LevelChunk chunk;
            if (chunks.containsKey(key)) {
                chunk = chunks.get(key);
            } else {
                chunk = level.getChunkSource().getChunkNow(x, z);
                chunks.put(key, chunk);
            }
            lastKey = key;
            lastChunk = chunk;
            hasLast = true;
            return chunk;
        }

        void beginSample() { missing = false; }
        boolean hasMissingData() { return missing; }

        @Override public WorldBorder getWorldBorder() { return level.getWorldBorder(); }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
        @Override public int getHeight() { return level.getHeight(); }

        @Nullable
        @Override
        public LevelChunk getChunkForCollisions(int x, int z) {
            LevelChunk chunk = chunk(x, z);
            if (chunk == null) missing = true;
            return chunk;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if (isOutsideBuildHeight(pos)) return Blocks.VOID_AIR.defaultBlockState();
            if (!mayRead(pos)) return Blocks.VOID_AIR.defaultBlockState();
            LevelChunk chunk = getChunkForCollisions(pos.getX() >> 4, pos.getZ() >> 4);
            return chunk == null ? Blocks.VOID_AIR.defaultBlockState() : chunk.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        @Nullable
        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            if (!mayRead(pos)) return null;
            LevelChunk chunk = getChunkForCollisions(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) return null;
            // Reading the map avoids promoting or creating a pending block entity.
            BlockEntity blockEntity = chunk.getBlockEntities().get(pos);
            if (blockEntity == null && chunk.getBlockState(pos).hasBlockEntity()) missing = true;
            return blockEntity;
        }

        private boolean mayRead(BlockPos pos) {
            if (viewer == null || pos.distSqr(viewer) <= viewerRadiusSquared) return true;
            missing = true;
            return false;
        }

        @Override
        public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) { return List.of(); }
    }
}
