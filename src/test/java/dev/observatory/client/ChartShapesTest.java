package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChartShapesTest {
    private static final double EPSILON = 1e-9;

    @Test void straightLegRibbonKeepsTheLastStretchBeforeTheGate() {
        var route = new Route("east", 1, List.of(new Gate("Entry", new Point(0, 100, 0), 90, null),
                new Gate("Dock", new Point(1_000, 80, 0), 90, null)), null);
        var ribbon = ChartShapes.ribbon(ChartShapes.legs(route).getFirst(), 512, 1.25);
        // Right edge forward, then left edge back. Right of an eastbound course is south.
        assertEquals(4, ribbon.size());
        assertArrayEquals(new double[]{488, 1.25}, ribbon.get(0), EPSILON);
        assertArrayEquals(new double[]{1_000, 1.25}, ribbon.get(1), EPSILON);
        assertArrayEquals(new double[]{1_000, -1.25}, ribbon.get(2), EPSILON);
        assertArrayEquals(new double[]{488, -1.25}, ribbon.get(3), EPSILON);
    }

    @Test void arcsAreSampledOnTheirRadiusBetweenTheGates() {
        var route = new Route("pad", 1, List.of(new Gate("Entry", new Point(0, 100, -20), 90, null),
                new Gate("Pad", new Point(20, 64, 0), 180, Leg.arc(Leg.RIGHT, 0, 0))), null);
        var leg = ChartShapes.legs(route).getFirst();
        var points = ChartShapes.trace(leg, 0);
        assertEquals(31, points.size(), "A quarter turn is drawn in three-degree steps");
        assertEquals(-20, points.getFirst().z());
        assertEquals(20, points.getLast().x());
        points.forEach(point -> assertEquals(20, Math.hypot(point.x(), point.z()), EPSILON));
        assertTrue(ChartShapes.mayReach(leg, 0, 0, 25));
        assertFalse(ChartShapes.mayReach(leg, 0, 0, 10));

        // The client draws a leg it cannot reconstruct as an arc straight, rather than dropping the route.
        var damaged = new Route("pad", 1, List.of(new Gate("Entry", new Point(0, 100, -20), 90, null),
                new Gate("Pad", new Point(40, 64, 0), 180, Leg.arc(Leg.RIGHT, 0, 0))), null);
        assertFalse(ChartShapes.legs(damaged).getFirst().isArc());
    }
}
