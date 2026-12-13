package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.CaveSpider;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.SpawnData;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Read-only view of an ordinary block spawner and representative positions at one height: the
 * spawner the viewer chose, or without a choice the nearest loaded one.
 */
final class SpawnerAreaScan implements WorldScan {
    static final int UNKNOWN = 0;
    static final int BLOCK_COLLISION = 1;
    static final int RULE_BLOCKED = 2;
    static final int CANDIDATE = 3;
    static final int OUTSIDE_ATTEMPTS = 4;
    static final int ENTITY_COLLISION = 5;
    static final int LIQUID_OBSTRUCTION = 6;

    private static final int MAX_BLOCK_ENTITIES_PER_CHUNK = SpawnerRows.MAX_BLOCK_ENTITIES_PER_CHUNK;
    private static final int MAX_ENTITY_SAMPLE = 256;
    private static final Map<EntityType<?>, Class<? extends Entity>> STANDARD_MOBS = Map.of(
            EntityType.ZOMBIE, Zombie.class, EntityType.SKELETON, Skeleton.class, EntityType.SPIDER, Spider.class,
            EntityType.CAVE_SPIDER, CaveSpider.class, EntityType.BLAZE, Blaze.class);

    private final BlockPos viewer;
    private final int viewerRadius;
    private final double viewerRadiusSquared;
    private final int firstChunkX;
    private final int firstChunkZ;
    private final int chunkColumns;
    private final int chunkCount;
    private final int yOffset;
    /** The spawner the viewer chose, or null to take the nearest. */
    @Nullable private final WorldTarget target;
    private final List<WorldTile> tiles = new ArrayList<>();
    private int nextChunk;
    private boolean partial;
    private boolean initialized;
    private double nearestDistanceSquared = Double.POSITIVE_INFINITY;
    @Nullable private BlockPos nearest;
    private BlockPos origin;
    private int radius;
    private int tileCount;
    private String note = "Looking for loaded monster spawners nearby.";
    @Nullable private SpawnerView view;
    @Nullable private BlockBounds attemptBounds;
    @Nullable private EntityType<?> entityType;
    @Nullable private SpawnData.CustomSpawnRules rules;
    private boolean standardMob;
    private boolean unsupportedCells;
    private boolean colliderSampleComplete;
    private List<AABB> colliderBounds = List.of();

    SpawnerAreaScan(ServerLevel level, BlockPos playerFeet, int radius, int yOffset) {
        this(level, playerFeet, radius, yOffset, null);
    }

    SpawnerAreaScan(ServerLevel level, BlockPos playerFeet, int radius, int yOffset, @Nullable WorldTarget target) {
        this.target = target;
        viewer = playerFeet.immutable();
        origin = viewer;
        viewerRadius = Math.clamp(radius, 0, InspectionLimits.MAX_RADIUS);
        viewerRadiusSquared = (double) viewerRadius * viewerRadius;
        firstChunkX = (viewer.getX() - viewerRadius) >> 4;
        firstChunkZ = (viewer.getZ() - viewerRadius) >> 4;
        chunkColumns = ((viewer.getX() + viewerRadius) >> 4) - firstChunkX + 1;
        int chunkRows = ((viewer.getZ() + viewerRadius) >> 4) - firstChunkZ + 1;
        chunkCount = chunkColumns * chunkRows;
        this.yOffset = Math.clamp(yOffset, -InspectionLimits.MAX_WORLD_OFFSET, InspectionLimits.MAX_WORLD_OFFSET);
        // A chosen spawner is checked where it is; nothing else is searched for.
        if (target != null) nextChunk = chunkCount;
    }

    @Override public boolean complete() { return initialized && tiles.size() == tileCount; }

    @Override public void advance(ServerLevel level, long deadline, int maxSteps) {
        var terrain = new WorldAreaScan.LoadedTerrain(level, viewer, viewerRadiusSquared);
        for (int step = 0; step < maxSteps && !complete() && System.nanoTime() < deadline; step++) {
            if (nextChunk < chunkCount) findInNextChunk(terrain);
            else if (!initialized) inspectSpawner(level, terrain);
            else sampleNextCell(level, terrain);
        }
    }

