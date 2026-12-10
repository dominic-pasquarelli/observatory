package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/**
 * Compares what loaded chunks store with what the current worldgen would generate there. Runs off the server thread
 * on immutable {@link DriftProbe} reads.
 *
 * <p>Biomes compare exactly: chunk generation stores the biome source's answer for each 4 × 4 × 4 quart, so a chunk
 * made by the current worldgen stores the same biome at the same quart. Where two biomes tie exactly, the answer
 * depends on the quart asked before it ({@link FillOrder}), so a sample that differs is asked again after the quarts
 * generation filled just before it, and differs only if that answer differs too. Structures compare by start chunk: a set
 * predicted to start here should have that structure's start stored here, and a stored start should be one the
 * prediction names. A difference means the chunk was generated or changed by something other than the current
 * worldgen, for example before a mod was added or updated, by an older Minecraft version, or by a command.
 */
final class DriftComparison {
    enum Status { MATCHED, MISSING, UNEXPECTED }

    record ChunkResult(int chunkX, int chunkZ, int samples, int differing, int storedBiome, int predictedBiome) {}

    record StructureResult(Status status, int structure, int chunkX, int chunkZ, int x, int y, int z) {}

    record Result(List<ChunkResult> chunks, List<StructureResult> structures, boolean structuresCompared,
            List<String> errors) {}

    interface Outcomes {
        StructurePredictor.Outcome get(int set, int chunkX, int chunkZ);
    }

    /** Quarts asked again, in generation order, before a sample that differs; ties rarely chain further. */
    private static final int REPLAY = 4;

    private DriftComparison() {}

    static Result compare(WorldgenView view, SeedCatalog catalog, Outcomes outcomes, List<DriftProbe.ChunkRead> reads) {
        var source = view.biomeSource();
        var sampler = view.randomState().sampler();
        var chunks = new ArrayList<ChunkResult>(reads.size());
        var structures = new ArrayList<StructureResult>();
        var errors = new ArrayList<String>();
        boolean compareStructures = view.structuresEnabled();
        int minQuartY = QuartPos.fromBlock(view.minY());
        for (var read : reads) {
            int differing = 0;
            int storedBiome = -1;
            int predictedBiome = -1;
            for (int sample = 0; sample < read.biomes().length; sample++) {
                int x = read.quartX()[sample];
                int y = read.quartY()[sample];
                int z = read.quartZ()[sample];
                var predicted = source.getNoiseBiome(x, y, z, sampler);
                if (predicted.value() != read.biomes()[sample]) predicted = asGenerated(source, sampler, x, y, z, minQuartY);
                boolean differs = predicted.value() != read.biomes()[sample];
                // The chunk names its first differing sample, or its first sample when all agree.
                if (differs && differing++ == 0 || sample == 0) {
                    storedBiome = catalog.biomeIndex(read.biomes()[sample]);
                    predictedBiome = catalog.biomeIndex(predicted);
                }
            }
            chunks.add(new ChunkResult(read.chunkX(), read.chunkZ(), read.biomes().length, differing, storedBiome, predictedBiome));
            if (!compareStructures) continue;

            Map<Integer, StructurePredictor.Outcome> expected = new HashMap<>();
            for (int set = 0; set < catalog.sets.size(); set++) {
                if (!StructurePredictor.placementAllows(view, catalog, set, read.chunkX(), read.chunkZ())) continue;
                var outcome = outcomes.get(set, read.chunkX(), read.chunkZ());
                if (outcome.error() != null && errors.size() < 8) errors.add(catalog.sets.get(set).id() + ": " + outcome.error());
                if (outcome.found()) expected.put(outcome.structure(), outcome);
            }
            for (var start : read.starts()) {
                int structure = catalog.structureIndex(start.structure());
                if (expected.remove(structure) != null) {
                    structures.add(new StructureResult(Status.MATCHED, structure, read.chunkX(), read.chunkZ(),
                            start.x(), start.y(), start.z()));
                } else {
                    structures.add(new StructureResult(Status.UNEXPECTED, structure, read.chunkX(), read.chunkZ(),
                            start.x(), start.y(), start.z()));
                }
            }
            for (var outcome : expected.values()) {
                structures.add(new StructureResult(Status.MISSING, outcome.structure(), read.chunkX(), read.chunkZ(),
                        outcome.x(), outcome.y(), outcome.z()));
            }
        }
        return new Result(List.copyOf(chunks), List.copyOf(structures), compareStructures, List.copyOf(errors));
    }

    /** The biome at a quart asked as chunk generation asks it: right after the quarts it fills before this one. */
    static Holder<Biome> asGenerated(BiomeSource source, Climate.Sampler sampler, int x, int y, int z, int minQuartY) {
        int[][] chain = new int[REPLAY][];
        int count = 0;
        for (int[] at = {x, y, z}; count < REPLAY && (at = FillOrder.previous(at[0], at[1], at[2], minQuartY)) != null; ) {
            chain[count++] = at;
        }
        for (int i = count - 1; i >= 0; i--) source.getNoiseBiome(chain[i][0], chain[i][1], chain[i][2], sampler);
        return source.getNoiseBiome(x, y, z, sampler);
    }
}
