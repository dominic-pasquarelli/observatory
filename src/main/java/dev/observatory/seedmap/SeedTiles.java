package dev.observatory.seedmap;

/**
 * Tile geometry for the seed explorer. Every tile is addressed by a level of detail and integer tile coordinates, so
 * the browser and server agree on the same cacheable squares.
 *
 * <ul>
 *   <li>A biome tile holds {@link #BIOME_SAMPLES} × {@link #BIOME_SAMPLES} samples. At level {@code L} samples are
 *       {@code 4 << L} blocks apart, starting at the tile's minimum corner plus half a sample.</li>
 *   <li>A structure tile covers {@code 32 << L} × {@code 32 << L} chunks.</li>
 *   <li>A slime tile covers {@link #SLIME_CHUNKS} × {@link #SLIME_CHUNKS} chunks at a single level.</li>
 *   <li>A drift tile is a level-zero structure tile: 32 × 32 chunks.</li>
 * </ul>
 */
public final class SeedTiles {
    public static final int BIOME_SAMPLES = 64;
    public static final int MAX_BIOME_LEVEL = 10;
    public static final int STRUCTURE_CHUNKS = 32;
    public static final int MAX_STRUCTURE_LEVEL = 10;
    public static final int SLIME_CHUNKS = 64;
    public static final int DRIFT_CHUNKS = STRUCTURE_CHUNKS;
    /** Minecraft's hard world limit in blocks; tiles wholly beyond it are refused. */
    public static final int WORLD_LIMIT = 30_000_000;

    private SeedTiles() {}

    /** Blocks between neighboring biome samples at a level. */
    public static int biomeSpacing(int level) {
        requireLevel(level, MAX_BIOME_LEVEL);
        return 4 << level;
    }

    /** Blocks along one side of a biome tile. */
    public static long biomeTileBlocks(int level) { return (long) biomeSpacing(level) * BIOME_SAMPLES; }

    /** The block X or Z of sample {@code index} (0–63) in tile {@code tile}: the center of its cell. */
    public static long biomeSampleBlock(int level, int tile, int index) {
        int spacing = biomeSpacing(level);
        return (long) tile * biomeTileBlocks(level) + (long) index * spacing + spacing / 2;
    }

    /** Chunks along one side of a structure tile. */
    public static int structureTileChunks(int level) {
        requireLevel(level, MAX_STRUCTURE_LEVEL);
        return STRUCTURE_CHUNKS << level;
    }

    /** Whether a tile of {@code sideBlocks} at index {@code tile} intersects the world limit. */
    public static boolean tileInWorld(long sideBlocks, int tile) {
        long min = tile * sideBlocks;
        long max = min + sideBlocks;
        return max > -WORLD_LIMIT && min < WORLD_LIMIT;
    }

    private static void requireLevel(int level, int maximum) {
        if (level < 0 || level > maximum) throw new IllegalArgumentException("Level out of range: " + level);
    }
}
