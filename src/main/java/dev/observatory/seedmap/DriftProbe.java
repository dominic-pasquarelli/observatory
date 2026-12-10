package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * Reads what loaded chunks actually store, for comparison with the current prediction.
 *
 * <p>Runs on the server thread. It asks only for chunks that are already fully loaded ({@code getChunkNow}), so it
 * never loads, generates or keeps a chunk loaded, and reads only their surface heightmap, stored biomes and structure
 * starts. Each chunk contributes the stored biome at the surface quart of a 4 × 4 grid of columns.
 */
final class DriftProbe {
    static final int GRID = 4;

    /** One stored structure start: its structure and the center of its bounding box. */
    record Start(Structure structure, int x, int y, int z) {}

    /** What one loaded chunk stores: quart positions with their biomes, and the starts that begin in it. */
    record ChunkRead(int chunkX, int chunkZ, int[] quartX, int[] quartY, int[] quartZ, Biome[] biomes, List<Start> starts) {}

    private final ServerLevel level;
    private final int minChunkX;
    private final int minChunkZ;
    private int next;
    private final List<ChunkRead> reads = new ArrayList<>();
    private int loaded;

    DriftProbe(ServerLevel level, SeedQuery.Drift query) {
        this.level = level;
        this.minChunkX = query.x() * SeedTiles.DRIFT_CHUNKS;
        this.minChunkZ = query.z() * SeedTiles.DRIFT_CHUNKS;
    }

    /** Reads chunks until the deadline or the tile ends. Returns true once every chunk in the tile was visited. */
    boolean advance(long deadline) {
        int total = SeedTiles.DRIFT_CHUNKS * SeedTiles.DRIFT_CHUNKS;
        var chunks = level.getChunkSource();
        while (next < total) {
            int chunkX = minChunkX + next % SeedTiles.DRIFT_CHUNKS;
            int chunkZ = minChunkZ + next / SeedTiles.DRIFT_CHUNKS;
            next++;
            var chunk = chunks.getChunkNow(chunkX, chunkZ);
            if (chunk != null) {
                loaded++;
                int samples = GRID * GRID;
                var quartX = new int[samples];
                var quartY = new int[samples];
                var quartZ = new int[samples];
                var biomes = new Biome[samples];
                int minQuart = QuartPos.fromBlock(level.getMinBuildHeight());
                int maxQuart = QuartPos.fromBlock(level.getMaxBuildHeight() - 1);
                for (int sample = 0; sample < samples; sample++) {
                    int localX = (sample % GRID) * 4 + 2;
                    int localZ = (sample / GRID) * 4 + 2;
                    int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ);
                    quartX[sample] = QuartPos.fromBlock(chunk.getPos().getMinBlockX() + localX);
                    quartZ[sample] = QuartPos.fromBlock(chunk.getPos().getMinBlockZ() + localZ);
                    quartY[sample] = Mth.clamp(QuartPos.fromBlock(surface), minQuart, maxQuart);
                    biomes[sample] = chunk.getNoiseBiome(quartX[sample], quartY[sample], quartZ[sample]).value();
                }
                var starts = new ArrayList<Start>();
                for (var entry : chunk.getAllStarts().entrySet()) {
                    var start = entry.getValue();
                    if (start == null || !start.isValid()) continue;
                    var box = start.getBoundingBox();
                    var center = box.getCenter();
                    starts.add(new Start(entry.getKey(), center.getX(), center.getY(), center.getZ()));
                }
                reads.add(new ChunkRead(chunkX, chunkZ, quartX, quartY, quartZ, biomes, List.copyOf(starts)));
            }
            if (System.nanoTime() >= deadline) break;
        }
        return next >= total;
    }

    List<ChunkRead> reads() { return List.copyOf(reads); }

    int loaded() { return loaded; }
}
