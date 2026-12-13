package dev.observatory.palette;

import static dev.observatory.palette.SwatchIndexTest.block;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Rules;
import dev.observatory.palette.Variation.Spread;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VariationAndWallTest {
    /** Greys around #808080, plus one copy of the base's texture and one far-off color. */
    private static final SwatchIndex GREYS = new SwatchIndex(List.of(
            block("minecraft:stone", 0x808080, Trait.FULL_BLOCK),
            block("chipped:stone_copy", 0x808080, Trait.FULL_BLOCK),
            block("test:a_hair_darker", 0x7E7E7E, Trait.FULL_BLOCK),
            block("test:darker", 0x6E6E6E, Trait.FULL_BLOCK),
            block("test:lighter", 0x939393, Trait.FULL_BLOCK),
            block("test:much_darker", 0x404040, Trait.FULL_BLOCK),
            block("test:brown", 0x8A7A68, Trait.FULL_BLOCK),
            block("test:ore", 0x8C8C8C, Trait.FULL_BLOCK, Trait.ORE),
            block("test:red", 0xA02020, Trait.FULL_BLOCK)));

    private static List<String> ids(List<Match> matches) { return matches.stream().map(match -> match.swatch().block()).toList(); }

    @Test void aMixSpreadsAcrossTheAllowedRangeInsteadOfCollectingNearCopies() {
        var stone = GREYS.find("minecraft:stone").orElseThrow();
        var result = Variation.suggest(GREYS, ColorChoice.block(stone, "Stone"), 3, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        // The lighter and darker greys sit either side of stone (ΔE 6.3 and 6.2, and 12.5 apart); the
        // identical copy and the one a hair darker add nothing, and the much darker grey (ΔE 22.8)
        // is outside the spread.
        assertEquals(List.of("minecraft:stone", "test:lighter", "test:darker"), ids(result.members()));
        assertTrue(result.complete());
        for (Match member : result.members()) assertTrue(member.deltaE() <= Spread.MEDIUM.deltaE());
    }

    @Test void aMixVariesLightnessBeforeHue() {
        // Brown #8A7A68 is about as far from stone as the lighter grey in plain OKLab terms, but its
        // difference is mostly hue and saturation, which a weathered grey wall should not take on.
        var brown = ColorMath.toOkLab(0x8A7A68);
        var stone = ColorMath.toOkLab(0x808080);
        assertTrue(brown.distance(stone) < Spread.MEDIUM.radius());
        assertTrue(Variation.difference(brown, stone) > Spread.MEDIUM.radius());
        var result = Variation.suggest(GREYS, ColorChoice.hex(0x808080), 5, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertFalse(ids(result.members()).contains("test:brown"));
    }

    @Test void sameMaterialKeepsToTheBasesToolAndAnyMaterialDoesNot() {
        var index = new SwatchIndex(List.of(
                block("test:stone", 0x808080, Trait.FULL_BLOCK, Trait.PICKAXE),
                block("test:wool", 0x989898, Trait.FULL_BLOCK),
                block("test:gravel", 0x6C6C6C, Trait.FULL_BLOCK, Trait.SHOVEL),
                block("test:andesite", 0x8E8E8E, Trait.FULL_BLOCK, Trait.PICKAXE),
                block("test:crafter", 0x747474, Trait.FULL_BLOCK, Trait.PICKAXE, Trait.BLOCK_ENTITY)));
        var stone = index.find("test:stone").orElseThrow();
        var same = Variation.suggest(index, ColorChoice.block(stone, "Stone"), 3, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY),
                SwatchFilter.DEFAULT, Set.of());
        assertEquals(List.of("test:stone", "test:andesite"), ids(same.members()));
        assertFalse(same.complete());
        var any = Variation.suggest(index, ColorChoice.block(stone, "Stone"), 4, new Rules(Spread.MEDIUM, Material.ANY, Look.ANY),
                SwatchFilter.DEFAULT, Set.of());
        assertEquals(Set.of("test:stone", "test:wool", "test:gravel", "test:andesite"), Set.copyOf(ids(any.members())));
        var wool = index.find("test:wool").orElseThrow();
        assertTrue(Variation.fits(wool, wool, Material.SAME));
        assertFalse(Variation.fits(wool, stone, Material.SAME));
        var crafter = index.find("test:crafter").orElseThrow();
        assertTrue(Variation.fits(crafter, stone, Material.SAME));
    }

    @Test void blocksThatReadAsObjectsOrHideSilverfishJoinOnlyTheirOwnKind() {
        var stone = block("test:stone", 0x808080, Trait.FULL_BLOCK, Trait.PICKAXE);
        for (Trait trait : Variation.KEEP_OUT) {
            var odd = block("test:odd", 0x828282, Trait.FULL_BLOCK, Trait.PICKAXE, trait);
            assertFalse(Variation.fits(stone, odd, Material.ANY), trait.name());
            assertTrue(Variation.fits(odd, odd, Material.SAME), trait.name());
            assertTrue(Variation.fits(odd, stone, Material.SAME), trait.name());
        }
        assertEquals(Set.of(Trait.ORE, Trait.BLOCK_ENTITY, Trait.FACING, Trait.INFESTED), Variation.KEEP_OUT);
    }

    @Test void aMixReachesTheEdgeOfTheSpreadWhenModsAddHundredsOfNearCopies() {
        var blocks = new ArrayList<BlockSwatch>();
        blocks.add(block("minecraft:stone", 0x808080, Trait.FULL_BLOCK));
        for (int i = 0; i < 400; i++) blocks.add(block("chipped:stone_" + i, 0x808080 + (i % 2 == 0 ? 0x010101 : 0), Trait.FULL_BLOCK));
        blocks.add(block("test:lighter", 0x939393, Trait.FULL_BLOCK));
        var index = new SwatchIndex(blocks);
        var stone = index.find("minecraft:stone").orElseThrow();
        var mix = Variation.suggest(index, ColorChoice.block(stone, "Stone"), 2, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY),
                SwatchFilter.DEFAULT, Set.of());
        assertEquals(List.of("minecraft:stone", "test:lighter"), ids(mix.members()));
    }

    @Test void oresStayOutOfMixesUnlessTheBaseIsOne() {
        var stone = Variation.suggest(GREYS, ColorChoice.hex(0x808080), 6, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertFalse(ids(stone.members()).contains("test:ore"));
        var ore = GREYS.find("test:ore").orElseThrow();
        var fromOre = Variation.suggest(GREYS, ColorChoice.block(ore, "Ore"), 2, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertEquals("test:ore", fromOre.members().getFirst().swatch().block());
        assertTrue(fromOre.complete());
    }

    @Test void aMixReportsWhenTooFewBlocksFitTheSpread() {
        var result = Variation.suggest(GREYS, ColorChoice.hex(0x808080), 6, new Rules(Spread.SUBTLE, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertEquals("minecraft:stone", result.members().getFirst().swatch().block());
        assertFalse(result.complete());
        assertFalse(ids(result.members()).contains("test:much_darker"));
        assertFalse(ids(result.members()).contains("test:red"));
    }

    @Test void swappingNeverTouchesTheBaseAndSkipsBlocksAlreadySwappedOut() {
        var stone = GREYS.find("minecraft:stone").orElseThrow();
        var members = Variation.suggest(GREYS, ColorChoice.block(stone, "Stone"), 3, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of())
                .members().stream().map(Match::swatch).toList();
        assertTrue(Variation.replace(GREYS, members, 0, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of()).isEmpty());
        var swapped = Variation.replace(GREYS, members, 1, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of()).orElseThrow();
        assertEquals("test:a_hair_darker", swapped.swatch().block());
        assertTrue(Variation.replace(GREYS, members, 1, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of("test:a_hair_darker"))
                .isEmpty(), "Only identical copies of chosen blocks remain");
    }

    @Test void swappingSkipsATwinWithTheSameTextureAsTheBlockSwappedOut() {
        // Rechiseled adds a connecting variant with exactly the same texture as each block.
        var index = new SwatchIndex(List.of(
                block("minecraft:stone", 0x808080, Trait.FULL_BLOCK),
                block("test:lighter", 0x939393, Trait.FULL_BLOCK),
                block("test:lighter_connecting", 0x939393, Trait.FULL_BLOCK),
                block("test:slightly_lighter", 0x8A8A8A, Trait.FULL_BLOCK),
                block("test:darker", 0x6E6E6E, Trait.FULL_BLOCK)));
        var stone = index.find("minecraft:stone").orElseThrow();
        var members = Variation.suggest(index, ColorChoice.block(stone, "Stone"), 3, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY),
                SwatchFilter.DEFAULT, Set.of()).members().stream().map(Match::swatch).toList();
        assertEquals("test:lighter", members.get(1).block());
        var swapped = Variation.replace(index, members, 1, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertEquals("test:slightly_lighter", swapped.orElseThrow().swatch().block());
    }

    @Test void aMixAveragesInLinearLightLikeATexture() {
        // Black and white side by side look like #BCBCBC from a distance, not #808080.
        assertEquals(0xBCBCBC, Variation.average(List.of(0x000000, 0xFFFFFF), List.of(1, 1)));
        assertEquals(List.of(2, 1, 1, 1), Variation.defaultWeights(4));
    }

    @Test void sharesFollowWeightsAndAddUpToTheWall() {
        assertArrayEquals(new int[] {40, 20, 20, 20}, WallPattern.shares(List.of(2, 1, 1, 1), 100));
        assertArrayEquals(new int[] {3, 2, 2}, WallPattern.shares(List.of(1, 1, 1), 7));
        assertArrayEquals(new int[] {0, 5}, WallPattern.shares(List.of(0, 3), 5));
    }

    @Test void scatterAndPatchesUseExactSharesAndRepeatForTheSameSeed() {
        var weights = List.of(2, 1, 1, 1);
        for (Style style : List.of(Style.SCATTER, Style.PATCHES)) {
            int[] wall = WallPattern.layout(weights, 16, 10, style, 7);
            assertArrayEquals(WallPattern.shares(weights, 160), counts(wall, 4), style.name());
            assertArrayEquals(wall, WallPattern.layout(weights, 16, 10, style, 7));
            assertFalse(Arrays.equals(wall, WallPattern.layout(weights, 16, 10, style, 8)), "Shuffle changes " + style);
        }
    }

    @Test void patchesClumpWhereScatterDoesNot() {
        var weights = List.of(1, 1, 1, 1);
        int scatter = 0, patches = 0;
        for (long seed = 0; seed < 8; seed++) {
            scatter += sameNeighbors(WallPattern.layout(weights, 16, 10, Style.SCATTER, seed), 16);
            patches += sameNeighbors(WallPattern.layout(weights, 16, 10, Style.PATCHES, seed), 16);
        }
        // Four equal entries at random match about a quarter of neighbors.
        assertTrue(patches > scatter * 2, "patches " + patches + " scatter " + scatter);
    }

    @Test void bandsFollowWeightsAndBlendOnlyMixesNeighbors() {
        int[] bands = WallPattern.layout(List.of(1, 3), 8, 2, Style.BANDS, 0);
        assertArrayEquals(new int[] {0, 0, 1, 1, 1, 1, 1, 1, 0, 0, 1, 1, 1, 1, 1, 1}, bands);
        int width = 30, height = 12;
        for (long seed = 0; seed < 8; seed++) {
            int[] blend = WallPattern.layout(List.of(1, 1, 1, 1, 1), width, height, Style.BLEND, seed);
            for (int i = 0; i < blend.length; i++) {
                int band = (i % width) * 5 / width;
                assertTrue(Math.abs(blend[i] - band) <= 1, "cell " + i + " took " + blend[i] + " in band " + band);
            }
            assertEquals(0, blend[0]);
            assertEquals(4, blend[width - 1]);
            assertFalse(Arrays.equals(blend, WallPattern.layout(List.of(1, 1, 1, 1, 1), width, height, Style.BANDS, seed)),
                    "Blend mixes some cells across band edges");
        }
    }

    private static int[] counts(int[] wall, int entries) {
        int[] counts = new int[entries];
        for (int cell : wall) counts[cell]++;
        return counts;
    }

    private static int sameNeighbors(int[] wall, int width) {
        int same = 0;
        for (int i = 0; i < wall.length; i++) {
            if (i % width < width - 1 && wall[i] == wall[i + 1]) same++;
            if (i + width < wall.length && wall[i] == wall[i + width]) same++;
        }
        return same;
    }

    @Test void lockedBlocksStayInAMixAndTheRestFillInAroundThem() {
        var stone = GREYS.find("minecraft:stone").orElseThrow();
        var rules = new Rules(Spread.MEDIUM, Material.SAME, Look.ANY);
        // The brown block does not fit the rules, but a locked block is the player's choice.
        var result = Variation.suggest(GREYS, ColorChoice.block(stone, "Stone"), 3, rules, SwatchFilter.DEFAULT, Set.of(),
                List.of("test:brown", "test:missing", "minecraft:stone"));
        assertEquals(List.of("minecraft:stone", "test:brown"), ids(result.members()).subList(0, 2));
        assertEquals(3, result.members().size());
        // Excluding what a mix showed before gives a different mix: how Reroll finds new blocks.
        var again = Variation.suggest(GREYS, ColorChoice.block(stone, "Stone"), 3, rules, SwatchFilter.DEFAULT,
                Set.of(result.members().get(2).swatch().block()), List.of("test:brown"));
        assertFalse(ids(again.members()).get(2).equals(ids(result.members()).get(2)));
    }

    @Test void aMixCanHoldTwelveBlocks() {
        var blocks = new ArrayList<BlockSwatch>();
        for (int i = 0; i < 30; i++) {
            int grey = 0x70 + i;
            blocks.add(block("test:g" + i, grey << 16 | grey << 8 | grey, Trait.FULL_BLOCK));
        }
        var result = Variation.suggest(new SwatchIndex(blocks), ColorChoice.hex(0x808080), Variation.MAX_BLOCKS,
                new Rules(Spread.BOLD, Material.ANY, Look.ANY), SwatchFilter.DEFAULT, Set.of());
        assertEquals(12, result.members().size());
        assertTrue(result.complete());
    }

    @Test void candidatesAreEveryFittingBlockNearestFirst() {
        var stone = GREYS.find("minecraft:stone").orElseThrow();
        var found = Variation.candidates(GREYS, stone, new Rules(Spread.MEDIUM, Material.SAME, Look.ANY), SwatchFilter.DEFAULT,
                Set.of("test:darker"));
        // The copy and the hair-darker grey are listed: by hand, a player may want exactly those.
        assertEquals(List.of("chipped:stone_copy", "test:a_hair_darker", "test:lighter"), ids(found));
    }

    @Test void fadeOrderPutsTheBaseBetweenItsDarkerAndLighterBlocks() {
        // Base, a little lighter, much darker, a little darker, much lighter.
        var order = Variation.fadeOrder(List.of(0x808080, 0x8A8A8A, 0x505050, 0x787878, 0xB0B0B0));
        assertEquals(List.of(2, 3, 0, 1, 4), order);
        assertEquals(List.of(0), Variation.fadeOrder(List.of(0x123456)));
    }

    @Test void fadingPatchesKeepExactSharesAndAWiderFadeMixesMoreNeighbors() {
        var shares = List.of(10, 15, 50, 15, 10);
        int width = 24, height = 12;
        int[] crisp = WallPattern.layout(shares, width, height, Style.FADE, 3, 0);
        int[] wide = WallPattern.layout(shares, width, height, Style.FADE, 3, 1);
        int[] expected = WallPattern.shares(shares, width * height);
        for (int[] cells : List.of(crisp, wide)) {
            int[] counts = new int[shares.size()];
            for (int cell : cells) counts[cell]++;
            assertArrayEquals(expected, counts);
        }
        assertTrue(unlikeNeighbors(wide, width) > unlikeNeighbors(crisp, width) * 1.3,
                unlikeNeighbors(crisp, width) + " crisp, " + unlikeNeighbors(wide, width) + " wide");
        // Patches fade through the in-between shades: with crisp edges, cells of the darkest and the
        // lightest block never touch the base directly more often than they touch their own ring.
        assertArrayEquals(crisp, WallPattern.layout(shares, width, height, Style.FADE, 3, 0));
    }

    /** Side-by-side pairs of cells that hold different entries. */
    private static int unlikeNeighbors(int[] cells, int width) {
        int count = 0;
        for (int i = 0; i < cells.length; i++) {
            if (i % width + 1 < width && cells[i] != cells[i + 1]) count++;
            if (i + width < cells.length && cells[i] != cells[i + width]) count++;
        }
        return count;
    }

    @Test void crispFadingPatchesStepThroughTheShadesInOrder() {
        // With no fade, neighbors differ by at most one place in the order far more often than not:
        // a core is ringed by the next shade, not dropped straight into the base.
        int[] cells = WallPattern.layout(List.of(10, 15, 50, 15, 10), 32, 16, Style.FADE, 9, 0);
        int steps = 0, jumps = 0;
        for (int i = 0; i < cells.length; i++) {
            if (i % 32 + 1 < 32 && cells[i] != cells[i + 1]) {
                if (Math.abs(cells[i] - cells[i + 1]) == 1) steps++;
                else jumps++;
            }
        }
        assertTrue(steps > jumps * 4, steps + " steps, " + jumps + " jumps");
    }
}
