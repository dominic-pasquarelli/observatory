package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.RouteStep;
import dev.observatory.model.InspectionData.WeakSpot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.server.pathing.Barriers;
import dev.observatory.server.pathing.WalkRules;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * The shortest walk out that a flood found, trimmed for display, with its notable steps ranked so
 * the step most likely to be the way through the boundary comes first. A route has no idea where
 * the pen ends, so the ranking prefers openings over ordinary climbs: a slope inside the pen also
 * jumps, but only a gate, door, gap or fence corner is a hole in the boundary itself.
 * {@code crosses} says whether the route gets through or over something: an opening, a drop, or
 * a jump that comes straight back down.
 */
record EscapeRoute(List<BlockPoint> points, List<WeakSpot> spots, boolean crosses) {
    /** How many steps after a jump to look for the descent that marks climbing over something. */
    private static final int HUMP_REACH = 3;
    /** Ranks up to this one get through or over something rather than just climbing a slope. */
    private static final int CROSSING_RANK = 1;

    EscapeRoute {
        points = List.copyOf(points);
        spots = List.copyOf(spots);
    }

    static EscapeRoute of(WalkRules rules, List<BlockPos> route) {
        record Ranked(WeakSpot spot, int index, int rank) {}
        var found = new ArrayList<Ranked>();
        for (int i = 1; i < route.size(); i++) {
            RouteStep step = Barriers.step(rules, route.get(i - 1), route.get(i));
            if (step == null) continue;
            BlockPos at = route.get(i);
            found.add(new Ranked(new WeakSpot(at.getX(), at.getY(), at.getZ(), step), i, rank(step, route, i)));
        }
        found.sort(Comparator.comparingInt(Ranked::rank).thenComparingInt(Ranked::index));
        var spots = found.stream().limit(InspectionLimits.MAX_WEAK_SPOTS).map(Ranked::spot).toList();

        // Keep the stretch around the best spot; without one, keep the end that leaves the area.
        int limit = InspectionLimits.MAX_ROUTE_POINTS;
        int focus = found.isEmpty() ? route.size() - 1 : found.getFirst().index();
        int start = Math.max(0, Math.min(focus - limit / 2, route.size() - limit));
        var points = route.subList(start, Math.min(route.size(), start + limit)).stream()
                .map(pos -> new BlockPoint(pos.getX(), pos.getY(), pos.getZ())).toList();
        return new EscapeRoute(points, spots, !found.isEmpty() && found.getFirst().rank() <= CROSSING_RANK);
    }

    /** A clause for the most telling step, such as "through an open gate at 4 64 -2". */
    String how() {
        if (spots.isEmpty()) return "through an opening or around the end of a barrier";
        WeakSpot best = spots.getFirst();
        return phrase(best.kind()) + " at " + best.x() + " " + best.y() + " " + best.z();
    }

    static String phrase(RouteStep step) {
        return switch (step) {
            case GAP -> "through a gap one body wide";
            case GATE -> "through an open gate";
            case DOOR -> "through a door";
            case JUMP -> "by jumping up a block";
            case DROP -> "by dropping down";
            case SWIM -> "by swimming";
            case DIAGONAL -> "between diagonal fence posts";
        };
    }

    private static int rank(RouteStep step, List<BlockPos> route, int index) {
        return switch (step) {
            case GATE, DOOR, GAP, DIAGONAL, SWIM -> 0;
            case DROP -> 1;
            case JUMP -> descendsSoon(route, index) ? 1 : 2;
        };
    }

    /** Whether the walk comes back down soon after a jump, as when it climbs over a low wall. */
    private static boolean descendsSoon(List<BlockPos> route, int index) {
        int top = route.get(index).getY();
        for (int j = index + 1; j < route.size() && j <= index + HUMP_REACH; j++) {
            if (route.get(j).getY() < top) return true;
            if (route.get(j).getY() > top) return false;
        }
        return false;
    }
}
