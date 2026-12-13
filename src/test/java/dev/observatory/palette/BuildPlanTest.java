package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.GradientSpan.Direction;
import dev.observatory.palette.GradientSpan.Point;
import dev.observatory.palette.WallPattern.Style;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BuildPlanTest {
    private static final List<Entry> GREYS = List.of(new Entry("test:base", 0x808080), new Entry("test:dark", 0x606060),
            new Entry("test:light", 0xA0A0A0), new Entry("test:accent", 0x404040));

    /** Each entry's part of {@code slices} squares of 64 blocks, on walls or on floors spread over the world. */
    private static double[][] sharesOn(BuildPlan plan, boolean wall, int slices) {
        double[][] parts = new double[slices][plan.entries().size()];
        int size = 64;
        for (int s = 0; s < slices; s++) {
            for (int a = 0; a < size; a++) {
                for (int b = 0; b < size; b++) {
                    int entry = wall ? plan.wanted(a + 300 * s, b + 40, -37 + 11 * s) : plan.wanted(a - 500 * s, 64 + s, b + 2000);
                    parts[s][entry] += 1.0 / (size * size);
                }
            }
        }
        return parts;
    }

    @Test void aMixCoversWallsAndFloorsInItsShares() {
        for (Style style : List.of(Style.PATCHES, Style.FADE, Style.SCATTER)) {
            BuildPlan plan = BuildPlan.mix("Greys", GREYS, List.of(55, 20, 20, 5), style, 7, 0.5);
            Map<String, Double> wanted = plan.shares();
            for (boolean wall : new boolean[] {true, false}) {
                double[][] parts = sharesOn(plan, wall, 16);
                for (int i = 0; i < plan.entries().size(); i++) {
                    double expected = wanted.get(plan.entries().get(i).block());
                    String what = style + " " + plan.entries().get(i).block() + (wall ? " walls" : " floors");
                    double mean = 0;
                    for (double[] part : parts) {
                        // Patches are clumps, so one surface strays from the exact shares, but not far.
                        assertEquals(expected, part[i], 0.15, what);
                        mean += part[i] / parts.length;
                    }
                    assertEquals(expected, mean, 0.025, what + " on average");
                }
            }
        }
    }

    @Test void aBlockAlwaysGetsTheSameEntryWhateverTheOrderOfPlacing() {
        BuildPlan first = BuildPlan.mix("Greys", GREYS, List.of(40, 20, 20, 20), Style.FADE, 3, 1);
        BuildPlan again = BuildPlan.mix("Greys", GREYS, List.of(40, 20, 20, 20), Style.FADE, 3, 1);
        for (int x = -20; x < 20; x++) for (int y = 50; y < 70; y++) assertEquals(first.wanted(x, y, 5), again.wanted(x, y, 5));
        BuildPlan other = BuildPlan.mix("Greys", GREYS, List.of(40, 20, 20, 20), Style.FADE, 4, 1);
        boolean differs = false;
        for (int x = -20; x < 20 && !differs; x++) for (int y = 50; y < 70; y++) differs |= first.wanted(x, y, 5) != other.wanted(x, y, 5);
        assertTrue(differs, "a new layout seed lays the world out again");
    }

    @Test void aMixIsOrderedLikeItsPreviewWall() {
        BuildPlan plan = BuildPlan.mix("Greys", GREYS, List.of(55, 20, 20, 5), Style.PATCHES, 1, 0.5);
        assertEquals(List.of("test:light", "test:base", "test:dark", "test:accent"), plan.entries().stream().map(Entry::block).toList());
        assertEquals(List.of(20, 55, 20, 5), plan.weights());
        BuildPlan fading = BuildPlan.mix("Greys", GREYS, List.of(55, 20, 20, 5), Style.FADE, 1, 0.5);
        // Darkest-most-different first, then the base, then the lighter blocks.
        assertEquals("test:accent", fading.entries().getFirst().block());
        assertEquals("test:light", fading.entries().getLast().block());
    }

    @Test void aGradientBetweenTwoBlocksStretchesItsStepsToFit() {
        var steps = List.of(new Entry("a", 0x000000), new Entry("b", 0x555555), new Entry("c", 0xAAAAAA), new Entry("d", 0xFFFFFF));
        // 4 steps over 12 blocks, from y 60 up to y 71: each step 3 blocks thick.
        var span = new GradientSpan.Ends(new Point(5, 60, 5), new Point(5, 71, 5));
        BuildPlan plan = BuildPlan.gradient("Fade", steps, Style.BANDS, 1, span);
        for (int y = 60; y <= 71; y++) assertEquals((y - 60) / 3, plan.wanted(5, y, 5), "y " + y);
        // Anywhere on the wall at that height, and beyond either end.
        assertEquals(1, plan.wanted(-40, 64, 99));
        assertEquals(0, plan.wanted(5, 10, 5));
        assertEquals(3, plan.wanted(5, 200, 5));
        assertEquals(12, span.blocks());
    }

    @Test void aGradientCanRunAlongADiagonal() {
        var steps = List.of(new Entry("a", 0x000000), new Entry("b", 0xFFFFFF));
        BuildPlan plan = BuildPlan.gradient("Fade", steps, Style.BANDS, 1, new GradientSpan.Ends(new Point(0, 0, 0), new Point(9, 0, 9)));
        assertEquals(0, plan.wanted(0, 0, 0));
        assertEquals(1, plan.wanted(9, 0, 9));
        assertEquals(plan.wanted(2, 0, 7), plan.wanted(7, 0, 2), "blocks the same distance along the line match");
    }

    @Test void aGradientWithAStepThicknessCountsFromItsStart() {
        var steps = List.of(new Entry("a", 0x000000), new Entry("b", 0x777777), new Entry("c", 0xFFFFFF));
        BuildPlan plan = BuildPlan.gradient("Fade", steps, Style.BANDS, 1, new GradientSpan.Thickness(new Point(0, 80, 0), Direction.DOWN, 2));
        assertEquals(List.of(0, 0, 1, 1, 2, 2, 2), List.of(plan.wanted(3, 80, 3), plan.wanted(3, 79, 3), plan.wanted(3, 78, 3),
                plan.wanted(3, 77, 3), plan.wanted(3, 76, 3), plan.wanted(3, 75, 3), plan.wanted(3, 10, 3)));
        assertEquals(0, plan.wanted(0, 90, 0), "above the start stays on the first step");
        assertThrows(IllegalArgumentException.class, () -> new GradientSpan.Thickness(new Point(0, 0, 0), Direction.UP, 0));
        assertThrows(IllegalArgumentException.class, () -> new GradientSpan.Ends(new Point(1, 2, 3), new Point(1, 2, 3)));
    }

    @Test void aBlendedGradientOnlyMixesNeighbouringSteps() {
        var steps = List.of(new Entry("a", 0x000000), new Entry("b", 0x444444), new Entry("c", 0x888888), new Entry("d", 0xCCCCCC));
        var span = new GradientSpan.Thickness(new Point(0, 0, 0), Direction.EAST, 4);
        BuildPlan bands = BuildPlan.gradient("Fade", steps, Style.BANDS, 9, span);
        BuildPlan blend = BuildPlan.gradient("Fade", steps, Style.BLEND, 9, span);
        boolean mixed = false;
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 30; y++) {
                int difference = Math.abs(bands.wanted(x, y, 0) - blend.wanted(x, y, 0));
                assertTrue(difference <= 1, "x " + x + " y " + y);
                mixed |= difference == 1;
            }
        }
        assertTrue(mixed);
    }

    @Test void aGradientWaitsForItsStart() {
        BuildPlan plan = BuildPlan.gradient("Fade", List.of(new Entry("a", 0), new Entry("b", 0xFFFFFF)), Style.BANDS, 1, null);
        assertFalse(plan.pattern().ready());
        assertEquals(-1, plan.wanted(0, 0, 0));
        assertTrue(plan.withSpan(new GradientSpan.Thickness(new Point(0, 0, 0), Direction.UP, 1)).pattern().ready());
    }

    @Test void aGradientThatRepeatsABlockCountsItsStepsTogether() {
        var steps = List.of(new Entry("a", 0), new Entry("a", 0x101010), new Entry("b", 0xFFFFFF), new Entry("c", 0x808080));
        Map<String, Double> shares = BuildPlan.gradient("Fade", steps, Style.BANDS, 1, null).shares();
        assertEquals(0.5, shares.get("a"), 1e-9);
        assertEquals(0.25, shares.get("b"), 1e-9);
    }

    @Test void theWantedBlockIsPlacedWhileItLasts() {
        BuildPlan plan = BuildPlan.mix("Greys", GREYS, List.of(55, 20, 20, 5), Style.PATCHES, 1, 0.5);
        int dark = plan.entries().indexOf(new Entry("test:dark", 0x606060));
        assertEquals(new BuildStock.Pick(dark, false), BuildStock.choose(plan, dark, block -> 3));
    }

    @Test void aBlockThatRanOutGivesWayToTheClosestCarriedColor() {
        BuildPlan plan = BuildPlan.mix("Greys", GREYS, List.of(55, 20, 20, 5), Style.PATCHES, 1, 0.5);
        int dark = plan.entries().indexOf(new Entry("test:dark", 0x606060));
        int accent = plan.entries().indexOf(new Entry("test:accent", 0x404040));
        int base = plan.entries().indexOf(new Entry("test:base", 0x808080));
        // Without dark grey, the accent (#404040) and the base (#808080) are the candidates; the base is closer in OKLab.
        var pick = BuildStock.choose(plan, dark, block -> block.equals("test:dark") || block.equals("test:light") ? 0 : 10);
        assertTrue(pick.substituted());
        double toBase = ColorMath.toOkLab(0x808080).distance(ColorMath.toOkLab(0x606060));
        double toAccent = ColorMath.toOkLab(0x404040).distance(ColorMath.toOkLab(0x606060));
        assertEquals(toBase < toAccent ? base : accent, pick.entry());
        assertEquals(BuildStock.Pick.NONE, BuildStock.choose(plan, dark, block -> 0));
        assertEquals(BuildStock.Pick.NONE, BuildStock.choose(plan, -1, block -> 64));
    }

    @Test void lowStockFollowsHowMuchOfTheBuildABlockCovers() {
        BuildPlan plan = BuildPlan.mix("Greys", GREYS, List.of(50, 25, 20, 5), Style.PATCHES, 1, 0.5);
        Map<String, Integer> carried = Map.of("test:base", 20, "test:dark", 64, "test:light", 64, "test:accent", 4);
        var levels = BuildStock.levels(plan, block -> carried.getOrDefault(block, 0));
        // 20 base blocks at 50% last 40 placements: low. 4 accents at 5% last 80: not low, though there are fewer of them.
        assertEquals("test:base", levels.getFirst().block());
        assertEquals(40, levels.getFirst().placements());
        assertTrue(levels.getFirst().low());
        var accent = levels.stream().filter(level -> level.block().equals("test:accent")).findFirst().orElseThrow();
        assertEquals(80, accent.placements());
        assertFalse(accent.low());
        var none = BuildStock.levels(plan, block -> block.equals("test:dark") ? 0 : 64).getFirst();
        assertTrue(none.out());
        assertEquals("test:dark", none.block());
    }
}
