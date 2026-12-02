package dev.observatory.server;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.InspectionLimits;
import dev.observatory.server.WorldAreaScan.LoadedTerrain;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSpawnOverride;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/** Estimates the deterministic parts of three natural-spawn paths from loaded data only. */
final class FarmSpawnScan implements WorldScan {
    static final int UNKNOWN = 0;
    static final int BLOCKED = 1;
    static final int ENVIRONMENT = 2;
    static final int CANDIDATE = 3;
    static final int SUPPRESSED = 4;
    static final int OUTSIDE_SOURCE = 5;
    static final int SKY_EXPOSED = 6;
    private static final int MAX_STRUCTURE_STARTS_PER_CHUNK = 32;
    private static final int MAX_STRUCTURE_PIECES_PER_CHUNK = 512;
    private static final int MAX_SPAWN_LIST_ENTRIES = 256;
    private static final int MAX_GUARDIAN_SKY_STEPS = 192;

    private record SpawnOverride(boolean namedSource, int listStatus, List<BoundingBox> bounds, boolean incomplete) {
        boolean covers(BlockPos pos) {
            for (BoundingBox box : bounds) {
                if (box.isInside(pos)) return true;
            }
            return false;
        }
    }

    private record SpawnSources(List<SpawnOverride> overrides, boolean truncated, boolean fortressReference) {}

    private final BlockPos origin;
    private final int radius;
    private final int width;
    private final WorldLayer layer;
    private final EntityType<?> mob;
    @Nullable private final Structure namedStructure;
    @Nullable private final Structure fortress;
    private final String restriction;
    private final List<WorldTile> tiles = new ArrayList<>();
    /** Structure sources per chunk, kept across visits; one scan reads a fixed set of chunks. */
    private final Map<Long, SpawnSources> sourceCache = new HashMap<>();
    private boolean unsupportedCells;

    FarmSpawnScan(ServerLevel level, BlockPos origin, int radius, WorldLayer layer) {
        this.origin = origin.immutable();
        this.radius = Math.clamp(radius, 0, InspectionLimits.MAX_WORLD_RADIUS);
        width = 2 * this.radius + 1;
        this.layer = layer;
        mob = switch (layer) {
            case GUARDIAN_SPAWN -> EntityType.GUARDIAN;
            case PILLAGER_SPAWN -> EntityType.PILLAGER;
            case PASSIVE_SPAWN -> EntityType.COW;
            default -> throw new IllegalArgumentException("Not a farm spawn layer");
        };
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        namedStructure = switch (layer) {
            case GUARDIAN_SPAWN -> registry.get(BuiltinStructures.OCEAN_MONUMENT);
            case PILLAGER_SPAWN -> registry.get(BuiltinStructures.PILLAGER_OUTPOST);
            default -> null;
        };
        fortress = registry.get(BuiltinStructures.FORTRESS);
        restriction = restriction(level);
    }

    @Override
    public boolean complete() { return tiles.size() == width * width; }

    @Override
    public void advance(ServerLevel level, long deadline, int maxSteps) {
        var terrain = new LoadedTerrain(level, null, 0);
        // Use the engine's block-to-biome zoom, without its unloaded terrain fallback.
        var biomes = level.getBiomeManager().withDifferentSource((x, y, z) -> loadedBiome(terrain, x, y, z));
        for (int step = 0; step < maxSteps && !complete() && System.nanoTime() < deadline; step++) {
            int index = tiles.size();
            int x = origin.getX() - radius + index % width;
            int z = origin.getZ() - radius + index / width;
            BlockPos pos = new BlockPos(x, origin.getY(), z);
            int value;
            try {
                value = classify(level, terrain, biomes, sourceCache, pos);
            } catch (RuntimeException unavailable) {
                unsupportedCells = true;
                value = UNKNOWN;
            }
            tiles.add(new WorldTile(x, pos.getY(), z, value));
        }
    }

    @Override
    public WorldOverlay snapshot() {
        String description = switch (layer) {
            case GUARDIAN_SPAWN -> "Monument spawn list, water and clearance. Uncovered water clears the sky roll 1 in 20 times.";
            case PILLAGER_SPAWN -> "Outpost spawn list, ground clearance and block light up to 8. Patrols and raids have separate rules.";
            case PASSIVE_SPAWN -> "Cow spawn list, pasture floor, clearance and raw light above 8 before darkening. Other animals can differ.";
            default -> throw new IllegalStateException("Not a farm spawn layer");
        };
        String note = description + " Estimates exclude attempts, distance, caps, entities and mod hooks."
                + (restriction.isEmpty() ? "" : " " + restriction)
                + (unsupportedCells ? " Some cells could not be checked." : "");
        return new WorldOverlay(layer, new Point(origin.getX(), origin.getY(), origin.getZ()), radius, tiles,
                complete(), InspectionLimits.text(note));
    }

