package dev.observatory.spawner;

import java.util.function.DoubleBinaryOperator;

/**
 * Where a placed spawner's random attempts land, as exact shares of all attempts.
 *
 * <p>Minecraft 1.21.1 {@code BaseSpawner} picks each attempt at
 * {@code block + 0.5 + (nextDouble() - nextDouble()) * spawnRange} on X and Z, and at
 * {@code block + nextInt(3) - 1} for the feet height. The difference of two uniform draws has a
 * triangular density, so attempts cluster near the spawner's column and thin out toward the edge.
 * Coordinates here are relative to the spawner block's minimum corner, so the spawner's own column
 * is offset 0. Pure arithmetic: no game classes, shared by the server check and the client readout.
 */
public final class AttemptSpread {
    /** Feet heights an attempt can use, relative to the spawner block, each with the same share. */
    public static final int LOWEST = -1;
    public static final int HIGHEST = 1;
    public static final double HEIGHT_SHARE = 1.0 / 3.0;

    private AttemptSpread() {}

    /**
     * The share of attempts whose relative coordinate falls in {@code [from, to)} along one axis.
     * A range of 0 puts every attempt at 0.5; a negative range is not modelled and gives 0.
     */
    public static double axisShare(double from, double to, int range) {
        if (range < 0 || !(to > from)) return 0;
        if (range == 0) return from <= 0.5 && 0.5 < to ? 1 : 0;
        return cumulative((to - 0.5) / range) - cumulative((from - 0.5) / range);
    }

    /** The share of attempts landing in the block column {@code offset} blocks from the spawner on one axis. */
    public static double cellShare(int offset, int range) {
        return axisShare(offset, offset + 1.0, range);
    }

    /** The share of all attempts landing in one block, feet height included. Zero outside the attempt volume. */
    public static double blockShare(int dx, int dy, int dz, int range) {
        if (dy < LOWEST || dy > HIGHEST) return 0;
        return cellShare(dx, range) * cellShare(dz, range) * HEIGHT_SHARE;
    }

    /** The furthest block offset an attempt can reach on X or Z; -1 when nothing is modelled. */
    public static int reach(int range) {
        return range < 0 ? -1 : range;
    }

    /**
     * Splits one block column into {@code samples} equal strips along an axis: the share of attempts in each
     * strip and the strip's midpoint, relative to the spawner block. Strips no attempt reaches get share 0.
     */
    public static Strips strips(int offset, int range, int samples) {
        if (samples < 1) throw new IllegalArgumentException("At least one strip is needed");
        var cuts = new double[samples - 1];
        for (int i = 1; i < samples; i++) cuts[i - 1] = (double) i / samples;
        return strips(offset, range, cuts);
    }

    /**
     * Splits one block column at the given fractions of the block, each strictly between 0 and 1 and in
     * increasing order. A caller that cuts wherever a test's answer can change samples each piece exactly.
     */
    public static Strips strips(int offset, int range, double[] cuts) {
        return strips(offset, cuts, (from, to) -> axisShare(from, to, range));
    }

    /**
     * Splits one block column at {@code cuts}, as {@link #strips(int, int, double[])} does, with each strip's
     * share given by {@code share} over its absolute range {@code [offset + from, offset + to)}. Lets another
     * random draw, such as an enderman's even spread, reuse the same exact cutting.
     */
    public static Strips strips(int offset, double[] cuts, DoubleBinaryOperator share) {
        var shares = new double[cuts.length + 1];
        var points = new double[cuts.length + 1];
        double previous = 0;
        for (int i = 0; i <= cuts.length; i++) {
            double next = i < cuts.length ? cuts[i] : 1;
            if (!(next > previous) || next > 1) throw new IllegalArgumentException("Cuts must increase within the block");
            shares[i] = share.applyAsDouble(offset + previous, offset + next);
            points[i] = offset + (previous + next) / 2;
            previous = next;
        }
        return new Strips(shares, points);
    }

    /** Strip shares and midpoints along one axis of one block column. */
    public record Strips(double[] shares, double[] points) {
        public int size() { return shares.length; }
        public double total() {
            double sum = 0;
            for (double share : shares) sum += share;
            return sum;
        }
    }

    /** Distribution function of {@code u1 - u2} for two independent uniform draws on [0, 1). */
    static double cumulative(double t) {
        if (t <= -1) return 0;
        if (t >= 1) return 1;
        return t <= 0 ? (1 + t) * (1 + t) / 2 : 1 - (1 - t) * (1 - t) / 2;
    }
}
