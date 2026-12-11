package dev.observatory.wander;

import java.util.Arrays;
import java.util.TreeSet;

/**
 * Where every random sample point in a region sends a mob's wander pick, and the exact odds
 * that follow. Pure: no Minecraft classes, so it can run off the server thread.
 *
 * <p>Minecraft draws each wander candidate as a random offset from the mob's block, uniform
 * over a box {@code 2h+1} blocks wide and {@code 2v+1} tall, and maps it to a target or to
 * nothing: buried points move up to the surface, and points that aren't a safe standing spot
 * are dropped. The caller records that mapping for every point once ({@link #outcome}); the
 * odds then need only counting, because the mapping doesn't depend on where the mob stands.
 *
 * <p>Outcomes are a target index, {@link #NOTHING}, or {@link #UNKNOWN} for a point that needs
 * an unloaded chunk. Unknown points count as nothing in the odds and are reported apart.
 */
public final class WanderGrid {
    public static final int NOTHING = -1;
    public static final int UNKNOWN = -2;

    private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
    private final int[] outcome;
    private final float[] score;

    /**
     * @param outcome one entry per point, indexed by {@link #index}; kept, not copied
     * @param score the mob's score for each target index; kept, not copied
     */
    public WanderGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, int[] outcome, float[] score) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) throw new IllegalArgumentException("empty region");
        if (outcome.length != sizeX * sizeY * sizeZ) throw new IllegalArgumentException("one outcome per point");
        for (int value : outcome) {
            if (value < UNKNOWN || value >= score.length) throw new IllegalArgumentException("outcome out of range");
        }
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.outcome = outcome;
        this.score = score;
    }

    public int targets() { return score.length; }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x < minX + sizeX && y >= minY && y < minY + sizeY && z >= minZ && z < minZ + sizeZ;
    }

    public int index(int x, int y, int z) { return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX); }

    /** Whether a start's whole sample box lies in the region. */
    public boolean fits(int x, int y, int z, int h, int v) {
        return contains(x - h, y - v, z - h) && contains(x + h, y + v, z + h);
    }

    /** Every target's chance of being the pick from one start; {@code none} is no pick at all. */
    public record Pick(double[] odds, double none, double unknown) {}

    /** The odds of the next pick for a mob standing at a block, with sample half-sizes h and v. */
    public Pick next(int x, int y, int z, int h, int v) {
        requireFits(x, y, z, h, v);
        var counts = new int[score.length];
        int nothing = 0, unknown = 0;
        for (int dy = -v; dy <= v; dy++) {
            for (int dz = -h; dz <= h; dz++) {
                int row = index(x - h, y + dy, z + dz);
                for (int i = 0; i <= 2 * h; i++) {
                    int value = outcome[row + i];
                    if (value >= 0) counts[value]++;
                    else {
                        nothing++;
                        if (value == UNKNOWN) unknown++;
                    }
                }
            }
        }
        double samples = samples(h, v);
        var chance = new double[score.length];
        for (int i = 0; i < counts.length; i++) chance[i] = counts[i] / samples;
        double none = nothing / samples;
        return new Pick(PickOdds.picked(chance, score, none), PickOdds.none(none), unknown / samples);
    }

    /**
     * The odds averaged over many starts. {@code pull} is each target's chance of being the pick
     * from a start drawn evenly from {@code starts}: where wanders anywhere in the space lead.
     */
    public record Area(double[] pull, double none, double unknown, int starts) {}

    /**
     * @param starts x, y, z triples of standing blocks, each start's sample box inside the region
     */
    public Area area(int[] starts, int h, int v) {
        if (starts.length % 3 != 0) throw new IllegalArgumentException("starts are x, y, z triples");
        int count = starts.length / 3;
        var pull = new double[score.length];
        if (count == 0) return new Area(pull, 0, 0, 0);
        int[] at = new int[count];
        for (int i = 0; i < count; i++) {
            int x = starts[3 * i], y = starts[3 * i + 1], z = starts[3 * i + 2];
            requireFits(x, y, z, h, v);
            at[i] = index(x, y, z);
        }
        double samples = samples(h, v);
        int volume = outcome.length;
        var indicator = new int[volume];
        for (int i = 0; i < volume; i++) indicator[i] = outcome[i] >= 0 ? 1 : 0;
        int[] valid = prefix(indicator);
        for (int i = 0; i < volume; i++) indicator[i] = outcome[i] == UNKNOWN ? 1 : 0;
        int[] unknownPrefix = prefix(indicator);
        var nothing = new double[count];
        double none = 0, unknown = 0;
        for (int i = 0; i < count; i++) {
            nothing[i] = (samples - boxSum(valid, at[i], h, v)) / samples;
            none += PickOdds.none(nothing[i]);
            unknown += boxSum(unknownPrefix, at[i], h, v) / samples;
        }

        // Scores from lowest to highest. At each, a start's weight needs the points in its box
        // scoring less and at most the same, kept as running counts.
        var levels = new TreeSet<Float>();
        for (float value : score) levels.add(value);
        Arrays.fill(indicator, 0);
        int[] below = prefix(indicator);
        var weight = new double[volume];
        for (float level : levels) {
            for (int i = 0; i < volume; i++) {
                int target = outcome[i];
                if (target >= 0 && Float.compare(score[target], level) == 0) indicator[i] = 1;
            }
            int[] atMost = prefix(indicator);
            Arrays.fill(weight, 0);
            for (int i = 0; i < count; i++) {
                double lower = nothing[i] + boxSum(below, at[i], h, v) / samples;
                double upper = nothing[i] + boxSum(atMost, at[i], h, v) / samples;
                weight[at[i]] += PickOdds.weight(lower, upper);
            }
            double[] starting = prefix(weight);
            // A point lies in a start's box exactly when the start lies in the point's box.
            for (int i = 0; i < volume; i++) {
                int target = outcome[i];
                if (target >= 0 && Float.compare(score[target], level) == 0) pull[target] += boxSum(starting, i, h, v) / samples;
            }
            below = atMost;
        }
        for (int i = 0; i < pull.length; i++) pull[i] /= count;
        return new Area(pull, none / count, unknown / count, count);
    }

    private static double samples(int h, int v) { return (2.0 * h + 1) * (2.0 * h + 1) * (2.0 * v + 1); }

    private void requireFits(int x, int y, int z, int h, int v) {
        if (h < 0 || v < 0) throw new IllegalArgumentException("negative sample box");
        if (!fits(x, y, z, h, v)) throw new IllegalArgumentException("sample box leaves the region");
    }

    private int[] prefix(int[] values) {
        int px = sizeX + 1, pz = sizeZ + 1;
        var sum = new int[px * pz * (sizeY + 1)];
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                int row = (y * sizeZ + z) * sizeX;
                for (int x = 0; x < sizeX; x++) {
                    int at = ((y + 1) * pz + z + 1) * px + x + 1;
                    sum[at] = values[row + x] + sum[at - 1] + sum[at - px] + sum[at - px * pz]
                            - sum[at - px - 1] - sum[at - px * pz - 1] - sum[at - px * pz - px] + sum[at - px * pz - px - 1];
                }
            }
        }
        return sum;
    }

    private double[] prefix(double[] values) {
        int px = sizeX + 1, pz = sizeZ + 1;
        var sum = new double[px * pz * (sizeY + 1)];
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                int row = (y * sizeZ + z) * sizeX;
                for (int x = 0; x < sizeX; x++) {
                    int at = ((y + 1) * pz + z + 1) * px + x + 1;
                    sum[at] = values[row + x] + sum[at - 1] + sum[at - px] + sum[at - px * pz]
                            - sum[at - px - 1] - sum[at - px * pz - 1] - sum[at - px * pz - px] + sum[at - px * pz - px - 1];
                }
            }
        }
        return sum;
    }

    /** The sum over the box of half-sizes h, v around a point, clipped to the region. */
    private int boxSum(int[] sum, int index, int h, int v) {
        int[] c = corners(index, h, v);
        int px = sizeX + 1, pz = sizeZ + 1;
        return sum[(c[3] * pz + c[5]) * px + c[1]] - sum[(c[2] * pz + c[5]) * px + c[1]]
                - sum[(c[3] * pz + c[4]) * px + c[1]] - sum[(c[3] * pz + c[5]) * px + c[0]]
                + sum[(c[2] * pz + c[4]) * px + c[1]] + sum[(c[2] * pz + c[5]) * px + c[0]]
                + sum[(c[3] * pz + c[4]) * px + c[0]] - sum[(c[2] * pz + c[4]) * px + c[0]];
    }

    private double boxSum(double[] sum, int index, int h, int v) {
        int[] c = corners(index, h, v);
        int px = sizeX + 1, pz = sizeZ + 1;
        return sum[(c[3] * pz + c[5]) * px + c[1]] - sum[(c[2] * pz + c[5]) * px + c[1]]
                - sum[(c[3] * pz + c[4]) * px + c[1]] - sum[(c[3] * pz + c[5]) * px + c[0]]
                + sum[(c[2] * pz + c[4]) * px + c[1]] + sum[(c[2] * pz + c[5]) * px + c[0]]
                + sum[(c[3] * pz + c[4]) * px + c[0]] - sum[(c[2] * pz + c[4]) * px + c[0]];
    }

    /** Prefix-sum bounds of a clipped box: x from, x to, y from, y to, z from, z to. */
    private int[] corners(int index, int h, int v) {
        int x = index % sizeX, rest = index / sizeX, z = rest % sizeZ, y = rest / sizeZ;
        return new int[] {
                Math.max(0, x - h), Math.min(sizeX, x + h + 1),
                Math.max(0, y - v), Math.min(sizeY, y + v + 1),
                Math.max(0, z - h), Math.min(sizeZ, z + h + 1)};
    }
}
