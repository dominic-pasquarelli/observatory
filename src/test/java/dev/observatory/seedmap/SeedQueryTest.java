package dev.observatory.seedmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** Seed requests are bounded before any worldgen work: exact fields, sane dimensions, levels and tiles inside the world. */
class SeedQueryTest {
    private static final String DIMENSION = "dimension=minecraft:overworld";

    @Test
    void acceptsEachRouteFieldsInAnyOrderAndDecodesThem() {
        assertEquals(new SeedQuery.Summary("minecraft:overworld"), SeedQuery.summary(DIMENSION));
        assertEquals(new SeedQuery.Summary("examplemod:deep/layer"), SeedQuery.summary("dimension=examplemod%3Adeep%2Flayer"));
        assertEquals(new SeedQuery.Biomes("minecraft:overworld", 3, -2, 5, null),
                SeedQuery.biomes("y=surface&x=-2&level=3&z=5&" + DIMENSION));
        assertEquals(new SeedQuery.Biomes("minecraft:overworld", 0, 0, 0, -64), SeedQuery.biomes(DIMENSION + "&level=0&x=0&z=0&y=-64"));
        assertEquals(new SeedQuery.Structures("minecraft:the_nether", 10, -1, 0),
                SeedQuery.structures("dimension=minecraft:the_nether&level=10&x=-1&z=0"));
        assertEquals(new SeedQuery.Slime("minecraft:overworld", 7, -8), SeedQuery.slime(DIMENSION + "&x=7&z=-8"));
        assertEquals(new SeedQuery.Drift("minecraft:overworld", 0, 0), SeedQuery.drift(DIMENSION + "&x=0&z=0"));
    }

    @Test
    void refusesMissingRepeatedUnknownAndMalformedFields() {
        assertNull(SeedQuery.summary(null));
        assertNull(SeedQuery.summary(""));
        assertNull(SeedQuery.summary(DIMENSION + "&" + DIMENSION));
        assertNull(SeedQuery.summary(DIMENSION + "&extra=1"));
        assertNull(SeedQuery.summary("dimension=Minecraft:Overworld"));
        assertNull(SeedQuery.summary("dimension=overworld"));
        assertNull(SeedQuery.summary("dimension=%zz"));
        assertNull(SeedQuery.summary("dimension=minecraft:" + "a".repeat(600)));
        assertNull(SeedQuery.slime(DIMENSION + "&x=1"));
        assertNull(SeedQuery.slime(DIMENSION + "&x=01&z=0"));
        assertNull(SeedQuery.slime(DIMENSION + "&x=1.5&z=0"));
        assertNull(SeedQuery.slime(DIMENSION + "&x=&z=0"));
        assertNull(SeedQuery.slime(DIMENSION + "&x=1&z=0&x=1"));
        assertNull(SeedQuery.biomes(DIMENSION + "&level=0&x=0&z=0&y=top"));
    }

    @Test
    void boundsLevelsSlicesAndTilesToTheWorld() {
        assertNull(SeedQuery.biomes(DIMENSION + "&level=11&x=0&z=0&y=surface"));
        assertNull(SeedQuery.biomes(DIMENSION + "&level=-1&x=0&z=0&y=surface"));
        assertNull(SeedQuery.structures(DIMENSION + "&level=11&x=0&z=0"));
        assertNull(SeedQuery.biomes(DIMENSION + "&level=0&x=0&z=0&y=" + (SeedQuery.MAX_SLICE_Y + 1)));
        assertNotNull(SeedQuery.biomes(DIMENSION + "&level=0&x=0&z=0&y=" + SeedQuery.MIN_SLICE_Y));
        // Level 0 biome tiles are 256 blocks: the last tile touching X 30,000,000 is 117,187.
        assertNotNull(SeedQuery.biomes(DIMENSION + "&level=0&x=117187&z=0&y=surface"));
        assertNull(SeedQuery.biomes(DIMENSION + "&level=0&x=117188&z=0&y=surface"));
        assertNotNull(SeedQuery.biomes(DIMENSION + "&level=0&x=-117188&z=0&y=surface"));
        assertNull(SeedQuery.biomes(DIMENSION + "&level=0&x=-117189&z=0&y=surface"));
        assertNull(SeedQuery.slime(DIMENSION + "&x=999999999&z=0"));
        assertNull(SeedQuery.drift(DIMENSION + "&x=0&z=-999999999"));
    }

    @Test
    void tileGeometryMatchesTheBrowser() {
        // seed-tiles.js: a biome sample sits at the centre of its cell; structure tiles double per level.
        assertEquals(4, SeedTiles.biomeSpacing(0));
        assertEquals(256, SeedTiles.biomeTileBlocks(0));
        assertEquals(-256 + 2, SeedTiles.biomeSampleBlock(0, -1, 0));
        assertEquals(1536, SeedTiles.biomeSampleBlock(8, 0, 1));
        assertEquals(-3 * 1024 + 63 * 16 + 8, SeedTiles.biomeSampleBlock(2, -3, 63));
        assertEquals(32, SeedTiles.structureTileChunks(0));
        assertEquals(32 << 10, SeedTiles.structureTileChunks(10));
    }
}
