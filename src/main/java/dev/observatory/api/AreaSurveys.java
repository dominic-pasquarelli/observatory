package dev.observatory.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Area surveys: Observatory steps an airship over a rectangle with {@code flight.goto} commands, through the
 * {@linkplain ObservatoryShipControl ship control relay}, until the browser map has saved terrain detail for every
 * chunk in it. The craft's controller flies each leg by its own means, so any controller that supports
 * {@code flight.goto} can run a survey. Observatory reads telemetry to decide when a leg is reached and never moves
 * the craft itself.
 *
 * <p>Chunks load around players, not around the craft, so a survey runs only while a player is near the craft. It
 * pauses when that player leaves, when telemetry or the controller is missing, and when another flight command is
 * sent to the craft, and it resumes by itself once the missing piece returns, except after a manual command, a
 * refused command or a stall, which wait for {@code resume}.
 */
public final class AreaSurveys {
    public static final int SCHEMA_VERSION = 1;
    /** The shortest and longest side of a survey area, in blocks. */
    public static final int MIN_SIDE = 16;
    public static final int MAX_SIDE = 2_048;
    /** The most chunks one survey may cover, so its terrain fits the saved-detail cache. */
    public static final int MAX_CHUNKS = 4_096;
    /** The distance between neighbouring lanes, in blocks. */
    public static final int MIN_LANE_SPACING = 32;
    public static final int MAX_LANE_SPACING = 512;
    /** A player counts as near the craft within this horizontal distance, and this far above or below it. */
    public static final double NEAR_HORIZONTAL = 48;
    public static final double NEAR_VERTICAL = 96;
    /** A leg that brings the craft no closer for this long pauses the survey. */
    public static final long STALL_MILLIS = 60_000;
    /** After the lanes, at most this many passes revisit chunks that are still missing. */
    public static final int MAX_FILL_PASSES = 4;
    /** The most fill legs planned in one pass. */
    public static final int MAX_FILL_LEGS = 64;
    /** Surveys running or retained at once on one server. */
    public static final int MAX_SURVEYS = 8;
    private static final double WORLD_LIMIT = 30_000_000;

    public static final String RUNNING = "running";
    public static final String PAUSED = "paused";
    public static final String COMPLETE = "complete";
    public static final String CANCELLED = "cancelled";

    public static final String LANE = "lane";
    public static final String FILL = "fill";

    private AreaSurveys() {}

    /**
     * A rectangle of whole blocks in the parent world, both corners inclusive. {@link #of} accepts any two opposite
     * corners.
     */
    public record Area(int minX, int minZ, int maxX, int maxZ) {
        public Area {
            if (minX > maxX || minZ > maxZ) throw new IllegalArgumentException("An area's minimum corner must not exceed its maximum");
            for (int value : new int[] {minX, minZ, maxX, maxZ}) {
                if (Math.abs((double) value) > WORLD_LIMIT) throw new IllegalArgumentException("Area corners must lie within ±30,000,000");
            }
            long width = (long) maxX - minX + 1, depth = (long) maxZ - minZ + 1;
            if (width < MIN_SIDE || depth < MIN_SIDE || width > MAX_SIDE || depth > MAX_SIDE) {
                throw new IllegalArgumentException("Each side of an area must be " + MIN_SIDE + " to " + MAX_SIDE + " blocks");
            }
            long chunks = ((long) Math.floorDiv(maxX, 16) - Math.floorDiv(minX, 16) + 1)
                    * ((long) Math.floorDiv(maxZ, 16) - Math.floorDiv(minZ, 16) + 1);
            if (chunks > MAX_CHUNKS) {
                throw new IllegalArgumentException("An area may cover at most " + MAX_CHUNKS + " chunks, about 1,024 by 1,024 blocks");
            }
        }

        public static Area of(int x1, int z1, int x2, int z2) {
            return new Area(Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
        }

        public int width() { return maxX - minX + 1; }
        public int depth() { return maxZ - minZ + 1; }
        public int chunkMinX() { return Math.floorDiv(minX, 16); }
        public int chunkMinZ() { return Math.floorDiv(minZ, 16); }
        public int chunkMaxX() { return Math.floorDiv(maxX, 16); }
        public int chunkMaxZ() { return Math.floorDiv(maxZ, 16); }
        /** The chunks the area touches, counting partly covered chunks at its edges. */
        public int chunks() { return (chunkMaxX() - chunkMinX() + 1) * (chunkMaxZ() - chunkMinZ() + 1); }
    }

