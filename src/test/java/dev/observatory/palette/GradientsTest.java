package dev.observatory.palette;

import static dev.observatory.palette.SwatchIndexTest.block;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class GradientsTest {
    @Test void startsAndEndsOnTheStopsExactly() {
        List<Integer> ramp = Gradients.ramp(List.of(0xFF0000, 0x00FF00, 0x0000FF), 7);
        assertEquals(7, ramp.size());
        assertEquals(0xFF0000, ramp.getFirst());
        assertEquals(0x0000FF, ramp.getLast());
        // Six gaps over two segments put step 3 on the middle stop.
        assertTrue(Gradients.landsOnEveryStop(3, 7));
        assertTrue(ColorMath.deltaE(ramp.get(3), 0x00FF00) < 0.5);
        assertFalse(Gradients.landsOnEveryStop(3, 6));
    }

    @Test void stepsAreEvenInPerceivedLightness() {
        List<Integer> ramp = Gradients.ramp(List.of(0x000000, 0xFFFFFF), 5);
        for (int i = 0; i < ramp.size(); i++) {
            assertEquals(i * 0.25, ColorMath.toOkLab(ramp.get(i)).l(), 0.01, ColorMath.hex(ramp.get(i)));
        }
    }

    @Test void refusesImpossibleStopAndStepCounts() {
        assertThrows(IllegalArgumentException.class, () -> Gradients.ramp(List.of(0xFFFFFF), 4));
        assertThrows(IllegalArgumentException.class, () -> Gradients.ramp(List.of(1, 2, 3), 2));
        assertThrows(IllegalArgumentException.class, () -> Gradients.ramp(List.of(1, 2), Gradients.MAX_STEPS + 1));
        assertThrows(IllegalArgumentException.class,
                () -> Gradients.ramp(List.of(1, 2, 3, 4, 5, 6, 7), Gradients.MAX_STEPS));
    }

    @Test void usingEachBlockOnceBeatsTakingTheNearestBlockStepByStep() {
        // Both steps are close to "shared". Taking the nearest block in order gives it to the first
        // step and leaves the second with a poor match; the optimal choice swaps them.
        var index = new SwatchIndex(List.of(
                block("test:shared", 0x808080, Trait.FULL_BLOCK),
                block("test:near_first", 0x6E6E6E, Trait.FULL_BLOCK),
                block("test:far", 0xFFFFFF, Trait.FULL_BLOCK)));
        var result = Gradients.match(index, List.of(0x777777, 0x8A8A8A), 2, SwatchFilter.DEFAULT, true);
        assertTrue(result.eachOnce());
        assertEquals(List.of("test:near_first", "test:shared"),
                result.steps().stream().map(match -> match.swatch().block()).toList());
    }

    @Test void neverRepeatsABlockWhenAskedToUseEachOnce() {
        var swatches = new ArrayList<BlockSwatch>();
        var random = new Random(7);
        for (int i = 0; i < 60; i++) swatches.add(block("test:b" + i, random.nextInt(0x1000000), Trait.FULL_BLOCK));
        var index = new SwatchIndex(swatches);
        var result = Gradients.match(index, List.of(0x101040, 0xE0C080, 0x40A040), 21, SwatchFilter.DEFAULT, true);
        assertTrue(result.eachOnce());
        assertEquals(21, result.steps().size());
        assertEquals(21, new HashSet<>(result.steps().stream().map(Match::swatch).toList()).size());
    }

    @Test void fallsBackToRepeatsWhenTooFewBlocksPassTheFilter() {
        var index = new SwatchIndex(List.of(
                block("test:black", 0x000000, Trait.FULL_BLOCK),
                block("test:white", 0xFFFFFF, Trait.FULL_BLOCK)));
        var result = Gradients.match(index, List.of(0x000000, 0xFFFFFF), 5, SwatchFilter.DEFAULT, true);
        assertFalse(result.eachOnce());
        assertEquals(5, result.steps().size());
        assertEquals(List.of(), Gradients.match(SwatchIndex.EMPTY, List.of(0, 0xFFFFFF), 3, SwatchFilter.DEFAULT, false)
                .steps());
    }

    @Test void assignmentMatchesExhaustiveSearch() {
        var random = new Random(11);
        for (int trial = 0; trial < 200; trial++) {
            int rows = 1 + random.nextInt(5), columns = rows + random.nextInt(4);
            double[][] cost = new double[rows][columns];
            for (double[] row : cost) {
                for (int j = 0; j < columns; j++) row[j] = random.nextInt(20) / 4.0;
            }
            int[] chosen = Assignment.solve(cost);
            assertEquals(rows, chosen.length);
            assertEquals(rows, java.util.Arrays.stream(chosen).distinct().count());
            assertEquals(best(cost, 0, new boolean[columns]), total(cost, chosen), 1e-9);
        }
        assertArrayEquals(new int[0], Assignment.solve(new double[0][0]));
    }

    private static double total(double[][] cost, int[] chosen) {
        double sum = 0;
        for (int i = 0; i < chosen.length; i++) sum += cost[i][chosen[i]];
        return sum;
    }

    private static double best(double[][] cost, int row, boolean[] used) {
        if (row == cost.length) return 0;
        double best = Double.POSITIVE_INFINITY;
        for (int j = 0; j < used.length; j++) {
            if (used[j]) continue;
            used[j] = true;
            best = Math.min(best, cost[row][j] + best(cost, row + 1, used));
            used[j] = false;
        }
        return best;
    }

    @Test void aPinnedStepKeepsItsBlockAndTheOthersAvoidIt() {
        var index = new SwatchIndex(List.of(
                block("test:dark", 0x202020, Trait.FULL_BLOCK),
                block("test:mid", 0x808080, Trait.FULL_BLOCK),
                block("test:mid_twin", 0x828282, Trait.FULL_BLOCK),
                block("test:light", 0xE0E0E0, Trait.FULL_BLOCK),
                block("test:slab", 0xFF00FF)));
        var stops = List.of(0x202020, 0xE0E0E0);
        var free = Gradients.match(index, stops, 3, SwatchFilter.DEFAULT, true);
        assertEquals("test:mid", free.steps().get(1).swatch().block());
        // Pinning the middle block to the first step moves the middle step to its twin.
        var pinned = Gradients.match(index, stops, 3, SwatchFilter.DEFAULT, true, java.util.Map.of(0, "test:mid"));
        assertEquals(List.of("test:mid", "test:mid_twin", "test:light"),
                pinned.steps().stream().map(match -> match.swatch().block()).toList());
        assertTrue(pinned.eachOnce());
        assertTrue(pinned.steps().getFirst().deltaE() > 20);
        // A pin holds even for a block the filter would never suggest, and out-of-range or unknown pins are ignored.
        var odd = Gradients.match(index, stops, 3, SwatchFilter.DEFAULT, true,
                java.util.Map.of(2, "test:slab", 7, "test:dark", 1, "test:missing"));
        assertEquals(List.of("test:dark", "test:mid", "test:slab"),
                odd.steps().stream().map(match -> match.swatch().block()).toList());
    }

    @Test void pinningTheSameBlockTwiceReportsTheRepeat() {
        var index = new SwatchIndex(List.of(
                block("test:dark", 0x202020, Trait.FULL_BLOCK),
                block("test:light", 0xE0E0E0, Trait.FULL_BLOCK),
                block("test:mid", 0x808080, Trait.FULL_BLOCK)));
        var result = Gradients.match(index, List.of(0x202020, 0xE0E0E0), 3, SwatchFilter.DEFAULT, true,
                java.util.Map.of(0, "test:mid", 2, "test:mid"));
        assertFalse(result.eachOnce());
        assertEquals(3, result.steps().size());
    }

    @Test void alternativesAreTheNextClosestBlocksNotAlreadyInUse() {
        var index = new SwatchIndex(List.of(
                block("test:a", 0x808080, Trait.FULL_BLOCK),
                block("test:b", 0x858585, Trait.FULL_BLOCK),
                block("test:c", 0x909090, Trait.FULL_BLOCK)));
        var found = Gradients.alternatives(index, 0x808080, SwatchFilter.DEFAULT, 5, java.util.Set.of("test:a"));
        assertEquals(List.of("test:b", "test:c"), found.stream().map(match -> match.swatch().block()).toList());
    }
}