    private void findInNextChunk(WorldAreaScan.LoadedTerrain terrain) {
        int x = firstChunkX + nextChunk % chunkColumns;
        int z = firstChunkZ + nextChunk / chunkColumns;
        nextChunk++;
        var chunk = terrain.chunk(x, z);
        if (chunk == null) {
            partial = true;
            return;
        }
        int inspected = 0;
        for (var entry : chunk.getBlockEntities().entrySet()) {
            if (inspected++ >= MAX_BLOCK_ENTITIES_PER_CHUNK) {
                partial = true;
                return;
            }
            BlockPos pos = entry.getKey();
            if (entry.getValue().getClass() != SpawnerBlockEntity.class || entry.getValue().isRemoved()) continue;
            double distanceSquared = viewer.distSqr(pos);
            if (distanceSquared > viewerRadiusSquared || distanceSquared > nearestDistanceSquared
                    || (distanceSquared == nearestDistanceSquared && pos.compareTo(nearest) >= 0)
                    || !chunk.getBlockState(pos).is(Blocks.SPAWNER)) continue;
            nearest = pos.immutable();
            nearestDistanceSquared = distanceSquared;
        }
    }

    private void inspectSpawner(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        initialized = true;
        if (target != null) {
            String problem = targetProblem(level, terrain);
            if (problem != null) {
                note = problem;
                return;
            }
            nearest = new BlockPos(target.x(), target.y(), target.z());
        }
        var blockEntity = nearest == null ? null : terrain.getBlockEntity(nearest);
        if (!(blockEntity instanceof SpawnerBlockEntity block) || block.isRemoved() || !terrain.getBlockState(nearest).is(Blocks.SPAWNER)) {
            note = "No loaded ordinary monster spawner found within " + viewerRadius + " blocks.";
            return;
        }
        var spawner = block.getSpawner();
        var data = spawner.nextSpawnData;
        var entityTag = data == null ? null : data.getEntityToSpawn();
        String id = entityTag == null ? "" : entityTag.getString("id");
        ResourceLocation key = ResourceLocation.tryParse(id);
        entityType = id.isEmpty() || key == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(key).orElse(null);
        standardMob = entityType != null && STANDARD_MOBS.containsKey(entityType) && entityTag.size() == 1;
        rules = data == null ? null : data.getCustomSpawnRules().orElse(null);
        boolean customPosition = entityTag != null && !entityTag.getList("Pos", Tag.TAG_DOUBLE).isEmpty();
        double x = nearest.getX() + 0.5;
        double y = nearest.getY() + 0.5;
        double z = nearest.getZ() + 0.5;
        int attempts = Math.max(0, spawner.spawnRange);
        int activeRange = spawner.requiredPlayerRange;
        boolean active = level.hasNearbyAlivePlayer(x, y, z, activeRange);
        int nearby = standardMob && spawner.spawnRange >= 0 ? nearbyCount(level, terrain, attempts) : -1;
        view = new SpawnerView(new Point(x, y, z), InspectionLimits.text(id), Math.max(-1, spawner.spawnDelay),
                Math.max(0, spawner.minSpawnDelay), Math.max(0, spawner.maxSpawnDelay), Math.max(0, spawner.spawnCount),
                attempts, Math.max(0, activeRange), nearby, Math.max(0, spawner.maxNearbyEntities), active,
                customPosition, rules != null);
        origin = nearest.atY(Math.clamp(nearest.getY() + yOffset, level.getMinBuildHeight(), level.getMaxBuildHeight() - 1));
        if (customPosition || spawner.spawnRange < 0) {
            note = "This spawner has custom attempt positions or an unsupported spawn range. Its placement map is unavailable.";
            return;
        }
        radius = Math.min(attempts, InspectionLimits.MAX_WORLD_RADIUS);
        int width = radius * 2 + 1;
        tileCount = width * width;
        attemptBounds = new BlockBounds(nearest.getX() - attempts, nearest.getY() - 1, nearest.getZ() - attempts,
                nearest.getX() + attempts, nearest.getY() + 1, nearest.getZ() + attempts);
        note = attempts > radius ? "Showing the central part of this spawner's configured range. " : "";
        if (spawner.spawnDelay < -1 || spawner.minSpawnDelay < 0 || spawner.maxSpawnDelay < 0
                || spawner.spawnCount < 0 || activeRange < 0 || spawner.maxNearbyEntities < 0) {
            note += "Invalid custom parameters are shown at safe display limits. ";
        }
        if (entityType == null) note += "The next spawn entry has no known entity type.";
        else if (!standardMob && rules == null) note += "Center samples show known collisions. This entity or its custom data needs additional spawn checks.";
        else note += "Center samples estimate local placement. Random positions, actual spawn checks and mod rules can change the result.";
        if (entityType != null && Math.abs(origin.getY() - nearest.getY()) <= 1) captureColliders(level);
    }

