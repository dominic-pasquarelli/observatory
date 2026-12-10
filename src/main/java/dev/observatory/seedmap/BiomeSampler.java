package dev.observatory.seedmap;

import net.minecraft.core.QuartPos;
import net.minecraft.util.Mth;

/**
 * Samples one biome tile through the dimension's own biome source, the same call chunk generation uses to fill new
 * chunks. Modded biome sources and region mods that hook that call are therefore included.
 *
 * <p>The surface slice samples at the top of the build height. A multi-noise table chooses surface biomes for a
 * column above its terrain, so this is the biome the surface takes without first estimating terrain height, and
 * underground biomes such as lush caves never appear in it. A fixed slice samples that Y, clamped to the build
 * height, which is where cave biomes show. See ADR 0023.
 */
final class BiomeSampler {
    private BiomeSampler() {}

    /** Quart Y used for a request: the top quart for the surface, otherwise the clamped slice. */
    static int quartY(WorldgenView view, SeedQuery.Biomes query) {
        int y = query.surface() ? view.maxY() : Mth.clamp(query.y(), view.minY(), view.maxY());
        return QuartPos.fromBlock(y);
    }

    /** Biome catalog indices in Z rows of X columns. */
    static char[] sample(WorldgenView view, SeedCatalog catalog, SeedQuery.Biomes query) {
        int size = SeedTiles.BIOME_SAMPLES;
        var source = view.biomeSource();
        var sampler = view.randomState().sampler();
        int quartY = quartY(view, query);
        var result = new char[size * size];
        for (int row = 0; row < size; row++) {
            int quartZ = quart(SeedTiles.biomeSampleBlock(query.level(), query.z(), row));
            for (int column = 0; column < size; column++) {
                int quartX = quart(SeedTiles.biomeSampleBlock(query.level(), query.x(), column));
                result[row * size + column] = (char) catalog.biomeIndex(source.getNoiseBiome(quartX, quartY, quartZ, sampler));
            }
            if (Thread.currentThread().isInterrupted()) return null;
        }
        return result;
    }

    private static int quart(long block) {
        return QuartPos.fromBlock((int) Math.max(-SeedTiles.WORLD_LIMIT, Math.min(SeedTiles.WORLD_LIMIT, block)));
    }
}
