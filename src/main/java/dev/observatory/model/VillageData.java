package dev.observatory.model;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * The village check around a clicked bell or one selected villager, as sent to a viewer. See
 * docs/VILLAGE_CHECK.md and ADR 0025.
 *
 * <p>A view keeps three kinds of answer apart. <b>Observed</b>: villagers, their remembered
 * bed, workstation and meeting point, their schedules and the beds, workstations and bells
 * standing now. <b>Walk area</b>: every standing spot an adult villager's walking rules connect
 * to the bell and the villagers, within the checked box, ignoring the search budget. <b>Planned
 * routes</b>: the routes the engine's own path search would plan to each villager's places,
 * now and through a day, on the blocks as they stand. Planned routes are what villagers would
 * try, not recordings of what they did, and the walk area is not a wander limit.
 */
public final class VillageData {
    private VillageData() {}

    public enum Status { SCANNING, ROUTING, READY, UNKNOWN, UNSUPPORTED }

    /** A whole village around a bell, or one villager. */
    public enum Scope { VILLAGE, VILLAGER }

    /** Schedule activities that steer walking; anything else, modded ones included, is OTHER. */
    public enum Activity { IDLE, WORK, MEET, REST, PLAY, OTHER }

    /**
     * A place a villager walks to, with the vanilla 1.21.1 numbers its brain uses for it.
     *
     * @param arrive how close, in blocks summed along each axis, counts as there: a bed is slept
     *     in from beside it, work needs the workstation within reach, and meeting is anywhere near
     * @param straight the farthest the villager walks straight to it; past this it walks toward
     *     it in random hops
     * @param patience ticks after a route first falls short before the villager gives the place up
     */
    public enum Purpose {
        HOME(Activity.REST, 1, 150, 1200),
        WORK(Activity.WORK, 1, 100, 1200),
        MEET(Activity.MEET, 6, 100, 200);

        private final Activity activity;
        private final int arrive, straight, patience;

        Purpose(Activity activity, int arrive, int straight, int patience) {
            this.activity = activity;
            this.arrive = arrive;
            this.straight = straight;
            this.patience = patience;
        }

        public Activity activity() { return activity; }
        public int arrive() { return arrive; }
        public int straight() { return straight; }
        public int patience() { return patience; }

        @Nullable
        public static Purpose of(Activity activity) {
            for (Purpose purpose : values()) if (purpose.activity == activity) return purpose;
            return null;
        }
    }

    /**
     * How a planned route ends. REACHED: a search reached the place. CLOSE: no search reached
     * the block itself, but the route ends within {@link Purpose#arrive} of it. SHORT: it ends
     * farther away. TOO_FAR: the place is past {@link Purpose#straight}, so the villager hops
     * toward it at random and no route is planned. NO_ROUTE: the search found no route at all.
     * UNKNOWN: the route needs blocks in chunks that aren't loaded.
     */
    public enum Outcome {
        REACHED, CLOSE, SHORT, TOO_FAR, NO_ROUTE, UNKNOWN;

        public boolean arrives() { return this == REACHED || this == CLOSE; }
    }

    public enum PoiKind { BED, JOB, BELL }

    /** EXIT: walkable ground continues past the checked box here. SHORT_END: a planned route stops here. */
    public enum MarkerKind { EXIT, SHORT_END }

    /**
     * Pick a bell or a villager, or clear the result. A bell request names the bell's block; a
     * villager request names the villager, and the position is ignored.
     */
    public record Request(int x, int y, int z, int requestId, boolean clear, Scope scope, @Nullable UUID villager) {
        public static Request clearing(int requestId) { return new Request(0, 0, 0, requestId, true, Scope.VILLAGE, null); }
        public static Request bell(int x, int y, int z, int requestId) { return new Request(x, y, z, requestId, false, Scope.VILLAGE, null); }
        public static Request villager(UUID villager, int requestId) {
            return new Request(0, 0, 0, requestId, false, Scope.VILLAGER, villager);
        }
    }

    /** One activity from a tick of the day, 0 to 23999, until the next span. */
    public record Span(int tick, Activity activity) {}

    public static final int POI_CLAIMED_HERE = 1;
    public static final int POI_UNREACHED = 1 << 1;
    public static final int POI_CLICKED = 1 << 2;
    public static final int POI_UNKNOWN = 1 << 3;
    public static final int POI_FLAGS = (1 << 4) - 1;

