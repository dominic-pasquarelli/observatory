package dev.observatory.spawner;

import java.util.List;

/**
 * Where a player keeps placed spawners running, following Minecraft 1.21.1 {@code BaseSpawner.isNearPlayer}.
 *
 * <p>A spawner runs while a living, non-spectator player's position (their feet) is strictly closer than its
 * required player range to the centre of the spawner block. A negative range means any such player in the
 * dimension. A standing spot here is a block column's centre with the feet at a whole-block height, as when
 * standing on a full block; the live readout uses the player's exact position instead.
 *
 * <p>Pure arithmetic, so the client can plan over the spawner list the server sent without reading the world.
 */
public final class ActivationCoverage {
    /** How far a plan reaches from the reference point on any axis, so a huge custom range stays bounded. */
    public static final int MAX_PLAN_REACH = 96;

    private ActivationCoverage() {}

    /** A spawner's activation sphere: the centre of its block and its required player range. */
    public record Sphere(double x, double y, double z, int range) {
        public static Sphere ofBlock(int x, int y, int z, int range) {
            return new Sphere(x + 0.5, y + 0.5, z + 0.5, range);
        }

        /** Spawners with a negative range run for any player in the dimension. */
        public boolean anyDistance() { return range < 0; }
    }

    /** Whether a player at this position keeps the spawner running, computed in the engine's order. */
    public static boolean active(Sphere sphere, double px, double py, double pz) {
        if (sphere.anyDistance()) return true;
        double dx = px - sphere.x();
        double dy = py - sphere.y();
        double dz = pz - sphere.z();
        double range = sphere.range();
        return dx * dx + dy * dy + dz * dz < range * range;
    }

    /** Distance from the position to the sphere's centre. */
    public static double distance(Sphere sphere, double px, double py, double pz) {
        double dx = px - sphere.x();
        double dy = py - sphere.y();
        double dz = pz - sphere.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Running spawners at one standing spot, by column centre. */
    public static int count(List<Sphere> spheres, int x, double feetY, int z) {
        int count = 0;
        for (Sphere sphere : spheres) if (active(sphere, x + 0.5, feetY, z + 0.5)) count++;
        return count;
    }

    /**
     * How many spawners each column keeps running at one feet height, within {@link #MAX_PLAN_REACH} of the
     * reference column. Only spheres with a finite range shape the grid; any-distance spawners add 1 everywhere.
     */
    public static Slice slice(List<Sphere> spheres, double feetY, int referenceX, int referenceZ) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int everywhere = 0;
        for (Sphere sphere : spheres) {
            if (sphere.anyDistance()) {
                everywhere++;
                continue;
            }
            double dy = feetY - sphere.y();
            double flat = (double) sphere.range() * sphere.range() - dy * dy;
            if (flat <= 0) continue;
            double reach = Math.sqrt(flat);
            minX = Math.min(minX, (int) Math.floor(sphere.x() - reach) - 1);
            maxX = Math.max(maxX, (int) Math.ceil(sphere.x() + reach));
            minZ = Math.min(minZ, (int) Math.floor(sphere.z() - reach) - 1);
            maxZ = Math.max(maxZ, (int) Math.ceil(sphere.z() + reach));
        }
        boolean limited = false;
        if (minX > maxX) {
            return new Slice(referenceX, referenceZ, 0, 0, feetY, new short[0], everywhere, everywhere, false);
        }
        if (minX < referenceX - MAX_PLAN_REACH || maxX > referenceX + MAX_PLAN_REACH
                || minZ < referenceZ - MAX_PLAN_REACH || maxZ > referenceZ + MAX_PLAN_REACH) {
            limited = true;
            minX = Math.max(minX, referenceX - MAX_PLAN_REACH);
            maxX = Math.min(maxX, referenceX + MAX_PLAN_REACH);
            minZ = Math.max(minZ, referenceZ - MAX_PLAN_REACH);
            maxZ = Math.min(maxZ, referenceZ + MAX_PLAN_REACH);
        }
        int width = maxX - minX + 1;
        int depth = maxZ - minZ + 1;
        // Each sphere adds 1 over one run of columns per row; a running sum then gives every column's count.
        var deltas = new int[depth][width + 1];
        for (Sphere sphere : spheres) {
            if (sphere.anyDistance()) continue;
            for (int z = minZ; z <= maxZ; z++) {
                int[] run = run(sphere, feetY, z, minX, maxX);
                if (run == null) continue;
                deltas[z - minZ][run[0] - minX]++;
                deltas[z - minZ][run[1] - minX + 1]--;
            }
        }
        var counts = new short[width * depth];
        int best = everywhere;
        for (int row = 0; row < depth; row++) {
            int running = everywhere;
            for (int column = 0; column < width; column++) {
                running += deltas[row][column];
                counts[row * width + column] = (short) running;
                best = Math.max(best, running);
            }
        }
        return new Slice(minX, minZ, width, depth, feetY, counts, best, everywhere, limited);
    }

