package dev.observatory.wander;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The wander odds against a step-by-step replay of the engine's best-of-ten loop, and the
 * area average against starts counted one by one.
 */
class WanderGridTest {
    private static final double EXACT = 1e-12;

    /** The engine's loop as a chain over tries: after each try, the chance each target is held. */
    private static double[] replay(double[] chance, float[] score, double nothing) {
        int n = chance.length;
        var held = new double[n + 1]; // last entry: nothing held yet
        held[n] = 1;
        for (int k = 0; k < PickOdds.TRIES; k++) {
            var next = new double[n + 1];
            for (int h = 0; h <= n; h++) {
                if (held[h] == 0) continue;
                next[h] += held[h] * nothing;
                for (int c = 0; c < n; c++) {
                    boolean better = h == n || score[c] > score[h];
                    next[better ? c : h] += held[h] * chance[c];
                }
            }
            held = next;
        }
        return held;
    }

    @Test
    void bestOfTenMatchesTheEngineLoop() {
        var random = new Random(7);
        for (int round = 0; round < 200; round++) {
            int n = 1 + random.nextInt(6);
            var weights = new double[n + 1];
            double total = 0;
            for (int i = 0; i <= n; i++) total += weights[i] = random.nextInt(4) == 0 ? 0 : random.nextDouble();
            if (total == 0) continue;
            var chance = new double[n];
            for (int i = 0; i < n; i++) chance[i] = weights[i] / total;
            double nothing = weights[n] / total;
            var score = new float[n];
            for (int i = 0; i < n; i++) score[i] = random.nextInt(3); // ties are common, as in the game
            double[] expected = replay(chance, score, nothing);
            double[] picked = PickOdds.picked(chance, score, nothing);
            for (int i = 0; i < n; i++) assertEquals(expected[i], picked[i], EXACT, "target " + i);
            assertEquals(expected[n], PickOdds.none(nothing), EXACT, "no pick");
        }
    }

    @Test
    void equalScoresKeepTheFirstValidCandidate() {
        // A villager scores every spot 0, so the pick is simply the first candidate that is anything.
        double[] picked = PickOdds.picked(new double[] {0.1, 0.3}, new float[] {0, 0}, 0.6);
        double first = (1 - Math.pow(0.6, 10)) / (1 - 0.6);
        assertEquals(0.1 * first, picked[0], EXACT);
        assertEquals(0.3 * first, picked[1], EXACT);
    }

    /** A 5 x 9 x 5 region, h = 1 and v = 2, with every outcome drawn at random. */
    private static WanderGrid randomGrid(Random random, float[] score) {
        int sx = 5, sy = 9, sz = 5;
        var outcome = new int[sx * sy * sz];
        for (int i = 0; i < outcome.length; i++) {
            int roll = random.nextInt(score.length + 2);
            outcome[i] = roll < score.length ? roll : roll == score.length ? WanderGrid.NOTHING : WanderGrid.UNKNOWN;
        }
        return new WanderGrid(10, 60, -3, sx, sy, sz, outcome, score);
    }

    @Test
    void areaIsTheAverageOfEveryStart() {
        var random = new Random(11);
        for (int round = 0; round < 40; round++) {
            var score = new float[1 + random.nextInt(5)];
            for (int i = 0; i < score.length; i++) score[i] = random.nextInt(3) - 1;
            WanderGrid grid = randomGrid(random, score);
            int h = 1, v = 2;
            var starts = new java.util.ArrayList<int[]>();
            for (int x = 11; x <= 13; x++) {
                for (int y = 62; y <= 66; y++) {
                    for (int z = -2; z <= 0; z++) if (random.nextBoolean()) starts.add(new int[] {x, y, z});
                }
            }
            if (starts.isEmpty()) continue;
            var expected = new double[score.length];
            double none = 0, unknown = 0;
            var packed = new int[starts.size() * 3];
            for (int s = 0; s < starts.size(); s++) {
                int[] at = starts.get(s);
                System.arraycopy(at, 0, packed, 3 * s, 3);
                WanderGrid.Pick pick = grid.next(at[0], at[1], at[2], h, v);
                for (int t = 0; t < score.length; t++) expected[t] += pick.odds()[t] / starts.size();
                none += pick.none() / starts.size();
                unknown += pick.unknown() / starts.size();
            }
            WanderGrid.Area area = grid.area(packed, h, v);
            for (int t = 0; t < score.length; t++) assertEquals(expected[t], area.pull()[t], 1e-9, "target " + t);
            assertEquals(none, area.none(), 1e-9);
            assertEquals(unknown, area.unknown(), 1e-9);
            assertEquals(starts.size(), area.starts());
        }
    }

    @Test
    void aSpotOnADeepColumnCatchesEveryBuriedSample() {
        // One column of a 1 x 15 x 1 region, as the engine maps it, from a start with v = 7. A
        // spot on solid ground 6 blocks deep takes its own sample and the 6 buried below it. A
        // spot on a 1-thick ledge over air takes only its own: the ledge block's sample has no
        // solid floor under it, so the engine drops it.
        var outcome = new int[15];
        java.util.Arrays.fill(outcome, WanderGrid.NOTHING);
        for (int y = 1; y <= 7; y++) outcome[y] = 0; // ground y = 0..6, spot at y = 7
        outcome[10] = 1; // ledge at y = 9, spot at y = 10
        var grid = new WanderGrid(0, 0, 0, 1, 15, 1, outcome, new float[] {0, 0});
        WanderGrid.Pick pick = grid.next(0, 7, 0, 0, 7);
        assertEquals(7 * pick.odds()[1], pick.odds()[0], EXACT);
    }

    @Test
    void startsMustKeepTheirBoxInsideTheRegion() {
        WanderGrid grid = randomGrid(new Random(3), new float[] {0});
        assertThrows(IllegalArgumentException.class, () -> grid.next(10, 62, -3, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> grid.area(new int[] {14, 64, -1}, 1, 2));
    }
}
