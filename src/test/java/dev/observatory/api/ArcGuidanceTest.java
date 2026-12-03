package dev.observatory.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.Guidance;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.PathPoint;
import dev.observatory.api.ApproachNavigation.Route;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Curved legs, their guidance and the densified reference path. */
class ArcGuidanceTest {
    private static final UUID ID = new UUID(0, 9);
    private static final long NOW = 50_000;
    private static final double EPSILON = 1e-9;
    private static final String WORLD = "minecraft:overworld";
    // North of the origin, then east of it: a quarter turn clockwise or three quarters counterclockwise.
    private static final Gate NORTH = gate(0, 100, -10, 90, null);

    @Test void rightTurnIsClockwiseWithCrossTrackPositiveTowardTheCentre() {
        var route = route(NORTH, gate(10, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0)));
        var leg = route.legs().getFirst();
        assertEquals(90, leg.sweepDegrees(), EPSILON);
        assertEquals(10 * Math.PI / 2, leg.length(), EPSILON);

        // Halfway round, two blocks inside the arc: right of a clockwise track.
        double bearing = Math.toRadians(45);
        var guidance = guide(route, 1, new Vector(8 * Math.sin(bearing), 95, -8 * Math.cos(bearing)));
        assertEquals("arc", guidance.legType());
        assertEquals(2, guidance.crossTrack(), EPSILON);
        assertEquals(135, guidance.desiredTrackDegrees(), EPSILON);
        assertEquals(180, guidance.courseDegrees(), EPSILON);
        assertEquals(90, guidance.pathAltitude(), EPSILON);
        assertEquals(5, guidance.verticalPathError(), EPSILON);
        assertEquals(10 * Math.toRadians(45), guidance.alongTrackRemaining(), EPSILON);
        assertEquals(8, guidance.arc().distanceFromCenter(), EPSILON);
        assertEquals(45, guidance.arc().progressDegrees(), EPSILON);
        assertEquals("right", guidance.arc().turn());
    }

    @Test void leftTurnCanWrapMoreThanHalfwayAroundTheCentre() {
        var route = route(NORTH, gate(10, 82, 0, 0, Leg.arc(Leg.LEFT, 0, 0)));
        var leg = route.legs().getFirst();
        assertEquals(270, leg.sweepDegrees(), EPSILON);
        assertEquals(270, leg.startCourseDegrees(), EPSILON);
        assertEquals(0, leg.endCourseDegrees(), EPSILON);

        // Northwest of the centre, two blocks outside: right of a counterclockwise track.
        double bearing = Math.toRadians(315);
        var guidance = guide(route, 1, new Vector(12 * Math.sin(bearing), 99, -12 * Math.cos(bearing)));
        assertEquals(2, guidance.crossTrack(), EPSILON);
        assertEquals(225, guidance.desiredTrackDegrees(), EPSILON);
        assertEquals(45, guidance.arc().progressDegrees(), EPSILON);
        assertEquals(100 - 18.0 * 45 / 270, guidance.pathAltitude(), EPSILON);
        assertEquals(10 * Math.toRadians(225), guidance.alongTrackRemaining(), EPSILON);

        // Southwest is three quarters of the way round, not the short way back to the start.
        var later = guide(route, 1, new Vector(-10 * Math.sin(Math.toRadians(45)), 90, 10 * Math.cos(Math.toRadians(45))));
        assertEquals(135, later.arc().progressDegrees(), EPSILON);
        assertEquals(0, later.crossTrack(), 1e-12);
    }

    @Test void projectionsBeyondTheArcClampToTheNearerEnd() {
        var route = route(NORTH, gate(10, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0)));

        // Thirty degrees past the end: the remaining gap back to the start is much larger.
        var past = guide(route, 1, polar(120, 10, 70));
        assertEquals(90, past.arc().progressDegrees(), EPSILON);
        assertEquals(180, past.desiredTrackDegrees(), EPSILON);
        assertEquals(80, past.pathAltitude(), EPSILON);
        assertEquals(0, past.alongTrackRemaining(), EPSILON);

        var before = guide(route, 1, polar(330, 10, 120));
        assertEquals(0, before.arc().progressDegrees(), EPSILON);
        assertEquals(90, before.desiredTrackDegrees(), EPSILON);
        assertEquals(100, before.pathAltitude(), EPSILON);
        assertEquals(20, before.verticalPathError(), EPSILON);
    }

    @Test void trackAndCrossTrackAreUnavailableNearTheCentre() {
        var route = route(NORTH, gate(10, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0)));
        var centred = guide(route, 1, new Vector(0.5, 90, -0.5));
        assertEquals("ready", centred.status());
        assertNull(centred.crossTrack());
        assertNull(centred.desiredTrackDegrees());
        assertEquals(Math.sqrt(0.5), centred.arc().distanceFromCenter(), EPSILON);
        assertEquals(180, centred.courseDegrees(), EPSILON);

        var exact = guide(route, 1, new Vector(0, 90, 0));
        assertNull(exact.crossTrack());
        assertEquals(0, exact.arc().progressDegrees(), EPSILON);
        assertTrue(Double.isFinite(exact.pathAltitude()));

        var unavailable = ApproachNavigation.guide(route, 1, ID, null, 0, NOW);
        assertEquals("telemetry_unavailable", unavailable.status());
        assertEquals(180, unavailable.courseDegrees(), EPSILON);
        assertNull(unavailable.desiredTrackDegrees());
        assertNull(unavailable.arc().distanceFromCenter());
        assertEquals(90, unavailable.arc().sweepDegrees(), EPSILON);
        assertNull(unavailable.conflicts());
    }

    @Test void arcsRequireMatchingRadiiAndARealTurn() {
        // 0.5 blocks is the absolute allowance below 50 blocks of radius.
        assertDoesNotThrow(() -> route(NORTH, gate(10.5, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));
        assertThrows(IllegalArgumentException.class, () -> route(NORTH, gate(10.51, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));
        // 1% of the previous gate's radius applies above that.
        var far = gate(0, 100, -100, 90, null);
        assertDoesNotThrow(() -> route(far, gate(101, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));
        assertThrows(IllegalArgumentException.class, () -> route(far, gate(101.01, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));

        assertThrows(IllegalArgumentException.class, () -> route(gate(0, 100, -0.9, 90, null),
                gate(0.9, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));
        assertThrows(IllegalArgumentException.class, () -> route(gate(0, 100, -4_097, 90, null),
                gate(4_097, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))));
        // Both gates on one bearing cannot sweep.
        assertThrows(IllegalArgumentException.class, () -> route(NORTH, gate(0, 80, -10.3, 0, Leg.arc(Leg.LEFT, 0, 0))));
        assertThrows(IllegalArgumentException.class, () -> route(gate(0, 100, -10, 90, Leg.arc(Leg.RIGHT, 0, 0)),
                gate(10, 80, 0, 180, null)));
        assertThrows(IllegalArgumentException.class, () -> new Leg("arc", "up", 0.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new Leg("straight", "left", null, null));

        // An explicit straight leg is today's straight leg.
        assertEquals(gate(10, 80, 0, 180, null), gate(10, 80, 0, 180, Leg.straight()));
    }

    @Test void straightLegsKeepTheirGuidanceAndGainAlongTrackDistance() {
        var route = route(gate(0, 120, 0, 90, null), gate(100, 80, 0, 90, Leg.straight()));
        var guidance = guide(route, 1, new Vector(50, 102, 10));
        assertEquals("straight", guidance.legType());
        assertEquals(10, guidance.crossTrack(), EPSILON);
        assertEquals(100, guidance.pathAltitude(), EPSILON);
        assertEquals(90, guidance.desiredTrackDegrees(), EPSILON);
        assertEquals(50, guidance.alongTrackRemaining(), EPSILON);
        assertNull(guidance.arc());

        var entry = guide(route, 0, new Vector(-5, 120, 0));
        assertEquals("entry", entry.legType());
        assertEquals(90, entry.desiredTrackDegrees(), EPSILON);
        assertNull(entry.alongTrackRemaining());
    }

    @Test void landingZoneGuidanceMeasuresFromTheTouchdownSurface() {
        var definition = new LandingZoneDefinition("Pad", "landing_pad", WORLD, 10, 64, 0, 6, null, 2.0);
        var zone = LandingZone.of("pad", 4, definition);
        var route = new Route("pad-approach", "Pad", WORLD, 1,
                List.of(NORTH, gate(10, 80, 0, 180, Leg.arc(Leg.RIGHT, 0, 0))), "pad");
        var slow = ApproachNavigation.guide(route, 1, ID, frame(new Vector(14, 70, 3), new Vector(1, 0, 0)), 0,
                null, zone, List.of(), 15, NOW).landingZone();
        assertEquals("pad", slow.id());
        assertEquals(5, slow.horizontalDistance(), EPSILON);
        assertTrue(slow.inside());
        assertEquals(6, slow.heightAboveSurface(), EPSILON);
        assertTrue(slow.withinTouchdownSpeed());

        var fast = ApproachNavigation.guide(route, 1, ID, frame(new Vector(17, 70, 0), new Vector(0, -3, 0)), 0,
                null, zone, List.of(), 15, NOW).landingZone();
        assertFalse(fast.inside());
        assertFalse(fast.withinTouchdownSpeed());
        var unknown = ApproachNavigation.guide(route, 1, ID, frame(new Vector(14, 70, 3), null), 0,
                null, zone, List.of(), 15, NOW).landingZone();
        assertNull(unknown.withinTouchdownSpeed());

        var other = LandingZone.of("other", 1, definition);
        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.guide(route, 1, ID,
                frame(new Vector(14, 70, 3), null), 0, null, other, List.of(), 15, NOW));
    }

    @Test void pathIsContinuousAcrossStraightAndArcJoins() {
        // East along a straight leg, a tangent quarter turn to the right, then south.
        var route = route(gate(-20, 100, -10, 90, null), gate(0, 100, -10, 90, null),
                gate(10, 90, 0, 180, Leg.arc(Leg.RIGHT, 0, 0)), gate(10, 80, 30, 180, null));
        var geometry = ApproachNavigation.geometry(route, 4);
        var path = geometry.path();
        assertEquals(4, geometry.spacing());
        assertEquals(50 + 5 * Math.PI, geometry.length(), EPSILON);
        assertEquals(1 + 5 + 4 + 8, path.size());

        for (Gate gate : route.gates()) {
            assertTrue(path.stream().anyMatch(point -> point.x() == gate.x() && point.y() == gate.y()
                    && point.z() == gate.z()), "Every gate lies on the path");
        }
        for (int index = 1; index < path.size(); index++) {
            PathPoint previous = path.get(index - 1), point = path.get(index);
            double step = point.distance() - previous.distance();
            assertTrue(step > 0 && step <= 4 + EPSILON, "Distance increases by at most the spacing");
            assertTrue(Math.hypot(point.x() - previous.x(), point.z() - previous.z()) <= step + EPSILON,
                    "Consecutive points are no further apart than the distance between them");
            double turn = Math.abs(ApproachNavigation.normalizeHeading(point.courseDegrees() - previous.courseDegrees() + 180) - 180);
            assertTrue(turn <= 22.5 + EPSILON, "Tangent joins keep the course continuous");
        }
        PathPoint middle = path.stream().filter(point -> point.leg() == 2).toList().get(1);
        assertEquals(10, Math.hypot(middle.x(), middle.z()), EPSILON);
        assertEquals(geometry.length(), path.getLast().distance(), EPSILON);
        assertEquals(1, path.getFirst().leg());
        assertEquals(3, path.getLast().leg());
    }

    @Test void longPathsCoarsenToStayWithinThePointLimit() {
        var route = route(gate(0, 100, 0, 90, null), gate(1_000_000, 100, 0, 90, null),
                gate(1_000_000, 50, 0, 90, null));
        var geometry = ApproachNavigation.geometry(route, 0.5);
        assertTrue(geometry.path().size() <= ApproachNavigation.MAX_PATH_POINTS);
        assertTrue(geometry.spacing() > 0.5);
        assertEquals(0.5, geometry.requestedSpacing());
        var last = geometry.path().getLast();
        assertEquals(50, last.y());
        assertNull(last.courseDegrees(), "A vertical-only leg has no course");
        assertEquals(1_000_000, last.distance(), EPSILON);

        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.geometry(route, 0.4));
        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.geometry(route, 65));
        assertEquals(1 + 2 + 1, ApproachNavigation.geometry(route(gate(0, 100, 0, 90, null),
                gate(128, 100, 0, 90, null), gate(128, 90, 0, 90, null)), 64).path().size());
    }

    private static Route route(Gate... gates) { return new Route("arc", "Arc", WORLD, 1, List.of(gates)); }

    private static Gate gate(double x, double y, double z, double heading, Leg leg) {
        return new Gate("Gate", x, y, z, heading, 2, 2, 15, null, leg);
    }

    private static Vector polar(double bearing, double radius, double y) {
        double radians = Math.toRadians(bearing);
        return new Vector(radius * Math.sin(radians), y, -radius * Math.cos(radians));
    }

    private static Guidance guide(Route route, int gate, Vector position) {
        return ApproachNavigation.guide(route, gate, ID, frame(position, null), 0, NOW);
    }

    private static Snapshot frame(Vector position, Vector velocity) {
        var ship = new State(ID, WORLD, "Arc ship", position, null, 0.0, velocity, null);
        return new Snapshot(1, NOW - 50, 3, 4, "available", false, List.of(ship));
    }
}