    /** Null when the chosen block may be checked; otherwise why not. Never falls back to another spawner. */
    @Nullable
    private String targetProblem(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        if (!level.dimension().location().toString().equals(target.dimension())) {
            return "The chosen spawner is in another dimension. Pick a spawner here.";
        }
        var pos = new BlockPos(target.x(), target.y(), target.z());
        String at = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        if (viewer.distSqr(pos) > viewerRadiusSquared) {
            return "The chosen spawner at " + at + " is outside the " + viewerRadius
                    + "-block inspection radius. Move closer or raise the radius.";
        }
        var chunk = level.isOutsideBuildHeight(pos) ? null : terrain.chunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return "The chosen spawner at " + at + " is not in a loaded chunk.";
        if (!SpawnerRows.ordinary(chunk, pos, chunk.getBlockEntities().get(pos))) {
            return "No ordinary monster spawner at " + at + ". It was removed or replaced, or is a kind this check "
                    + "doesn't cover.";
        }
        return null;
    }

    private int nearbyCount(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, int range) {
        AABB area = new AABB(nearest).inflate(range);
        if (!withinViewer(area) || !loaded(terrain, area)) return -1;
        var matches = new ArrayList<Entity>();
        EntityTypeTest<Entity, ? extends Entity> type = EntityTypeTest.forExactClass(STANDARD_MOBS.get(entityType));
        level.getEntities(type, area, EntitySelector.NO_SPECTATORS, matches, MAX_ENTITY_SAMPLE);
        return matches.size() < MAX_ENTITY_SAMPLE ? matches.size() : -1;
    }

    private void captureColliders(ServerLevel level) {
        var area = new AABB(origin).inflate(radius + 1.0, 0, radius + 1.0).expandTowards(0, 4, 0);
        // Oversized custom entities cannot be classified from this bounded sample.
        if (entityType.getWidth() > 2 || entityType.getHeight() > 4) return;
        var entities = new ArrayList<Entity>();
        level.getEntities(EntityTypeTest.forClass(Entity.class), area, EntitySelector.CAN_BE_COLLIDED_WITH,
                entities, MAX_ENTITY_SAMPLE);
        colliderSampleComplete = entities.size() < MAX_ENTITY_SAMPLE;
        colliderBounds = entities.stream().map(Entity::getBoundingBox).toList();
    }

    private boolean withinViewer(AABB area) {
        double x = Math.max(Math.abs(area.minX - viewer.getX()), Math.abs(area.maxX - viewer.getX()));
        double y = Math.max(Math.abs(area.minY - viewer.getY()), Math.abs(area.maxY - viewer.getY()));
        double z = Math.max(Math.abs(area.minZ - viewer.getZ()), Math.abs(area.maxZ - viewer.getZ()));
        return x * x + y * y + z * z <= viewerRadiusSquared;
    }

    private static boolean loaded(WorldAreaScan.LoadedTerrain terrain, AABB area) {
        for (int x = Mth.floor(area.minX) >> 4; x <= Mth.floor(area.maxX) >> 4; x++) {
            for (int z = Mth.floor(area.minZ) >> 4; z <= Mth.floor(area.maxZ) >> 4; z++) {
                if (terrain.chunk(x, z) == null) return false;
            }
        }
        return true;
    }