    /**
     * A bed, workstation or bell. {@code type} is the POI type's registry id. {@code free} is how
     * many villagers may still claim it: a bed or workstation takes one, a bell 32. Flags:
     * claimed by a villager in this check, no walkable spot within arriving distance, the
     * clicked bell, and POI data that isn't loaded.
     */
    public record Poi(int x, int y, int z, PoiKind kind, String type, int free, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    public static final int RESIDENT_BABY = 1;
    public static final int RESIDENT_SLEEPING = 1 << 1;
    public static final int RESIDENT_UNSUPPORTED = 1 << 2;
    public static final int RESIDENT_SELECTED = 1 << 3;
    public static final int RESIDENT_FLAGS = (1 << 4) - 1;

    /**
     * An observed loaded villager. {@code home}, {@code job} and {@code meet} index the view's
     * POIs, or are -1 when it remembers none in this dimension or the place lies outside the
     * check. {@code schedule} indexes the view's schedules, or is -1 when none could be read.
     * {@code name} is a custom name or
     * empty; {@code profession} a registry id.
     */
    public record Resident(UUID id, String name, String profession, Point position, int home, int job, int meet,
            int schedule, Activity now, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }

        public int place(Purpose purpose) {
            return switch (purpose) {
                case HOME -> home;
                case WORK -> job;
                case MEET -> meet;
            };
        }
    }

    /**
     * A planned route. {@code from} is null for a route from where the villager stands now, and
     * names the place a day route leaves from. {@code gap} is how far, in blocks summed along
     * each axis, the route ends from the place. {@code searches} counts the path searches the
     * villager would run: one per 48 blocks or so of walking.
     */
    public record Route(int resident, @Nullable Purpose from, Purpose to, Outcome outcome, int gap, int searches,
            List<BlockPoint> nodes) {
        public Route {
            nodes = List.copyOf(nodes);
        }

        public boolean now() { return from == null; }
    }

    public record Marker(int x, int y, int z, MarkerKind kind) {}

    /**
     * Totals. Villagers are loaded villagers in the check; beds, workstations and bells are those
     * the check found; route counts cover every planned route.
     */
    public record Stats(int villagers, int babies, int unsupported, int beds, int freeBeds, int jobs, int freeJobs, int bells,
            int reached, int close, int fellShort, int tooFar, int unknown) {
        public static final Stats NONE = new Stats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /**
     * How a finding reads. WARNING: a route or place to look at, or an answer the check couldn't
     * complete. GOOD: everything planned arrives. NOTE: context, such as where walkable ground
     * leaves the box.
     */
    public enum Level { WARNING, GOOD, NOTE }

    /** A short plain-language result. A view lists warnings first, then the all-clear, then notes. */
    public record Finding(Level level, String text) {}

    /**
     * @param radius the checked box's horizontal radius around the anchor
     * @param progress percent of the walk area and routes done while working
     * @param cells the walk area's standing spots, at most {@link InspectionLimits#MAX_VILLAGE_CELLS}
     * @param walkCells every standing spot in the walk area, even past the cells sent, at most
     *     {@link InspectionLimits#MAX_VILLAGE_AREA}
     * @param unknownChunks chunks the walk area or a route needed that aren't loaded and ticking
     */
    public record View(Status status, Scope scope, Point anchor, int radius, int progress, String note, int requestId,
            long sampledAt, List<List<Span>> schedules, List<Resident> residents, List<Poi> pois, List<Route> routes,
            List<BlockPoint> cells, List<Marker> markers, Stats stats, List<Finding> findings, int walkCells,
            int unknownChunks) {
        public View {
            schedules = schedules.stream().map(List::copyOf).toList();
            residents = List.copyOf(residents);
            pois = List.copyOf(pois);
            routes = List.copyOf(routes);
            cells = List.copyOf(cells);
            markers = List.copyOf(markers);
            findings = List.copyOf(findings);
        }

        /** A result with only a status and a note, such as an unavailable bell. */
        public static View message(Status status, Scope scope, Point anchor, String note) {
            return new View(status, scope, anchor, 0, 0, note, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), Stats.NONE, List.of(), 0, 0);
        }

        public View withRequest(int id, long at) {
            return new View(status, scope, anchor, radius, progress, note, id, at, schedules, residents, pois, routes, cells,
                    markers, stats, findings, walkCells, unknownChunks);
        }

        public View withNote(String text) {
            return new View(status, scope, anchor, radius, progress, text, requestId, sampledAt, schedules, residents, pois,
                    routes, cells, markers, stats, findings, walkCells, unknownChunks);
        }

        /** Whether the walk area holds more standing spots than were sent. */
        public boolean truncated() { return walkCells > cells.size(); }
    }
}
