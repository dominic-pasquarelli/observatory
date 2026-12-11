package dev.observatory.model;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import java.util.List;

/**
 * The bee check around a clicked hive, as sent to a viewer. See docs/BEES.md and ADR 0024.
 *
 * <p>A view keeps three kinds of answer apart. <b>Observed</b>: hives, their bees and the
 * flowers and hazards standing now. <b>Reachable</b>: the airspace the flight rules can reach
 * from the hive fronts, within the surveyed box. <b>Modelled</b>: where simulated bees spent
 * their time, where they got lost or died, and the totals, from replaying the vanilla bee rules
 * on a copy of the terrain. Modelled values are estimates, never recordings.
 */
public final class ApiaryData {
    private ApiaryData() {}

    public enum Status { SCANNING, SIMULATING, READY, UNKNOWN, UNSUPPORTED }

    /** What a marker shows. The first six are blocks seen now; the rest come from the model. */
    public enum MarkerKind {
        FLOWER, WITHER_ROSE, CACTUS, FIRE, LAVA, POWDER_SNOW,
        LOST, ROUTE_FAILED, LEFT_AREA, DEATH;

        public boolean modelled() { return ordinal() >= LOST.ordinal(); }
    }

    /** A modelled death's cause, the {@code detail} of a {@link MarkerKind#DEATH} marker. */
    public enum Harm { WITHER, DROWNING, FIRE, LAVA, CACTUS, STING }

    /**
     * Pick a hive, or clear the result. {@code fillHives} models every hive full of fresh bees
     * instead of the bees seen now.
     */
    public record Request(int x, int y, int z, int requestId, boolean clear, boolean fillHives) {
        public static Request clearing(int requestId) { return new Request(0, 0, 0, requestId, true, false); }
    }

    public static final int HIVE_FRONT_BLOCKED = 1;
    public static final int HIVE_FIRE_NEARBY = 1 << 1;
    public static final int HIVE_UNSUPPORTED = 1 << 2;
    public static final int HIVE_NEST = 1 << 3;
    public static final int HIVE_CLICKED = 1 << 4;
    public static final int HIVE_FLAGS = (1 << 5) - 1;

    /**
     * An observed hive or nest. {@code facing} is a horizontal Direction's 2D data value,
     * {@code inside} the bees in it, {@code outside} the loaded bees that call it home, and
     * {@code honey} its honey level, 0 to 5.
     */
    public record Hive(int x, int y, int z, int facing, int inside, int outside, int honey, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    public static final int BEE_NECTAR = 1;
    public static final int BEE_STUNG = 1 << 1;
    public static final int BEE_UNSUPPORTED = 1 << 2;
    public static final int BEE_BABY = 1 << 3;
    public static final int BEE_FLAGS = (1 << 4) - 1;

    /** An observed loaded bee. {@code hive} indexes the view's hives, or is -1 when it has none in the area. */
    public record Bee(Point position, int hive, int health, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    public static final int COLUMN_HEAT = 0xF;
    public static final int COLUMN_REACHABLE = 1 << 4;
    public static final int COLUMN_UNKNOWN = 1 << 5;
    public static final int COLUMN_FLAGS = (1 << 6) - 1;

    /**
     * One map column. {@code y} is the lowest reachable cell, or the surface where none is.
     * {@code value} holds the modelled heat, 0 to 15 on a doubling scale, and flags.
     */
    public record Column(int x, int y, int z, int value) {
        public int heat() { return value & COLUMN_HEAT; }
        public boolean reachable() { return (value & COLUMN_REACHABLE) != 0; }
        public boolean unknown() { return (value & COLUMN_UNKNOWN) != 0; }
    }

    /** {@code detail} is a {@link Harm} ordinal for deaths and 0 otherwise; {@code count} totals all runs. */
    public record Marker(int x, int y, int z, MarkerKind kind, int detail, int count) {}

    /**
     * Modelled totals over every run. {@code home}, {@code homeless}, {@code left} and
     * {@code died} count bees at the end of runs; the event counts and permille shares cover
     * the whole time.
     */
    public record Stats(int runs, int days, int bees, int home, int homeless, int left, int died,
            int honey, int pollinations, int forgot, int routeFailed, int hiveFull,
            int nightOutsidePermille, int beyondForgetPermille) {
        public static final Stats NONE = new Stats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** A short plain-language result: observed now, or from the model. */
    public record Finding(boolean modelled, String text) {}

    /**
     * @param radius the surveyed box's horizontal radius around the anchor
     * @param progress percent of terrain captured while scanning
     * @param reachCells airspace cells reachable from the hive fronts
     * @param unknownCells surveyed cells with no data: unloaded or not ticking
     * @param findings short plain-language results, most important first
     */
    public record View(Status status, Point anchor, int radius, int progress, String note, int requestId, long sampledAt,
            List<Hive> hives, List<Bee> bees, List<Column> columns, List<Marker> markers, List<List<BlockPoint>> trails,
            Stats stats, List<Finding> findings, int reachCells, int unknownCells) {
        public View {
            hives = List.copyOf(hives);
            bees = List.copyOf(bees);
            columns = List.copyOf(columns);
            markers = List.copyOf(markers);
            trails = trails.stream().map(List::copyOf).toList();
            findings = List.copyOf(findings);
        }

        /** A result with only a status and a note, such as an unavailable hive. */
        public static View message(Status status, Point anchor, String note) {
            return new View(status, anchor, 0, 0, note, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(),
                    Stats.NONE, List.of(), 0, 0);
        }

        public View withRequest(int id, long at) {
            return new View(status, anchor, radius, progress, note, id, at, hives, bees, columns, markers, trails, stats,
                    findings, reachCells, unknownCells);
        }

        public View withNote(String text) {
            return new View(status, anchor, radius, progress, text, requestId, sampledAt, hives, bees, columns, markers,
                    trails, stats, findings, reachCells, unknownCells);
        }
    }
}
