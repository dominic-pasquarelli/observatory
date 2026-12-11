package dev.observatory.village;

import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Span;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Pure rules of the village check's planned routes: which places a villager walks between
 * through a day, and how a chain of path searches toward a place ends. No Minecraft classes, so
 * the rules are unit-tested on their own. See docs/VILLAGE_CHECK.md.
 */
public final class VillageRoutes {
    /**
     * Path searches planned toward one place at most. One search covers at most the follow range,
     * 48 blocks of walking for a villager; a villager whose path ends short searches again from
     * where it stopped.
     */
    public static final int MAX_SEARCHES = 4;
    public static final int DAY_TICKS = 24000;

    private VillageRoutes() {}

    /**
     * The places a villager visits in schedule order through one day, starting with home, among
     * the places it has. A place counts when its activity appears in the schedule. Empty when it
     * has fewer than two such places, so there is nothing to walk between.
     */
    public static List<Purpose> dayOrder(List<Span> schedule, Set<Purpose> places) {
        if (schedule.isEmpty()) return List.of();
        var present = EnumSet.noneOf(Purpose.class);
        for (Span span : schedule) {
            Purpose purpose = Purpose.of(span.activity());
            if (purpose != null && places.contains(purpose)) present.add(purpose);
        }
        if (present.size() < 2) return List.of();
        // Visit order follows the first span of each activity after the day's rest begins.
        int restStart = -1;
        for (Span span : schedule) if (span.activity() == Activity.REST) restStart = span.tick();
        int origin = restStart < 0 ? 0 : restStart;
        var order = new ArrayList<Purpose>();
        int count = schedule.size();
        int first = 0;
        for (int index = 0; index < count; index++) if (schedule.get(index).tick() <= origin) first = index;
        for (int step = 0; step < count; step++) {
            Purpose purpose = Purpose.of(schedule.get((first + step) % count).activity());
            if (purpose != null && present.contains(purpose) && !order.contains(purpose)) order.add(purpose);
        }
        return List.copyOf(order);
    }

    /** The activity a schedule gives at a time of day: the last span starting at or before it. */
    public static Activity activityAt(List<Span> schedule, long dayTime) {
        if (schedule.isEmpty()) return Activity.OTHER;
        int time = (int) Math.floorMod(dayTime, (long) DAY_TICKS);
        Activity activity = schedule.get(schedule.size() - 1).activity();
        for (Span span : schedule) {
            if (span.tick() <= time) activity = span.activity();
            else break;
        }
        return activity;
    }

    /** Blocks between two positions summed along each axis, as villager brains measure. */
    public static int manhattan(int ax, int ay, int az, int bx, int by, int bz) {
        return Math.abs(ax - bx) + Math.abs(ay - by) + Math.abs(az - bz);
    }

    /**
     * How a chain of searches toward a place ends.
     *
     * @param searched whether any search ran and returned a route
     * @param reached whether the last search reached its target
     * @param gap blocks from the route's end to the place, summed along each axis
     * @param unknown whether a search needed blocks that aren't loaded
     */
    public static Outcome outcome(Purpose purpose, boolean searched, boolean reached, int gap, boolean unknown) {
        if (unknown) return Outcome.UNKNOWN;
        if (!searched) return Outcome.NO_ROUTE;
        if (reached) return Outcome.REACHED;
        return gap <= purpose.arrive() ? Outcome.CLOSE : Outcome.SHORT;
    }

    /** Whether a villager this far from a place walks to it in random hops instead of planning a route. */
    public static boolean tooFar(Purpose purpose, int distance) { return distance > purpose.straight(); }

    /**
     * Whether a villager searches again after a search that didn't reach: the search began
     * {@code startGap} blocks from the place and ended {@code endGap} from it. It does while the
     * route brought it closer without arriving, up to {@link #MAX_SEARCHES}.
     */
    public static boolean searchAgain(Purpose purpose, int searches, int startGap, int endGap) {
        return searches < MAX_SEARCHES && endGap < startGap && endGap > purpose.arrive();
    }
}
