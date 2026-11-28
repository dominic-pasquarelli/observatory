package dev.observatory.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.Orientation;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Vector;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AirshipTrackTest {
    private static final UUID ID = new UUID(0, 1);
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final Orientation ORIENTATION = new Orientation(0, 0, 0, 1);

    private final AirshipTrack track = new AirshipTrack();

    @Test void retainsOnlyObservedSamplesAndSegmentsAfterGapsOrLargeJumps() {
        assertNull(track.trajectory());
        var start = new Vector(-0.25, 62.5, -14.0);
        track.update(state(OVERWORLD, start), 1000, 1);
        track.update(state(OVERWORLD, new Vector(31.75, 62.5, -14.0)), 1200, 2);
        track.update(state(OVERWORLD, new Vector(32.75, 62.5, -14.0)), 1600, 4);
        track.update(state(OVERWORLD, new Vector(56.75, 86.5, -14.0)), 1800, 5);
        track.update(state(OVERWORLD, new Vector(57.75, 86.5, -14.0)), 1950, 6);

        var trajectory = track.trajectory();
        assertEquals(AirshipTelemetry.SCHEMA_VERSION, trajectory.schemaVersion());
        assertEquals(AirshipTelemetry.INTERVAL_TICKS, trajectory.intervalTicks());
        assertEquals(new Sample(1000, 1, start, ORIENTATION, true), trajectory.samples().getFirst());
        assertEquals(List.of(1L, 2L, 4L, 5L, 6L), trajectory.samples().stream().map(Sample::sequence).toList());
        assertEquals(List.of(true, false, true, true, false), trajectory.samples().stream().map(Sample::breakBefore).toList());
    }

    @Test void aDimensionTransitionReplacesHistoryAndOldCapturesCannotSwitchItBack() {
        track.update(state(OVERWORLD, new Vector(0, 80, 0)), 1000, 1);
        track.update(state(NETHER, new Vector(0, 82, 0)), 1200, 2);
        track.update(state(OVERWORLD, new Vector(4, 85, 0)), 1100, 1);
        track.update(state(NETHER, new Vector(5, 90, 0)), 1200, 2);

        var trajectory = track.trajectory();
        assertEquals(ID, trajectory.id());
        assertEquals(NETHER, trajectory.dimension());
        assertEquals(List.of(new Sample(1200, 2, new Vector(0, 82, 0), ORIENTATION, true)), trajectory.samples());
    }

    @Test void discardsOldestSamplesWithoutChangingPublishedHistory() {
        track.update(state(OVERWORLD, new Vector(0, 80, 0)), 1000, 1);
        var published = track.trajectory();
        for (int sequence = 2; sequence <= AirshipTelemetry.MAX_TRAJECTORY_SAMPLES + 2; sequence++) {
            track.update(state(OVERWORLD, new Vector(sequence, 80, 0)), 1000L + sequence * 200L, sequence);
        }

        var retained = track.trajectory().samples();
        assertEquals(AirshipTelemetry.MAX_TRAJECTORY_SAMPLES, retained.size());
        assertEquals(3, retained.getFirst().sequence());
        assertTrue(retained.getFirst().breakBefore());
        assertFalse(retained.get(1).breakBefore());
        assertEquals(AirshipTelemetry.MAX_TRAJECTORY_SAMPLES + 2, retained.getLast().sequence());
        assertEquals(1, published.samples().size());
        assertThrows(UnsupportedOperationException.class, () -> retained.removeFirst());
    }

    @Test void snapshotOwnsItsRowsAndKeepsUnknownMotionOptional() {
        var ship = new State(ID, OVERWORLD, "Example", new Vector(0, 70, -2), null, null, null, null);
        var states = new ArrayList<>(List.of(ship));
        var snapshot = new Snapshot(1, 0, 0, 4, "available", false, states);
        states.clear();

        assertEquals(List.of(ship), snapshot.airships());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.airships().clear());
        assertNull(ship.linearVelocity());
        assertNull(ship.angularVelocity());
        assertThrows(IllegalArgumentException.class, () -> new Vector(Double.NaN, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Orientation(0, Double.POSITIVE_INFINITY, 0, 1));
    }

    private static State state(String dimension, Vector position) {
        return new State(ID, dimension, "Example", position, ORIENTATION, 0.0, null, null);
    }
}
