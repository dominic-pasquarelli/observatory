package dev.observatory.palette;

import java.util.Objects;

/**
 * Where a gradient lies in the world: which step each block belongs to. Either the steps stretch
 * between a start block and an end block, or they run from a start block in one direction with a
 * fixed thickness. Blocks before the start take the first step and blocks past the end the last.
 */
public sealed interface GradientSpan permits GradientSpan.Ends, GradientSpan.Thickness {
    /** A block position. */
    record Point(int x, int y, int z) {
        long dot(int dx, int dy, int dz) { return (long) x * dx + (long) y * dy + (long) z * dz; }

        Point minus(Point other) { return new Point(x - other.x, y - other.y, z - other.z); }
    }

    /** The six ways a gradient can run from its start; north is towards negative Z and east towards positive X, as in game. */
    enum Direction {
        UP(0, 1, 0), DOWN(0, -1, 0), NORTH(0, 0, -1), SOUTH(0, 0, 1), EAST(1, 0, 0), WEST(-1, 0, 0);

        private final int dx, dy, dz;

        Direction(int dx, int dy, int dz) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    int MAX_THICKNESS = 16;

    /**
     * How far along the gradient a block lies, in steps: 0 at the start of the first step and
     * {@code steps} at the end of the last. Not clamped.
     */
    double position(int x, int y, int z, int steps);

    /**
     * The steps share the blocks from {@code start} to {@code end}, both included, measured along
     * the line between them, so a diagonal works as well as a straight run.
     */
    record Ends(Point start, Point end) implements GradientSpan {
        public Ends {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (start.equals(end)) throw new IllegalArgumentException("A gradient's start and end must differ");
        }

        @Override public double position(int x, int y, int z, int steps) {
            Point d = end.minus(start);
            double length = Math.sqrt(d.dot(d.x, d.y, d.z));
            double along = new Point(x, y, z).minus(start).dot(d.x, d.y, d.z) / length;
            return (along + 0.5) / (length + 1) * steps;
        }

        /** How many blocks the gradient covers along its line. */
        public int blocks() {
            Point d = end.minus(start);
            return (int) Math.round(Math.sqrt(d.dot(d.x, d.y, d.z))) + 1;
        }
    }

    /** Each step is {@code thickness} blocks deep, counted from {@code start} towards {@code direction}. */
    record Thickness(Point start, Direction direction, int thickness) implements GradientSpan {
        public Thickness {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(direction, "direction");
            if (thickness < 1 || thickness > MAX_THICKNESS) {
                throw new IllegalArgumentException("Step thickness must be 1 to " + MAX_THICKNESS);
            }
        }

        @Override public double position(int x, int y, int z, int steps) {
            return new Point(x, y, z).minus(start).dot(direction.dx, direction.dy, direction.dz) / (double) thickness;
        }
    }
}
