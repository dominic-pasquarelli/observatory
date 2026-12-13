package dev.observatory.spawner;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Attempt shares against the engine's own position formula replayed with a seeded random. */
class AttemptSpreadTest {
    @Test
    void sharesMatchTheEnginePositionFormula() {
        var random = new Random(11);
        for (int range : new int[] {1, 2, 4, 7}) {
            int width = 2 * range + 1;
            var counts = new long[width];
            int draws = 2_000_000;
            for (int i = 0; i < draws; i++) {
                // BaseSpawner: block + (nextDouble() - nextDouble()) * spawnRange + 0.5, relative to the block.
                double x = (random.nextDouble() - random.nextDouble()) * range + 0.5;
                counts[(int) Math.floor(x) + range]++;
            }
            for (int offset = -range; offset <= range; offset++) {
                double seen = (double) counts[offset + range] / draws;
                assertEquals(AttemptSpread.cellShare(offset, range), seen, 0.0015,
                        "Range " + range + ", column " + offset);
            }
        }
    }

    @Test
    void everyAttemptLandsInsideTheReach() {
        for (int range = 0; range <= 12; range++) {
            double total = 0;
            for (int offset = -range - 3; offset <= range + 3; offset++) {
                double share = AttemptSpread.cellShare(offset, range);
                if (Math.abs(offset) > AttemptSpread.reach(range)) assertEquals(0, share, "Beyond reach at range " + range);
                total += share;
            }
            assertEquals(1, total, 1e-12, "Range " + range);
        }
    }

    @Test
    void attemptsClusterOnTheSpawnersColumn() {
        // Range 4: the centre column holds 1 - 0.875^2 of attempts, an edge column only the last half block.
        assertEquals(0.234375, AttemptSpread.cellShare(0, 4), 1e-12);
        assertEquals(1.0 / 128, AttemptSpread.cellShare(4, 4), 1e-12);
        assertEquals(AttemptSpread.cellShare(-3, 4), AttemptSpread.cellShare(3, 4), 1e-12);
        assertEquals(1, AttemptSpread.cellShare(0, 0));
        assertEquals(0, AttemptSpread.cellShare(0, -1), "A negative range is not modelled");
    }

    @Test
    void stripsDivideAColumnWithoutLosingShare() {
        for (int range = 1; range <= 6; range++) {
            for (int offset = -range; offset <= range; offset++) {
                var strips = AttemptSpread.strips(offset, range, 4);
                assertEquals(AttemptSpread.cellShare(offset, range), strips.total(), 1e-12);
            }
        }
        var edge = AttemptSpread.strips(4, 4, 4);
        assertTrue(edge.shares()[0] > 0 && edge.shares()[1] > 0, "The reachable half of an edge column");
        assertEquals(0, edge.shares()[2] + edge.shares()[3], 1e-15, "Beyond 0.5 + range nothing lands");
    }

    @Test
    void unevenCutsKeepTheShareAndSampleEachPieceMiddle() {
        var even = AttemptSpread.strips(-2, 4, 4);
        var cut = AttemptSpread.strips(-2, 4, new double[] {0.25, 0.5, 0.75});
        assertArrayEquals(even.shares(), cut.shares(), 0);
        assertArrayEquals(even.points(), cut.points(), 0);
        var edges = AttemptSpread.strips(3, 4, new double[] {0.3, 0.7});
        assertEquals(AttemptSpread.cellShare(3, 4), edges.total(), 1e-12);
        assertArrayEquals(new double[] {3.15, 3.5, 3.85}, edges.points(), 1e-12);
        assertEquals(1, AttemptSpread.strips(0, 2, new double[0]).size());
        assertThrows(IllegalArgumentException.class, () -> AttemptSpread.strips(0, 2, new double[] {0.5, 0.5}));
        assertThrows(IllegalArgumentException.class, () -> AttemptSpread.strips(0, 2, new double[] {0.6, 0.4}));
        assertThrows(IllegalArgumentException.class, () -> AttemptSpread.strips(0, 2, new double[] {1}));
    }

    @Test
    void blockShareSplitsFeetHeightsEvenly() {
        double total = 0;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) total += AttemptSpread.blockShare(dx, dy, dz, 3);
            }
        }
        assertEquals(1, total, 1e-12);
        assertEquals(0, AttemptSpread.blockShare(0, 2, 0, 3));
    }
}
