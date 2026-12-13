package dev.observatory.teleport;

import dev.observatory.spawner.AttemptSpread;

/**
 * The random draw of one kind of enderman teleport, as exact shares. Minecraft 1.21.1 draws X and Z
 * evenly in a square around a centre and the height as the mob's own height plus a whole number of
 * blocks, each equally likely:
 *
 * <ul>
 *   <li><b>Random teleport</b> ({@code EnderMan.teleport()}): {@code ±32} blocks across around the
 *       mob, height {@code -32} to {@code +31}.</li>
 *   <li><b>Chase teleport</b> ({@code teleportTowards}): {@code ±4} across around a point 16 blocks from
 *       the mob toward its target, height {@code -8} to {@code +7} from the mob's height moved the same
 *       way.</li>
 * </ul>
 *
 * Pure arithmetic: no game classes.
 *
 * @param centreX the middle of the drawn square on X
 * @param centreZ the middle of the drawn square on Z
 * @param half how far the square reaches each way from its centre
 * @param baseY the height the whole-block offsets are added to; its fraction is kept by every draw
 * @param firstOffset the lowest offset
 * @param offsets how many offsets, each with the same share
 */
public record TeleportDraw(double centreX, double centreZ, double half, double baseY, int firstOffset, int offsets) {
    /** {@code EnderMan.teleport()}: 64 blocks across and 64 heights. */
    public static final double RANDOM_HALF = 32;
    public static final int RANDOM_FIRST = -32, RANDOM_OFFSETS = 64;
    /** {@code EnderMan.teleportTowards}: 8 blocks across and 16 heights, 16 blocks toward the target. */
    public static final double CHASE_HALF = 4, CHASE_DISTANCE = 16;
    public static final int CHASE_FIRST = -8, CHASE_OFFSETS = 16;

    public TeleportDraw {
        if (!(half > 0) || offsets < 1) throw new IllegalArgumentException("A draw needs a square and at least one height");
    }

    /** The random teleport of a mob standing at {@code (x, y, z)}. */
    public static TeleportDraw random(double x, double y, double z) {
        return new TeleportDraw(x, z, RANDOM_HALF, y, RANDOM_FIRST, RANDOM_OFFSETS);
    }

    /**
     * The chase teleport of a mob at {@code (x, y, z)} with its middle at {@code middleY}, toward a target
     * whose eyes are at {@code (tx, eyeY, tz)}. Null when the two points coincide, where the engine's
     * direction is undefined.
     */
    public static TeleportDraw chase(double x, double y, double middleY, double z, double tx, double eyeY, double tz) {
        double dx = x - tx, dy = middleY - eyeY, dz = z - tz;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1.0E-4) return null;
        dx /= length;
        dy /= length;
        dz /= length;
        return new TeleportDraw(x - dx * CHASE_DISTANCE, z - dz * CHASE_DISTANCE, CHASE_HALF, y - dy * CHASE_DISTANCE,
                CHASE_FIRST, CHASE_OFFSETS);
    }

    public double minX() { return centreX - half; }
    public double maxX() { return centreX + half; }
    public double minZ() { return centreZ - half; }
    public double maxZ() { return centreZ + half; }

    /** The first and last block column the square touches on X. */
    public int firstColumnX() { return (int) Math.floor(minX()); }
    public int lastColumnX() { return (int) Math.ceil(maxX()) - 1; }
    public int firstColumnZ() { return (int) Math.floor(minZ()); }
    public int lastColumnZ() { return (int) Math.ceil(maxZ()) - 1; }

    /** The drawn height for one offset index, counted from 0. */
    public double height(int index) { return baseY + firstOffset + index; }

    /** The lowest and highest drawn block height. */
    public int lowestBlock() { return (int) Math.floor(height(0)); }
    public int highestBlock() { return (int) Math.floor(height(offsets - 1)); }

    /** Each offset's share of all draws. */
    public double heightShare() { return 1.0 / offsets; }

    /** The share of draws whose X falls in {@code [from, to)}. */
    public double shareX(double from, double to) { return overlap(from, to, minX(), maxX()); }

    /** The share of draws whose Z falls in {@code [from, to)}. */
    public double shareZ(double from, double to) { return overlap(from, to, minZ(), maxZ()); }

    /** One column on X cut at {@code cuts}, with each strip's share of draws and its middle. */
    public AttemptSpread.Strips stripsX(int column, double[] cuts) { return AttemptSpread.strips(column, cuts, this::shareX); }

    /** One column on Z cut at {@code cuts}, with each strip's share of draws and its middle. */
    public AttemptSpread.Strips stripsZ(int column, double[] cuts) { return AttemptSpread.strips(column, cuts, this::shareZ); }

    private static double overlap(double from, double to, double min, double max) {
        double low = Math.max(from, min), high = Math.min(to, max);
        return high > low ? (high - low) / (max - min) : 0;
    }
}
