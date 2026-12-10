package dev.observatory.seedmap;

/**
 * The order in which chunk generation asks the biome source for a chunk's biomes: sections from the bottom up, and in
 * each section quarts by X, then Y, then Z. Biome lookups that search a climate tree keep the thread's previous answer
 * as a hint and keep it on an exact tie, so the stored biome at a tie depends on the quart asked just before it.
 */
final class FillOrder {
    private FillOrder() {}

    /**
     * The quart filled just before quart ({@code x}, {@code y}, {@code z}) in its chunk, as {@code {x, y, z}}, or null
     * for the chunk's first quart. {@code minQuartY} is the quart Y of the dimension's lowest block.
     */
    static int[] previous(int x, int y, int z, int minQuartY) {
        int baseX = x & ~3;
        int baseY = y & ~3;
        int baseZ = z & ~3;
        int index = (x & 3) << 4 | (y & 3) << 2 | z & 3;
        if (index == 0) return baseY - 4 < minQuartY ? null : new int[] {baseX + 3, baseY - 1, baseZ + 3};
        index--;
        return new int[] {baseX + (index >> 4), baseY + (index >> 2 & 3), baseZ + (index & 3)};
    }
}