    private void sampleNextCell(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        int width = radius * 2 + 1;
        int x = origin.getX() - radius + tiles.size() % width;
        int z = origin.getZ() - radius + tiles.size() / width;
        BlockPos sample = new BlockPos(x, origin.getY(), z);
        int value;
        try {
            value = sampleCell(level, terrain, sample);
        } catch (RuntimeException exception) {
            // Some modded block collision shapes depend on a live Level. Their positions stay unknown.
            unsupportedCells = true;
            value = UNKNOWN;
        }
        tiles.add(new WorldTile(x, origin.getY(), z, value));
    }

    private int sampleCell(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, BlockPos sample) {
        if (Math.abs(sample.getY() - nearest.getY()) > 1) return OUTSIDE_ATTEMPTS;
        if (entityType == null) return UNKNOWN;
        int attempts = view.spawnRange();
        double x = sampleCoordinate(sample.getX(), nearest.getX(), attempts);
        double z = sampleCoordinate(sample.getZ(), nearest.getZ(), attempts);
        AABB body = entityType.getSpawnAABB(x, sample.getY(), z);
        AABB collisionRegion = body.inflate(1.01);
        if (body.getXsize() > 4 || body.getYsize() > 8 || body.getZsize() > 4
                || !withinViewer(collisionRegion) || !loaded(terrain, collisionRegion)) return UNKNOWN;
        terrain.beginSample();
        boolean collision = !terrain.noBlockCollision(null, body);
        if (terrain.hasMissingData()) return UNKNOWN;
        if (collision) return BLOCK_COLLISION;
        if (colliderBounds.stream().anyMatch(other -> other.intersects(body.inflate(1.0E-7)))) return ENTITY_COLLISION;
        if ((standardMob || rules != null) && !entityType.getCategory().isFriendly()
                && level.getDifficulty() == Difficulty.PEACEFUL) return RULE_BLOCKED;
        int light = checkLight(level, terrain, sample);
        if (light != CANDIDATE) return light;
        if (standardMob && containsLiquid(terrain, entityType.getDimensions().makeBoundingBox(x, sample.getY(), z))) {
            return LIQUID_OBSTRUCTION;
        }
        return colliderSampleComplete && !terrain.hasMissingData() ? CANDIDATE : UNKNOWN;
    }

    private static double sampleCoordinate(int cell, int center, int range) {
        // Edge cells have only half a block in the random range; pick that half's midpoint.
        if (range > 0 && cell - center == range) return cell + 0.25;
        if (range > 0 && cell - center == -range) return cell + 0.75;
        return cell + 0.5;
    }

    private int checkLight(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, BlockPos sample) {
        if (rules == null && !standardMob) return UNKNOWN;
        if (rules == null && entityType == EntityType.BLAZE) return CANDIDATE;
        var chunk = terrain.chunk(sample.getX() >> 4, sample.getZ() >> 4);
        if (chunk == null || !chunk.isLightCorrect()) return UNKNOWN;
        if (rules != null) return rules.isValidPosition(sample, level) ? CANDIDATE : RULE_BLOCKED;
        var dimension = level.dimensionType();
        int blockLight = level.getBrightness(LightLayer.BLOCK, sample);
        int rawLight = level.getLightEngine().getRawBrightness(sample, level.isThundering() ? 10 : level.getSkyDarken());
        return (blockLight > dimension.monsterSpawnBlockLightLimit()
                || rawLight > dimension.monsterSpawnLightTest().getMaxValue()) ? RULE_BLOCKED : CANDIDATE;
    }

    private static boolean containsLiquid(WorldAreaScan.LoadedTerrain terrain, AABB area) {
        for (BlockPos pos : BlockPos.betweenClosed(Mth.floor(area.minX), Mth.floor(area.minY), Mth.floor(area.minZ),
                Mth.ceil(area.maxX) - 1, Mth.ceil(area.maxY) - 1, Mth.ceil(area.maxZ) - 1)) {
            if (!terrain.getFluidState(pos).isEmpty()) return true;
        }
        return false;
    }

    @Override public WorldOverlay snapshot() {
        String summary = note + (partial ? " Search coverage is partial." : "")
                + (unsupportedCells ? " Some modded collision checks were unavailable." : "");
        return new WorldOverlay(WorldLayer.SPAWNER, new Point(origin.getX(), origin.getY(), origin.getZ()), radius,
                tiles, complete(), InspectionLimits.text(summary)).withAttemptBounds(attemptBounds).withSpawner(view);
    }
}