    private int classify(ServerLevel level, LoadedTerrain terrain, BiomeManager biomes,
            Map<Long, SpawnSources> sourceCache, BlockPos pos) {
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        LevelChunk chunk = terrain.chunk(chunkX, chunkZ);
        if (chunk == null) return UNKNOWN;
        if (level.isOutsideBuildHeight(pos.above()) || level.isOutsideBuildHeight(pos.below())
                || !level.getWorldBorder().isWithinBounds(pos)) return BLOCKED;
        if (layer != WorldLayer.PASSIVE_SPAWN && namedStructure == null) return SUPPRESSED;
        terrain.beginSample();

        var sources = sourceCache.computeIfAbsent(ChunkPos.asLong(chunkX, chunkZ), key -> spawnSources(terrain, chunk));
        if (sources.fortressReference() && terrain.getBlockState(pos.below()).is(Blocks.NETHER_BRICKS)) {
            // The fortress brick-floor path can take precedence over the ordinary monster source list.
            return UNKNOWN;
        }
        int source = sourceAt(biomes, sources, pos);
        if (source != CANDIDATE) return source;
        boolean fits = layer == WorldLayer.GUARDIAN_SPAWN ? hasWater(terrain, pos) : hasGround(terrain, pos);
        fits = fits && terrain.noBlockCollision(null, mob.getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
        if (terrain.hasMissingData()) return UNKNOWN;
        if (!fits) return BLOCKED;
        if (!chunk.isLightCorrect()) return UNKNOWN;
        if (layer == WorldLayer.PILLAGER_SPAWN && level.getBrightness(LightLayer.BLOCK, pos) > 8) return ENVIRONMENT;
        if (layer == WorldLayer.PASSIVE_SPAWN && level.getRawBrightness(pos, 0) <= 8) return ENVIRONMENT;
        if (!restriction.isEmpty()) return SUPPRESSED;
        return layer == WorldLayer.GUARDIAN_SPAWN ? guardianSkyStatus(level, terrain, pos) : CANDIDATE;
    }

    private String restriction(ServerLevel level) {
        var placement = layer == WorldLayer.GUARDIAN_SPAWN ? SpawnPlacementTypes.IN_WATER : SpawnPlacementTypes.ON_GROUND;
        if (SpawnPlacements.getPlacementType(mob) != placement) return "Custom spawn placement is unsupported.";
        if (!level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)) return "Natural spawning is disabled.";
        if (layer != WorldLayer.PASSIVE_SPAWN && level.getDifficulty() == Difficulty.PEACEFUL) return "Peaceful disables this spawn.";
        if (layer != WorldLayer.PASSIVE_SPAWN && namedStructure == null) return "The named structure is unavailable.";
        return "";
    }

    private SpawnSources spawnSources(LoadedTerrain terrain, LevelChunk chunk) {
        List<SpawnOverride> overrides = new ArrayList<>();
        int remainingStarts = MAX_STRUCTURE_STARTS_PER_CHUNK;
        int remainingPieces = MAX_STRUCTURE_PIECES_PER_CHUNK;
        boolean truncated = false;
        var category = mob.getCategory();
        for (var reference : chunk.getAllReferences().entrySet()) {
            if (remainingStarts <= 0 || remainingPieces <= 0) {
                truncated = true;
                break;
            }
            // Count structure records as well as individual starts to bound work with custom registries.
            remainingStarts--;
            Structure structure = reference.getKey();
            StructureSpawnOverride override = structure.spawnOverrides().get(category);
            if (override == null) continue;
            List<BoundingBox> bounds = new ArrayList<>();
            boolean incomplete = false;
            var starts = reference.getValue().iterator();
            while (starts.hasNext()) {
                if (remainingStarts-- <= 0) {
                    incomplete = true;
                    break;
                }
                ChunkPos startPos = new ChunkPos(starts.nextLong());
                var startChunk = terrain.chunk(startPos.x, startPos.z);
                var start = startChunk == null ? null : startChunk.getStartForStructure(structure);
                if (start == null || !start.isValid()) {
                    incomplete = true;
                    continue;
                }
                int pieces = start.getPieces().size();
                if (pieces > remainingPieces) {
                    incomplete = true;
                    continue;
                }
                remainingPieces -= pieces;
                if (override.boundingBox() == StructureSpawnOverride.BoundingBoxType.PIECE) {
                    for (var piece : start.getPieces()) bounds.add(piece.getBoundingBox());
                } else {
                    bounds.add(start.getBoundingBox());
                }
            }
            overrides.add(new SpawnOverride(structure == namedStructure, spawnListStatus(override.spawns().unwrap()), bounds, incomplete));
        }
        boolean fortressReference = namedStructure != null && fortress != null
                && fortress.spawnOverrides().containsKey(category) && chunk.getAllReferences().containsKey(fortress);
        return new SpawnSources(overrides, truncated, fortressReference);
    }

