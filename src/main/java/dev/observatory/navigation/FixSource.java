package dev.observatory.navigation;

import dev.observatory.api.ProcedureNavigation.Fix;
import java.util.Map;

/** The saved waypoints that procedures and approaches may use as fixes. */
@FunctionalInterface
public interface FixSource {
    /** A save without waypoints. */
    FixSource NONE = Map::of;

    /** Every saved {@code manual} waypoint with absolute coordinates and no expiry, by ID. The map is immutable. */
    Map<String, Fix> fixes();
}
