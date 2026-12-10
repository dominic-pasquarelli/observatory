package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

/**
 * Predicts structure starts the way chunk generation chooses them.
 *
 * <p>Candidates come from each structure set's own placement: the placement's chunk test, including its frequency
 * and exclusion zone. Each candidate then repeats {@code ChunkGenerator#createStructures}: one structure, or a
 * weighted choice that falls through to the next entry when a structure cannot start there. Whether a structure can
 * start is the structure's own generation-point and biome check, the same test {@code /locate} uses for chunks that
 * do not exist yet. Nothing here reads or creates a chunk. See ADR 0023.
 */
final class StructurePredictor {
    /** The most spacing cells or rings one set may enumerate in a tile; denser sets wait for a closer zoom. */
    static final int CELL_LIMIT = 4096;
    /** The most chunks a scanned (non-vanilla) placement may test in a tile. */
    static final int SCAN_LIMIT = 65_536;
    /** The most candidates one tile keeps across all sets. */
    static final int CANDIDATE_LIMIT = 12_288;

    /** A chunk where a set's placement allows a start. */
    record Candidate(int set, int chunkX, int chunkZ) {}

    /** The outcome of a candidate: a structure index and start position, nothing, or a failed check. */
    record Outcome(int structure, int x, int y, int z, String error) {
        static final Outcome NONE = new Outcome(-1, 0, 0, 0, null);

        boolean found() { return structure >= 0; }
    }

    /** The candidates of one tile, and the sets too dense to list at its size. */
    record Enumeration(List<Candidate> candidates, List<Integer> omitted, boolean truncated) {}

    private StructurePredictor() {}

    static Enumeration enumerate(WorldgenView view, SeedCatalog catalog, SeedQuery.Structures query) {
        int side = SeedTiles.structureTileChunks(query.level());
        int minX = Math.multiplyExact(query.x(), side);
        int minZ = Math.multiplyExact(query.z(), side);
        int maxX = minX + side - 1;
        int maxZ = minZ + side - 1;
        var state = view.structureState();
        var candidates = new ArrayList<Candidate>();
        var omitted = new ArrayList<Integer>();
        boolean truncated = false;
        for (int index = 0; index < catalog.sets.size() && !truncated; index++) {
            var set = catalog.sets.get(index);
            var placement = set.holder().value().placement();
            switch (set.kind()) {
                case RANDOM_SPREAD -> {
                    var spread = (RandomSpreadStructurePlacement) placement;
                    int spacing = spread.spacing();
                    long cellsX = (long) Math.floorDiv(maxX, spacing) - Math.floorDiv(minX, spacing) + 1;
                    long cellsZ = (long) Math.floorDiv(maxZ, spacing) - Math.floorDiv(minZ, spacing) + 1;
                    if (cellsX * cellsZ > CELL_LIMIT) {
                        omitted.add(index);
                        continue;
                    }
                    for (int cellZ = Math.floorDiv(minZ, spacing); cellZ <= Math.floorDiv(maxZ, spacing); cellZ++) {
                        for (int cellX = Math.floorDiv(minX, spacing); cellX <= Math.floorDiv(maxX, spacing); cellX++) {
                            ChunkPos chunk = spread.getPotentialStructureChunk(view.seed(), cellX * spacing, cellZ * spacing);
                            if (chunk.x < minX || chunk.x > maxX || chunk.z < minZ || chunk.z > maxZ) continue;
                            if (placement.isStructureChunk(state, chunk.x, chunk.z)) candidates.add(new Candidate(index, chunk.x, chunk.z));
                        }
                    }
                }
                case RINGS -> {
                    var rings = state.getRingPositionsFor((ConcentricRingsStructurePlacement) placement);
                    if (rings == null) continue;
                    for (var chunk : rings) {
                        if (chunk.x < minX || chunk.x > maxX || chunk.z < minZ || chunk.z > maxZ) continue;
                        if (placement.isStructureChunk(state, chunk.x, chunk.z)) candidates.add(new Candidate(index, chunk.x, chunk.z));
                    }
                }
                case SCANNED -> {
                    if ((long) side * side > SCAN_LIMIT) {
                        omitted.add(index);
                        continue;
                    }
                    for (int chunkZ = minZ; chunkZ <= maxZ; chunkZ++) {
                        for (int chunkX = minX; chunkX <= maxX; chunkX++) {
                            if (placement.isStructureChunk(state, chunkX, chunkZ)) candidates.add(new Candidate(index, chunkX, chunkZ));
                        }
                    }
                }
            }
            if (candidates.size() > CANDIDATE_LIMIT) {
                candidates.subList(CANDIDATE_LIMIT, candidates.size()).clear();
                truncated = true;
            }
            if (Thread.currentThread().isInterrupted()) break;
        }
        return new Enumeration(List.copyOf(candidates), List.copyOf(omitted), truncated);
    }

    /** Whether set {@code set}'s placement allows a start in this chunk. */
    static boolean placementAllows(WorldgenView view, SeedCatalog catalog, int set, int chunkX, int chunkZ) {
        return catalog.sets.get(set).holder().value().placement().isStructureChunk(view.structureState(), chunkX, chunkZ);
    }

    /** Repeats the generator's choice among a set's structures for a chunk its placement allows. */
    static Outcome resolve(WorldgenView view, SeedCatalog catalog, int set, int chunkX, int chunkZ) {
        StructureSet structureSet = catalog.sets.get(set).holder().value();
        var entries = structureSet.structures();
        var chunk = new ChunkPos(chunkX, chunkZ);
        try {
            if (entries.size() == 1) return check(view, catalog, entries.getFirst().structure().value(), chunk);
            var remaining = new ArrayList<>(entries);
            var random = new WorldgenRandom(new LegacyRandomSource(0L));
            random.setLargeFeatureSeed(view.seed(), chunkX, chunkZ);
            int total = 0;
            for (var entry : remaining) total += entry.weight();
            while (!remaining.isEmpty() && total > 0) {
                int pick = random.nextInt(total);
                int index = 0;
                for (var entry : remaining) {
                    pick -= entry.weight();
                    if (pick < 0) break;
                    index++;
                }
                var entry = remaining.get(index);
                var outcome = check(view, catalog, entry.structure().value(), chunk);
                if (outcome.found()) return outcome;
                remaining.remove(index);
                total -= entry.weight();
            }
            return Outcome.NONE;
        } catch (RuntimeException | StackOverflowError failure) {
            String message = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
            return new Outcome(-1, 0, 0, 0, message.length() > 200 ? message.substring(0, 200) : message);
        }
    }

    private static Outcome check(WorldgenView view, SeedCatalog catalog, Structure structure, ChunkPos chunk) {
        var context = new Structure.GenerationContext(view.registries(), view.generator(), view.biomeSource(),
                view.randomState(), view.templates(), view.seed(), chunk, view.height(), structure.biomes()::contains);
        var stub = structure.findValidGenerationPoint(context);
        if (stub.isEmpty()) return Outcome.NONE;
        var position = stub.get().position();
        return new Outcome(catalog.structureIndex(structure), position.getX(), position.getY(), position.getZ(), null);
    }
}
