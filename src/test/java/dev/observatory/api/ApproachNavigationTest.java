package dev.observatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry.Orientation;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.Route;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApproachNavigationTest {
    private static final UUID ID = new UUID(0, 7);
    private static final long NOW = 12_000;
    private static final double EPSILON = 1e-8;
    private static final String WORLD = "minecraft:overworld";

    @Test void computesIndependentCompassHeadingsAndSignedGuidance() {
        var route = new Route("harbor", "Harbor", WORLD, 3,
                List.of(gate(5, 100, 0, 0), gate(5, 100, -10, 356)));
        var ship = ship(WORLD, new Vector(9, 103, -10), null, 164.0, new Vector(5, 0, 0), null);
        var guidance = ApproachNavigation.guide(route, 1, ID, frame(ship), 0, NOW);

        assertEquals("ready", guidance.status());
        assertEquals(2, guidance.gateCount());
        assertEquals(4, guidance.crossTrack(), EPSILON);
        assertEquals(3, guidance.altitudeError(), EPSILON);
        assertEquals(5, guidance.distanceToGate(), EPSILON);
        assertEquals(0, guidance.courseDegrees(), EPSILON);
        assertEquals(344, guidance.noseHeadingDegrees(), EPSILON);
        assertEquals(12, guidance.headingErrorDegrees(), EPSILON);
        assertEquals(90, guidance.groundTrackDegrees(), EPSILON);
        assertFalse(guidance.withinGate());
    }

    @Test void evaluatesTheCalibratedReferencePositionAndRotationalVelocity() {
        var dock = new Gate("Dock", 0, 90, -2, 180, 1, 1, 10, 1.5);
        var route = new Route("roof", "Roof", WORLD, 7, List.of(gate(0, 95, -2, 180), dock));
        double half = Math.sqrt(0.5);
        var ship = ship(WORLD, new Vector(0, 90, 0), new Orientation(0, half, 0, half),
                75.0, new Vector(3, 0, 0), new Vector(0, 1, 0));
        var guidance = ApproachNavigation.guide(route, 1, ID, frame(ship), 90, new Vector(2, 0, 0), NOW);

        assertEquals(-2, guidance.position().z(), EPSILON);
        assertEquals(ship.position(), guidance.pivotPosition());
        assertEquals(180, guidance.noseHeadingDegrees(), EPSILON);
        assertEquals(1, guidance.currentSpeed(), EPSILON);
        assertEquals(90, guidance.groundTrackDegrees(), EPSILON);
        assertNull(guidance.courseDegrees());
        assertNull(guidance.crossTrack());
        assertTrue(guidance.withinGate());
        assertFalse(ApproachNavigation.guide(route, 1, ID, frame(ship), 90, NOW).withinGate());
    }

    @Test void distinguishesGateAltitudeFromTheIncomingDescentProfile() {
        var route = new Route("descent", "Descent", WORLD, 1,
                List.of(gate(0, 120, 0, 90), gate(100, 80, 0, 90)));
        var midway = ship(WORLD, new Vector(50, 102, 10), null, -90.0, null, null);
        var guidance = ApproachNavigation.guide(route, 1, ID, frame(midway), 0, NOW);
        assertEquals(100, guidance.pathAltitude(), EPSILON);
        assertEquals(2, guidance.verticalPathError(), EPSILON);
        assertEquals(22, guidance.altitudeError(), EPSILON);
        assertEquals(10, guidance.crossTrack(), EPSILON);

        var past = ship(WORLD, new Vector(150, 88, 0), null, -90.0, null, null);
        assertEquals(80, ApproachNavigation.guide(route, 1, ID, frame(past), 0, NOW).pathAltitude(), EPSILON);
    }

    @Test void staleIncompleteAndDimensionMismatchedFramesCannotSatisfyGate() {
        var route = new Route("west", "West", WORLD, 1,
                List.of(gate(10, 90, 0, 270), new Gate("Dock", 0, 90, 0, 270, 1, 1, 10, 1.0)));
        var atDock = new Vector(0, 90, 0);
        var unknownVelocity = ship(WORLD, atDock, null, 90.0, null, null);
        var current = frame(unknownVelocity);
        var guidance = ApproachNavigation.guide(route, 1, ID, current, 0, NOW);
        assertNull(guidance.currentSpeed());
        assertNull(guidance.groundTrackDegrees());
        assertFalse(guidance.withinGate());

        var actual = ship(WORLD, atDock, null, 90.0, new Vector(0, 0, 0), null);
        assertTrue(ApproachNavigation.guide(route, 1, ID, frame(actual), 0, NOW).withinGate());
        var stale = ApproachNavigation.guide(route, 1, ID, frame(actual), 0, NOW + 3_000);
        assertEquals("stale", stale.status());
        assertNull(stale.position());
        assertFalse(stale.withinGate());
        var wrongWorld = ship("minecraft:the_nether", atDock, null, 90.0, new Vector(0, 0, 0), null);
        assertEquals("wrong_dimension", ApproachNavigation.guide(route, 1, ID, frame(wrongWorld), 0, NOW).status());
        assertEquals("reference_unavailable",
                ApproachNavigation.guide(route, 1, ID, frame(actual), 0, new Vector(0, 1, 0), NOW).status());
        assertEquals("airship_unavailable",
                ApproachNavigation.guide(route, 1, new UUID(0, 8), current, 0, NOW).status());
        assertThrows(IllegalArgumentException.class,
                () -> ApproachNavigation.guide(route, 2, ID, current, 0, NOW));
    }

    @Test void draftDiscardsPreviousSegmentAndKeepsTheRecordedDockPose() {
        var identity = new Orientation(0, 0, 0, 1);
        var track = new Trajectory(1, ID, WORLD, 4, List.of(
                new Sample(200, 1, new Vector(-50, 125, 44), identity, true),
                new Sample(400, 2, new Vector(-50, 126, 44), identity, false),
                new Sample(600, 3, new Vector(0, 126, 0), identity, true),
                new Sample(800, 4, new Vector(0, 120, 5), null, false),
                new Sample(1_000, 5, new Vector(0, 114, 13), identity, false),
                new Sample(1_200, 6, new Vector(0, 110, 20), identity, false),
                new Sample(1_400, 7, new Vector(0, 110, 20), new Orientation(0, 1, 0, 0), false)));

        var draft = ApproachNavigation.draft("Wanderer", track, 0).orElseThrow();
        assertEquals(List.of("Entry", "Lineup", "Final", "Dock"), draft.gates().stream().map(Gate::name).toList());
        assertEquals(3, draft.firstSequence());
        assertEquals(7, draft.lastSequence());
        assertEquals(1_400, draft.sampledAt());
        assertEquals(0, draft.gates().getLast().headingDegrees(), EPSILON);
        assertTrue(draft.inferredHeadings());
        assertTrue(ApproachNavigation.draft("Wanderer",
                new Trajectory(1, ID, WORLD, 4, track.samples().subList(1, 3)), 0).isEmpty());
    }

    @Test void unusablePhysicsValuesCannotProduceNonFiniteJsonOrSatisfyASpeedCap() {
        var route = new Route("roof", "Roof", WORLD, 1,
                List.of(gate(0, 110, 0, 180), new Gate("Dock", 0, 100, 0, 180, 2, 2, 10, 1.0)));
        var extreme = new Vector(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE);
        var pivot = ship(WORLD, extreme, new Orientation(0, 0, 0, 1), 0.0, null, null);
        assertEquals("telemetry_unavailable", ApproachNavigation.guide(route, 1, ID, frame(pivot), 0, NOW).status());

        var velocity = ship(WORLD, new Vector(0, 100, 0), new Orientation(0, 0, 0, 1), 0.0, extreme, extreme);
        var guidance = ApproachNavigation.guide(route, 1, ID, frame(velocity), 0, new Vector(0, 0, 2), NOW);
        assertEquals("ready", guidance.status());
        assertNull(guidance.currentSpeed());
        assertNull(guidance.groundTrackDegrees());
        assertFalse(guidance.withinGate());
    }

    private static Gate gate(double x, double y, double z, double heading) {
        return new Gate("Gate", x, y, z, heading, 2, 2, 15, null);
    }

    private static State ship(String dimension, Vector pivot, Orientation orientation, Double yaw, Vector velocity,
            Vector angularVelocity) {
        return new State(ID, dimension, "Wanderer", pivot, orientation, yaw, velocity, angularVelocity);
    }

    private static Snapshot frame(State ship) {
        return new Snapshot(1, NOW - 100, 10, 4, "available", false, List.of(ship));
    }
}
