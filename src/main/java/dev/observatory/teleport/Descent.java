package dev.observatory.teleport;

/**
 * Where one enderman teleport draw comes down in its block column, by the two downward searches
 * Minecraft 1.21.1 and NeoForge 21.1.265 make.
 *
 * <ol>
 *   <li>{@code EnderMan.teleport(x, y, z)} walks down from the drawn block while the block doesn't
 *       block motion, stopping at the lowest build height. The block it stops at must block motion
 *       and must not hold water, or the draw fails.</li>
 *   <li>{@code LivingEntity.randomTeleport} then starts again at the drawn block and moves down while
 *       the block <i>below</i> doesn't block motion. The feet end on the first block that has one
 *       under it. The drawn height's fraction is kept.</li>
 * </ol>
 *
 * <p>The two searches differ: a draw inside a ceiling over a cave passes the first (the ceiling block
 * blocks motion) and the second carries it down through the cave to its floor. A draw that stops on a
 * waterlogged block fails even when the floor under it is dry. Pure arithmetic over a column's
 * classified blocks; no game classes.
 */
public final class Descent {
    /** A block's class for both searches. */
    public static final byte PASSABLE = 0;
    /** Blocks motion and holds no water. */
    public static final byte SOLID = 1;
    /** Blocks motion and holds water, such as a waterlogged stair. */
    public static final byte SOLID_WATER = 2;
    /** Not read: in a chunk that isn't loaded, or past the depth the check follows. */
    public static final byte UNKNOWN = 3;

    /** One column's blocks by height. */
    @FunctionalInterface
    public interface Column {
        /** {@link #PASSABLE}, {@link #SOLID}, {@link #SOLID_WATER} or {@link #UNKNOWN}. */
        byte at(int y);
    }

    /** Why a draw failed before its body was tested. */
    public enum Fail { NO_FLOOR, WATER_FLOOR, UNKNOWN }

    /**
     * A draw's descent: either {@code fail}, or the number of whole blocks {@code steps} the feet moved
     * down from the drawn height.
     */
    public record Result(Fail fail, int steps) {
        public static final Result NO_FLOOR = new Result(Fail.NO_FLOOR, 0);
        public static final Result WATER_FLOOR = new Result(Fail.WATER_FLOOR, 0);
        public static final Result UNKNOWN = new Result(Fail.UNKNOWN, 0);

        public boolean landed() { return fail == null; }
    }

    private Descent() {}

    /** Whether a block of this class blocks motion. */
    public static boolean blocksMotion(byte kind) { return kind == SOLID || kind == SOLID_WATER; }

    /**
     * Follows a draw at height {@code startY} down {@code column}.
     *
     * @param minY the level's lowest build height: neither search goes below it
     */
    public static Result of(Column column, double startY, int minY) {
        int drawn = (int) Math.floor(startY);
        int y = drawn;
        byte kind = column.at(y);
        while (y > minY && kind == PASSABLE) kind = column.at(--y);
        if (kind == UNKNOWN) return Result.UNKNOWN;
        if (kind == PASSABLE) return Result.NO_FLOOR;
        if (kind == SOLID_WATER) return Result.WATER_FLOOR;
        int feet = drawn, steps = 0;
        while (feet > minY) {
            byte below = column.at(feet - 1);
            if (below == UNKNOWN) return Result.UNKNOWN;
            if (blocksMotion(below)) return new Result(null, steps);
            feet--;
            steps++;
        }
        return Result.NO_FLOOR;
    }
}