    /**
     * The columns in one row whose centres lie inside the sphere at this feet height, clipped to
     * [minX, maxX], or null. The square root only proposes the ends; each end is settled with {@link #active}.
     */
    static int[] run(Sphere sphere, double feetY, int z, int minX, int maxX) {
        double dy = feetY - sphere.y();
        double dz = z + 0.5 - sphere.z();
        double flat = (double) sphere.range() * sphere.range() - dy * dy - dz * dz;
        if (flat <= 0) return null;
        double reach = Math.sqrt(flat);
        int low = Math.max(minX, (int) Math.floor(sphere.x() - 0.5 - reach));
        int high = Math.min(maxX, (int) Math.ceil(sphere.x() - 0.5 + reach));
        while (low <= high && !active(sphere, low + 0.5, feetY, z + 0.5)) low++;
        while (high >= low && !active(sphere, high + 0.5, feetY, z + 0.5)) high--;
        if (low > high) return null;
        while (low > minX && active(sphere, low - 0.5, feetY, z + 0.5)) low--;
        while (high < maxX && active(sphere, high + 1.5, feetY, z + 0.5)) high++;
        return new int[] {low, high};
    }

    /**
     * Searches whole-block feet heights for the spots that keep the most spawners running at once.
     * {@code minY} and {@code maxY} bound the feet heights, such as the world's build limits.
     */
    public static Plan plan(List<Sphere> spheres, double referenceX, double referenceY, double referenceZ,
            int minY, int maxY) {
        if (spheres.isEmpty()) return Plan.EMPTY;
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (Sphere sphere : spheres) {
            if (sphere.anyDistance()) continue;
            low = Math.min(low, (int) Math.floor(sphere.y() - sphere.range()));
            high = Math.max(high, (int) Math.ceil(sphere.y() + sphere.range()));
        }
        int centreY = (int) Math.floor(referenceY);
        boolean limited = false;
        if (low > high) {
            low = high = centreY;
        } else if (low < centreY - MAX_PLAN_REACH || high > centreY + MAX_PLAN_REACH) {
            limited = true;
            low = Math.max(low, centreY - MAX_PLAN_REACH);
            high = Math.min(high, centreY + MAX_PLAN_REACH);
        }
        low = Math.max(low, minY);
        high = Math.min(high, maxY);
        int referenceColumnX = (int) Math.floor(referenceX);
        int referenceColumnZ = (int) Math.floor(referenceZ);
        int best = 0, bestLow = 0, bestHigh = 0;
        Spot nearest = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (int y = low; y <= high; y++) {
            Slice slice = slice(spheres, y, referenceColumnX, referenceColumnZ);
            limited |= slice.limited();
            if (slice.best() < best || slice.best() == 0) continue;
            if (slice.best() > best) {
                best = slice.best();
                bestLow = y;
                nearest = null;
                nearestDistance = Double.POSITIVE_INFINITY;
            }
            bestHigh = y;
            if (slice.width() == 0) {
                // Only any-distance spawners: every spot runs them all; the reference column is the nearest.
                double distance = Math.abs(y - referenceY);
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = new Spot(referenceColumnX, y, referenceColumnZ, best);
                }
                continue;
            }
            for (int row = 0; row < slice.depth(); row++) {
                for (int column = 0; column < slice.width(); column++) {
                    if (slice.counts()[row * slice.width() + column] != best) continue;
                    int x = slice.minX() + column;
                    int z = slice.minZ() + row;
                    double dx = x + 0.5 - referenceX, dy = y - referenceY, dz = z + 0.5 - referenceZ;
                    double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (distance < nearestDistance) {
                        nearestDistance = distance;
                        nearest = new Spot(x, y, z, best);
                    }
                }
            }
        }
        return new Plan(best, spheres.size(), best == 0 ? 0 : bestLow, best == 0 ? 0 : bestHigh, nearest, limited);
    }

    /**
     * Per-column counts on one feet height. {@code everywhere} counts any-distance spawners, which run in every
     * column including those outside the grid; {@code limited} means the grid was clipped to the plan reach.
     */
    public record Slice(int minX, int minZ, int width, int depth, double feetY, short[] counts, int best,
            int everywhere, boolean limited) {
        /** Running spawners in this column; columns outside the grid have only the any-distance ones. */
        public int at(int x, int z) {
            int column = x - minX, row = z - minZ;
            if (column < 0 || row < 0 || column >= width || row >= depth) return everywhere;
            return counts[row * width + column];
        }
    }

    /** A standing spot: block column and whole-block feet height, and how many spawners it keeps running. */
    public record Spot(int x, int y, int z, int count) {}

    /**
     * The most spawners any spot keeps running, out of {@code total}; the feet heights where that is possible;
     * and the such spot nearest the reference. {@code limited} means the search was clipped.
     */
    public record Plan(int best, int total, int lowestY, int highestY, Spot nearest, boolean limited) {
        public static final Plan EMPTY = new Plan(0, 0, 0, 0, null, false);
    }
}
