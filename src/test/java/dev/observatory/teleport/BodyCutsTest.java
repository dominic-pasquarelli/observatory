package dev.observatory.teleport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Between two cuts, a body of the given half width overlaps the same whole blocks and the same entity
 * boxes wherever it stands. Checked by brute force over many positions per piece.
 */
class BodyCutsTest {
    private static final double HALF = 0.3; // the enderman's 0.6-wide body

    /** Bit set of the block columns -2..2 (relative to the column) a body at {@code x} overlaps, plus the box. */
    private static int overlaps(double x, double boxMin, double boxMax) {
        double min = x - HALF, max = x + HALF;
        int bits = 0;
        for (int block = -2; block <= 2; block++) if (max > block && min < block + 1) bits |= 1 << (block + 2);
        if (max > boxMin && min < boxMax) bits |= 1 << 8;
        return bits;
    }

    @Test
    void piecesBetweenCutsHaveOneAnswerForBlocksAndABox() {
        var random = new Random(3);
        for (int trial = 0; trial < 200; trial++) {
            double boxMin = -1.5 + random.nextDouble() * 3, boxMax = boxMin + 0.2 + random.nextDouble() * 1.5;
            double[] cuts = new BodyCuts(HALF, false).box(boxMin, boxMax, HALF, 0).toArray();
            double previous = 0;
            for (int i = 0; i <= cuts.length; i++) {
                double next = i < cuts.length ? cuts[i] : 1;
                int answer = overlaps((previous + next) / 2, boxMin, boxMax);
                for (int sample = 0; sample < 50; sample++) {
                    double x = previous + (next - previous) * (0.001 + 0.998 * random.nextDouble());
                    assertEquals(answer, overlaps(x, boxMin, boxMax), "Trial " + trial + " at " + x);
                }
                previous = next;
            }
        }
    }

    @Test
    void theBodyEdgesCutAFullBlockColumnAtThreeTenthsAndSevenTenths() {
        assertArrayEquals(new double[] {0.3, 0.7}, new BodyCuts(HALF, false).toArray(), 1e-12);
    }

    @Test
    void partialShapesAddQuarters() {
        assertArrayEquals(new double[] {0.25, 0.3, 0.5, 0.7, 0.75}, new BodyCuts(HALF, true).toArray(), 1e-12);
    }

    @Test
    void aCrowdFallsBackToSixteenths() {
        var cuts = new BodyCuts(HALF, true);
        for (int i = 0; i < 10; i++) cuts.box(0.31 + i * 0.02, 0.32 + i * 0.02, HALF, 0);
        double[] even = cuts.toArray();
        assertEquals(15, even.length);
        for (int i = 0; i < even.length; i++) assertEquals((i + 1) / 16.0, even[i], 1e-12);
        assertTrue(even.length <= BodyCuts.MAX_CUTS);
    }
}
