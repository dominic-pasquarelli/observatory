package dev.observatory.palette;

/**
 * Repeatable noise for block layouts: a hash per cell, and value noise smoothly interpolated
 * between grid points, in two dimensions for preview walls and three for blocks in the world.
 * Every value is from 0 to 1 and depends only on its coordinates and the seed.
 */
public final class PatternNoise {
    private PatternNoise() {}

    /** A repeatable pseudo-random value from 0 to 1 for one cell. */
    public static double hash(int x, int y, long seed) {
        return mix(seed * 0x9E3779B97F4A7C15L + x * 0xC2B2AE3D27D4EB4FL + y * 0x165667B19E3779F9L);
    }

    /** A repeatable pseudo-random value from 0 to 1 for one block. */
    public static double hash(int x, int y, int z, long seed) {
        return mix(seed * 0x9E3779B97F4A7C15L + x * 0xC2B2AE3D27D4EB4FL + y * 0x165667B19E3779F9L
                + z * 0xD6E8FEB86659FD93L);
    }

    private static double mix(long value) {
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (value >>> 11) * 0x1.0p-53;
    }

    /** Value noise: random values on a grid, smoothly interpolated between grid points. */
    public static double smooth(double x, double y, long seed) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        double tx = fade(x - x0), ty = fade(y - y0);
        double top = lerp(hash(x0, y0, seed), hash(x0 + 1, y0, seed), tx);
        double bottom = lerp(hash(x0, y0 + 1, seed), hash(x0 + 1, y0 + 1, seed), tx);
        return lerp(top, bottom, ty);
    }

    /** Three-dimensional value noise, so any wall, floor or slope cut through it looks alike. */
    public static double smooth(double x, double y, double z, long seed) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y), z0 = (int) Math.floor(z);
        double tx = fade(x - x0), ty = fade(y - y0), tz = fade(z - z0);
        double near = lerp(lerp(hash(x0, y0, z0, seed), hash(x0 + 1, y0, z0, seed), tx),
                lerp(hash(x0, y0 + 1, z0, seed), hash(x0 + 1, y0 + 1, z0, seed), tx), ty);
        double far = lerp(lerp(hash(x0, y0, z0 + 1, seed), hash(x0 + 1, y0, z0 + 1, seed), tx),
                lerp(hash(x0, y0 + 1, z0 + 1, seed), hash(x0 + 1, y0 + 1, z0 + 1, seed), tx), ty);
        return lerp(near, far, tz);
    }

    private static double fade(double t) { return t * t * (3 - 2 * t); }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