    /**
     * A survey to start. {@code altitude} is the Y every leg flies at. {@code laneSpacing} may be null, and then
     * Observatory suggests one from how far around the nearest player terrain detail is captured.
     */
    public record Request(Area area, double altitude, Integer laneSpacing) {
        public Request {
            Objects.requireNonNull(area, "area");
            if (!Double.isFinite(altitude) || Math.abs(altitude) > WORLD_LIMIT) {
                throw new IllegalArgumentException("Altitude must be a finite Y within ±30,000,000");
            }
            if (laneSpacing != null && (laneSpacing < MIN_LANE_SPACING || laneSpacing > MAX_LANE_SPACING)) {
                throw new IllegalArgumentException("Lane spacing must be " + MIN_LANE_SPACING + " to " + MAX_LANE_SPACING + " blocks");
            }
        }
    }

    /**
     * One leg's target in parent-world X and Z. {@code kind} is {@link #LANE} for the planned lanes or {@link #FILL}
     * for a revisit of missing chunks.
     */
    public record Leg(double x, double z, String kind) {
        public Leg { Objects.requireNonNull(kind, "kind"); }
    }

    /**
     * A survey's state. {@code reason} names why a paused survey waits and is null otherwise; {@code message} explains
     * it, or how a finished survey ended. {@code legIndex} indexes {@code legs}, which hold the current pass: the lanes,
     * then each fill pass. {@code mappedChunks} counts the area's chunks with saved terrain detail. Times are Unix
     * epoch milliseconds.
     */
    public record Survey(UUID airshipId, String dimension, Area area, double altitude, int laneSpacing, String state,
            String reason, String message, int pass, int legIndex, List<Leg> legs, int mappedChunks, int totalChunks,
            long startedAt, long updatedAt, Long finishedAt) {
        public Survey {
            Objects.requireNonNull(airshipId, "airshipId");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(area, "area");
            Objects.requireNonNull(state, "state");
            legs = List.copyOf(legs);
        }

        public boolean active() { return RUNNING.equals(state) || PAUSED.equals(state); }
    }

    /**
     * What a survey of this craft would use now: the suggested lane spacing, how it was chosen, and the craft's
     * altitude when telemetry reports it.
     */
    public record Suggestion(int laneSpacing, String basis, Double altitude) {}

    /** Why a survey waits. A survey resumes by itself after the {@linkplain #automatic automatic} ones. */
    public enum Pause {
        REQUESTED("Paused.", false),
        NO_PLAYER("No player is near the airship, so no terrain loads around it.", true),
        NO_TELEMETRY("Telemetry doesn't report the airship.", true),
        WRONG_DIMENSION("The airship is in another dimension.", true),
        NO_CONTROLLER("No controller holds the airship.", true),
        NO_GOTO("The airship's controller doesn't support Go to.", true),
        MAP_UNAVAILABLE("The browser map isn't running, so captured terrain can't be checked.", true),
        TAKEN_OVER("Another flight command was sent to the airship.", false),
        REFUSED("The controller refused the Go to command.", false),
        NO_ANSWER("The controller didn't acknowledge the Go to command.", false),
        STALLED("The airship hasn't got closer to its target for a minute.", false);

        private final String message;
        private final boolean automatic;

        Pause(String message, boolean automatic) {
            this.message = message;
            this.automatic = automatic;
        }

        public String code() { return name().toLowerCase(java.util.Locale.ROOT); }
        public String message() { return message; }
        public boolean automatic() { return automatic; }
    }

    /** Why a survey request was refused in the current state. */
    public enum Reason {
        NO_TELEMETRY("Telemetry doesn't report the airship, so its dimension and position are unknown."),
        NO_CONTROLLER("No controller holds this airship."),
        NO_GOTO("The airship's controller doesn't support Go to."),
        MAP_UNAVAILABLE("Open the browser map first: surveys check the terrain it captures."),
        CACHE_TOO_SMALL("The area has more chunks than half the saved terrain cache holds."),
        TOO_MANY_SURVEYS("Too many surveys are running or retained."),
        NO_SURVEY("No survey for this airship."),
        FINISHED("The survey has finished.");

        private final String message;

        Reason(String message) { this.message = message; }

        public String message() { return message; }
    }

    /** The survey service's current state does not allow the request. */
    public static final class Refused extends IllegalStateException {
        private final Reason reason;

        public Refused(Reason reason) {
            super(reason.message());
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }
}
