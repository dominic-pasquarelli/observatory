package dev.observatory.teleport;

import java.util.HashMap;
import java.util.Map;

/**
 * Adds up the shares of teleport draws by outcome and by the block the feet would land in. Pure
 * arithmetic: no game classes.
 */
public final class LandingTally {
    /** What one draw does. Kept in the order the engine's tests fail. */
    public enum Outcome {
        /** The enderman lands. */
        LANDED,
        /** No block that blocks motion under the draw before the bottom of the world. */
        NO_FLOOR,
        /** The first block under the draw holds water. */
        WATER_FLOOR,
        /** The body would overlap a block, a solid entity such as a boat, or the world border. */
        BLOCKED,
        /** The body would touch a fluid. */
        LIQUID,
        /** The draw reaches a chunk that isn't loaded, or deeper than the check follows. */
        UNKNOWN
    }

    /** Bit for each failed outcome that ended at a landing spot. */
    public static final int FAILED_BLOCKED = 1, FAILED_LIQUID = 1 << 1;

    /** The share that landed and the share that failed at one block, and how it failed. */
    public static final class Spot {
        private double landed, failed;
        private int failures;

        public double landed() { return landed; }
        public double failed() { return failed; }
        public int failures() { return failures; }
    }

    /** A landing block. */
    public record Key(int x, int y, int z) {}

    private final double[] totals = new double[Outcome.values().length];
    private final Map<Key, Spot> spots = new HashMap<>();

    /** Records {@code share} of all draws with this outcome, at {@code spot} or at no block (null). */
    public void add(Outcome outcome, Key spot, double share) {
        if (!(share > 0)) return;
        totals[outcome.ordinal()] += share;
        if (spot == null) return;
        if (outcome != Outcome.LANDED && outcome != Outcome.BLOCKED && outcome != Outcome.LIQUID) return;
        Spot held = spots.computeIfAbsent(spot, key -> new Spot());
        if (outcome == Outcome.LANDED) {
            held.landed += share;
        } else {
            held.failed += share;
            held.failures |= outcome == Outcome.BLOCKED ? FAILED_BLOCKED : FAILED_LIQUID;
        }
    }

    /** The share of all draws with this outcome. */
    public double total(Outcome outcome) { return totals[outcome.ordinal()]; }

    /** Every landing block with a share. */
    public Map<Key, Spot> spots() { return spots; }

    /** The sum of every outcome's share: 1 once every draw is counted. */
    public double counted() {
        double sum = 0;
        for (double total : totals) sum += total;
        return sum;
    }

    /**
     * The chance that {@code tries} draws in a row all fail, as when a projectile hits an enderman and it
     * tries up to 64 teleports. Draws whose result is unknown count as failures, so this is the upper bound;
     * with {@code unknownLands} they count as landings, the lower bound.
     */
    public double allFail(int tries, boolean unknownLands) {
        double landed = total(Outcome.LANDED) + (unknownLands ? total(Outcome.UNKNOWN) : 0);
        return Math.pow(Math.max(0, 1 - Math.min(1, landed)), tries);
    }
}
