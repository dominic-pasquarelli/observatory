package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Compares what loaded chunks store with what the current worldgen would generate there. Runs off the server thread
 * on immutable {@link DriftProbe} reads.
 *
 * <p>Biomes compare exactly: chunk generation stores the biome source's answer for each 4 × 4 × 4 quart, so a chunk
 * made by the current worldgen stores the same biome at the same quart. Structures compare by start chunk: a set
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

    private DriftComparison() {}

    static Result compare(WorldgenView view, SeedCatalog catalog, Outcomes outcomes, List<DriftProbe.ChunkRead> reads) {
        var source = view.biomeSource();
        var sampler = view.randomState().sampler();
        var chunks = new ArrayList<ChunkResult>(reads.size());
        var structures = new ArrayList<StructureResult>();
        var errors = new ArrayList<String>();
        boolean compareStructures = view.structuresEnabled();
        for (var read : reads) {
            int differing = 0;
            int storedBiome = -1;
            int predictedBiome = -1;
            for (int sample = 0; sample < read.biomes().length; sample++) {
                var predicted = source.getNoiseBiome(read.quartX()[sample], read.quartY()[sample], read.quartZ()[sample], sampler);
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
}
