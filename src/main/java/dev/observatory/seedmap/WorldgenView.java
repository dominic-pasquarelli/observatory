package dev.observatory.seedmap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/**
 * The worldgen objects one dimension generates new chunks with, captured on the server thread.
 *
 * <p>The generator, biome source, random state, structure state and template manager are the same objects Minecraft's
 * own chunk-generation workers call off the server thread; this view holds no level, chunk or entity. The level's
 * height range is copied into an immutable accessor. The world spawn and the structure setting are plain values
 * refreshed on later ticks. See ADR 0023.
 */
record WorldgenView(String dimension, long seed, ChunkGenerator generator, BiomeSource biomeSource,
        RandomState randomState, ChunkGeneratorStructureState structureState, RegistryAccess registries,
        StructureTemplateManager templates, LevelHeightAccessor height, int seaLevel, boolean structuresEnabled,
        BlockPos spawn, boolean overworld) {

    /** Runs on the server thread only. */
    static WorldgenView capture(ServerLevel level) {
        var chunks = level.getChunkSource();
        var generator = chunks.getGenerator();
        boolean overworld = Level.OVERWORLD.equals(level.dimension());
        return new WorldgenView(level.dimension().location().toString(), level.getSeed(), generator,
                generator.getBiomeSource(), chunks.randomState(), chunks.getGeneratorState(), level.registryAccess(),
                level.getServer().getStructureManager(),
                LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()), level.getSeaLevel(),
                level.getServer().getWorldData().worldGenOptions().generateStructures(),
                overworld ? level.getSharedSpawnPos().immutable() : null, overworld);
    }

    /** Whether {@code other} describes the same worldgen, ignoring the refreshable spawn and structure setting. */
    boolean sameWorldgen(WorldgenView other) {
        return other != null && seed == other.seed && generator == other.generator && biomeSource == other.biomeSource
                && randomState == other.randomState && structureState == other.structureState;
    }

    int minY() { return height.getMinBuildHeight(); }

    int maxY() { return height.getMaxBuildHeight() - 1; }
}