    private int sourceAt(BiomeManager biomes, SpawnSources sources, BlockPos pos) {
        // Vanilla picks the first matching structure override before consulting biome spawns.
        for (var source : sources.overrides()) {
            if (source.covers(pos)) {
                if (namedStructure != null && !source.namedSource()) return OUTSIDE_SOURCE;
                return source.listStatus();
            }
            if (source.incomplete()) return UNKNOWN;
        }
        if (sources.truncated()) return UNKNOWN;
        if (namedStructure != null) return OUTSIDE_SOURCE;
        var biome = biomes.getBiome(pos);
        if (biome == null) return UNKNOWN;
        return spawnListStatus(biome.value().getMobSettings().getMobs(mob.getCategory()).unwrap());
    }

    private int spawnListStatus(List<MobSpawnSettings.SpawnerData> entries) {
        int inspected = 0;
        for (var entry : entries) {
            if (inspected++ >= MAX_SPAWN_LIST_ENTRIES) return UNKNOWN;
            if (entry.type == mob) return CANDIDATE;
        }
        return ENVIRONMENT;
    }

    @Nullable
    private static Holder<Biome> loadedBiome(LoadedTerrain terrain, int x, int y, int z) {
        var chunk = terrain.chunk(QuartPos.toSection(x), QuartPos.toSection(z));
        return chunk == null ? null : chunk.getNoiseBiome(x, y, z);
    }

    private static boolean hasWater(LoadedTerrain terrain, BlockPos pos) {
        return terrain.getFluidState(pos).is(FluidTags.WATER) && terrain.getFluidState(pos.below()).is(FluidTags.WATER)
                && !terrain.getBlockState(pos.above()).isRedstoneConductor(terrain, pos.above());
    }

    private boolean hasGround(LoadedTerrain terrain, BlockPos pos) {
        BlockPos floor = pos.below();
        var support = terrain.getBlockState(floor);
        return (layer != WorldLayer.PASSIVE_SPAWN || support.is(BlockTags.ANIMALS_SPAWNABLE_ON))
                && support.isValidSpawn(terrain, floor, mob) && isEmpty(terrain, pos) && isEmpty(terrain, pos.above());
    }

    private boolean isEmpty(LoadedTerrain terrain, BlockPos pos) {
        var state = terrain.getBlockState(pos);
        return NaturalSpawner.isValidEmptySpawnBlock(terrain, pos, state, state.getFluidState(), mob);
    }

    @SuppressWarnings("deprecation") // Match LevelReader.canSeeSkyFromBelowWater's sea-level reference.
    private static int guardianSkyStatus(ServerLevel level, LoadedTerrain terrain, BlockPos pos) {
        int top = Math.max(pos.getY(), level.getSeaLevel());
        if (level.isOutsideBuildHeight(pos.atY(top))) return UNKNOWN;
        if (level.getBrightness(LightLayer.SKY, pos.atY(top)) < level.getMaxLightLevel()) return CANDIDATE;
        if (top - pos.getY() > MAX_GUARDIAN_SKY_STEPS) return UNKNOWN;
        for (int y = top - 1; y > pos.getY(); y--) {
            BlockPos above = pos.atY(y);
            var state = terrain.getBlockState(above);
            if (state.getLightBlock(terrain, above) > 0 && !state.liquid()) {
                return terrain.hasMissingData() ? UNKNOWN : CANDIDATE;
            }
        }
        return terrain.hasMissingData() ? UNKNOWN : SKY_EXPOSED;
    }
}
