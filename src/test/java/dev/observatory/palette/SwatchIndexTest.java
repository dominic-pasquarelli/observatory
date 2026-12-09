package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.FaceColor;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.SwatchFilter.Pool;
import dev.observatory.palette.SwatchFilter.Texture;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SwatchIndexTest {
    static BlockSwatch block(String id, int rgb, Trait... traits) {
        return block(id, rgb, rgb, 0.01, traits);
    }

    static BlockSwatch block(String id, int top, int sides, double variation, Trait... traits) {
        var set = EnumSet.of(Trait.ITEM);
        set.addAll(List.of(traits));
        var all = new FaceColor(sides, variation);
        return new BlockSwatch(id, all, new FaceColor(top, variation), all, set);
    }

    static List<String> ids(List<Match> matches) { return matches.stream().map(match -> match.swatch().block()).toList(); }

    @Test void ranksByHowDifferentColorsLookRatherThanByRgbArithmetic() {
        // Eyes are more sensitive to green than blue. In plain RGB the greenish grey is nearer to mid
        // grey, but the bluish grey (ΔE about 8.7 against 11.7) is the one that looks closer.
        var index = new SwatchIndex(List.of(
                block("test:greenish", 0x80A880, Trait.FULL_BLOCK),
                block("test:bluish", 0x8080B8, Trait.FULL_BLOCK)));
        assertTrue(rgbDistance(0x808080, 0x80A880) < rgbDistance(0x808080, 0x8080B8));
        assertEquals(List.of("test:bluish", "test:greenish"),
                ids(index.nearest(0x808080, SwatchFilter.DEFAULT, 5, Set.of())));
    }

    private static double rgbDistance(int first, int second) {
        int dr = (first >> 16 & 0xFF) - (second >> 16 & 0xFF), dg = (first >> 8 & 0xFF) - (second >> 8 & 0xFF),
                db = (first & 0xFF) - (second & 0xFF);
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    @Test void anExactTieShowsTheVanillaBlockBeforeModVariantsThatReuseItsTexture() {
        // Decorative mods add rotated or bordered copies of vanilla textures whose average is identical.
        var index = new SwatchIndex(List.of(
                block("chipped:vertical_oak_planks", 0xA58651, Trait.FULL_BLOCK),
                block("minecraft:oak_planks", 0xA58651, Trait.FULL_BLOCK),
                block("aaa:oak_copy", 0xA58651, Trait.FULL_BLOCK),
                block("minecraft:birch_planks", 0xC0AF79, Trait.FULL_BLOCK)));
        assertEquals(List.of("minecraft:oak_planks", "aaa:oak_copy", "chipped:vertical_oak_planks", "minecraft:birch_planks"),
                ids(index.nearest(0xA58651, SwatchFilter.DEFAULT, 9, Set.of())));
    }

    @Test void anInfestedBlockComesAfterTheBlockItCopies() {
        var index = new SwatchIndex(List.of(
                block("minecraft:infested_mossy_stone_bricks", 0x737969, Trait.FULL_BLOCK, Trait.INFESTED),
                block("minecraft:mossy_stone_bricks", 0x737969, Trait.FULL_BLOCK),
                block("chipped:mossy_stone_bricks_copy", 0x737969, Trait.FULL_BLOCK)));
        assertEquals(List.of("minecraft:mossy_stone_bricks", "chipped:mossy_stone_bricks_copy", "minecraft:infested_mossy_stone_bricks"),
                ids(index.nearest(0x737969, SwatchFilter.DEFAULT, 9, Set.of())));
    }

    @Test void poolsSeparateSolidBlocksGlassAndDecorations() {
        var stone = block("minecraft:stone", 0x7E7E7E, Trait.FULL_BLOCK, Trait.CUBE);
        var glass = block("minecraft:glass", 0x7E8080, Trait.CUBE);
        var slab = block("minecraft:stone_slab", 0x7E7E7F);
        var water = new BlockSwatch("minecraft:water", new FaceColor(0x7E7E7E, 0), new FaceColor(0x7E7E7E, 0),
                new FaceColor(0x7E7E7E, 0), Set.of());
        var index = new SwatchIndex(List.of(stone, glass, slab, water));
        assertEquals(List.of("minecraft:stone"), ids(index.nearest(0x7E7E7E, SwatchFilter.DEFAULT, 9, Set.of())));
        assertEquals(Set.of("minecraft:stone", "minecraft:glass"),
                Set.copyOf(ids(index.nearest(0x7E7E7E, SwatchFilter.DEFAULT.withPool(Pool.CUBES), 9, Set.of()))));
        // A block without an item is never suggested, whatever the pool.
        assertFalse(ids(index.nearest(0x7E7E7E, SwatchFilter.DEFAULT.withPool(Pool.PLACEABLE), 9, Set.of()))
                .contains("minecraft:water"));
    }

    @Test void comparesTheChosenFaceAndItsOwnTextureSpread() {
        var log = block("test:log", 0xB09060, 0x40301C, 0.03, Trait.FULL_BLOCK);
        var planks = block("test:planks", 0xA58651, 0xA58651, 0.09, Trait.FULL_BLOCK);
        var index = new SwatchIndex(List.of(log, planks));
        var top = SwatchFilter.DEFAULT.withFace(Face.TOP);
        assertEquals("test:log", index.nearest(0xB09060, top, 1, Set.of()).getFirst().swatch().block());
        assertEquals(0xB09060, index.nearest(0xB09060, top, 1, Set.of()).getFirst().shownColor());
        assertEquals("test:planks", index.nearest(0xB09060, SwatchFilter.DEFAULT.withFace(Face.SIDES), 1, Set.of())
                .getFirst().swatch().block());
        assertEquals(List.of("test:log"), ids(index.nearest(0xA58651, top.withTexture(Texture.EVEN), 9, Set.of())));
    }

    @Test void excludesTheSourceAndFiltersByMod() {
        var index = new SwatchIndex(List.of(
                block("minecraft:red_wool", 0xA12823, Trait.FULL_BLOCK),
                block("create:red_seat_block", 0xA02822, Trait.FULL_BLOCK),
                block("minecraft:red_concrete", 0x8E2121, Trait.FULL_BLOCK)));
        var all = index.nearest(0xA12823, SwatchFilter.DEFAULT, 9, Set.of("minecraft:red_wool"));
        assertEquals(List.of("create:red_seat_block", "minecraft:red_concrete"), ids(all));
        assertEquals(List.of("minecraft:red_concrete"),
                ids(index.nearest(0xA12823, SwatchFilter.DEFAULT.withNamespace("minecraft"), 9, Set.of("minecraft:red_wool"))));
    }

    @Test void breaksExactTiesByBlockIdAndHonorsTheLimit() {
        var index = new SwatchIndex(List.of(
                block("test:c", 0x123456, Trait.FULL_BLOCK),
                block("test:a", 0x123456, Trait.FULL_BLOCK),
                block("test:b", 0x123456, Trait.FULL_BLOCK)));
        assertEquals(List.of("test:a", "test:b"), ids(index.nearest(0x123456, SwatchFilter.DEFAULT, 2, Set.of())));
        assertEquals(List.of(), index.nearest(0x123456, SwatchFilter.DEFAULT, 0, Set.of()));
    }
}
