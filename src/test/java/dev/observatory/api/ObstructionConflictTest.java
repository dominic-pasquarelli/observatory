package dev.observatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Conflict;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.Obstruction;
import dev.observatory.api.ApproachNavigation.ObstructionDefinition;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ApproachNavigation.Shape;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Predicted entries into buffered obstruction volumes along a craft's observed velocity. */
class ObstructionConflictTest {
    private static final UUID ID = new UUID(0, 11);
    private static final long NOW = 80_000;
    private static final double EPSILON = 1e-9;
    private static final String WORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final Vector ORIGIN = new Vector(0, 100, 0);
    private static final Vector NORTHBOUND = new Vector(0, 0, -10);

    @Test void cylinderEntryUsesTheBufferedRadius() {
        var tower = obstruction("tower", 4.0, new Cylinder(0, -100, 5, 0, 200));
        var conflict = only(ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, List.of(tower), 15));
        assertFalse(conflict.inside());
        assertEquals(9.1, conflict.secondsToEntry(), EPSILON);
        assertEquals(-91, conflict.entry().z(), EPSILON);
        assertEquals(100, conflict.entry().y());
        assertEquals("Tower", conflict.name());
        assertTrue(ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, List.of(tower), 9).isEmpty());

        // Passing above the inflated top is clear; the default buffer adds four blocks on every side.
        var low = obstruction("low", null, new Cylinder(0, -100, 5, 0, 95));
        assertEquals(4, low.buffer(), EPSILON);
        assertTrue(ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, List.of(low), 15).isEmpty());
        var reachable = obstruction("reachable", null, new Cylinder(0, -100, 5, 0, 96));
        assertEquals(1, ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, List.of(reachable), 15).size());
    }

    @Test void boxBufferInflatesEveryAxis() {
        var hangar = new Box(10, 0, -5, 20, 50, 5);
        var eastbound = new Vector(4, 0, 0);
        var above = new Vector(0, 51, 0);
        assertTrue(ApproachNavigation.predictConflicts(above, eastbound, List.of(obstruction("hangar", 0.0, hangar)), 15)
                .isEmpty());
        var conflict = only(ApproachNavigation.predictConflicts(above, eastbound,
                List.of(obstruction("hangar", 2.0, hangar)), 15));
        assertEquals(2, conflict.secondsToEntry(), EPSILON);
        assertEquals(new Vector(8, 51, 0), conflict.entry());

        // A craft moving away from a box it is beside never enters it.
        assertTrue(ApproachNavigation.predictConflicts(new Vector(7, 20, 0), new Vector(-4, 0, 0),
                List.of(obstruction("hangar", 0.0, hangar)), 15).isEmpty());
    }

    @Test void currentEntriesAreReportedWithOrWithoutVelocity() {
        var pad = obstruction("pad", 4.0, new Cylinder(3, 0, 2, 90, 99));
        for (Vector velocity : new Vector[]{null, new Vector(0, 0, 0), NORTHBOUND}) {
            var conflict = only(ApproachNavigation.predictConflicts(ORIGIN, velocity, List.of(pad), 15));
            assertTrue(conflict.inside());
            assertEquals(0, conflict.secondsToEntry());
            assertEquals(ORIGIN, conflict.entry());
        }
        // Without velocity, nothing ahead is predicted.
        var ahead = obstruction("ahead", 0.0, new Cylinder(0, -20, 5, 0, 200));
        assertTrue(ApproachNavigation.predictConflicts(ORIGIN, null, List.of(ahead), 15).isEmpty());
        assertTrue(ApproachNavigation.predictConflicts(ORIGIN, new Vector(0, 0, 0), List.of(ahead), 15).isEmpty());
    }

    @Test void conflictsAreSortedByEntryAndCappedAtSixteen() {
        var hazards = new ArrayList<Obstruction>();
        for (int index = 20; index >= 1; index--) {
            hazards.add(obstruction("pylon-" + (char) ('a' + index), 0.0, new Cylinder(0, -10.0 * index - 5, 2, 0, 200)));
        }
        hazards.add(obstruction("pylon-tie", 0.0, new Cylinder(0, -15, 2, 0, 200)));
        hazards.add(obstruction("elsewhere", 0.0, new Cylinder(0, -15, 2, 0, 200), NETHER));

        var result = ApproachNavigation.hazards(ID, frame(WORLD, NORTHBOUND), hazards, 120, null, NOW);
        assertEquals("ready", result.status());
        assertEquals(WORLD, result.dimension());
        assertEquals(ApproachNavigation.MAX_CONFLICTS, result.conflicts().size());
        assertTrue(result.conflictsTruncated());
        assertEquals(List.of("pylon-b", "pylon-tie", "pylon-c"),
                result.conflicts().subList(0, 3).stream().map(Conflict::obstructionId).toList());
        for (int index = 1; index < result.conflicts().size(); index++) {
            assertTrue(result.conflicts().get(index - 1).secondsToEntry() <= result.conflicts().get(index).secondsToEntry());
        }

        var few = ApproachNavigation.hazards(ID, frame(WORLD, NORTHBOUND), hazards, 3, null, NOW);
        assertFalse(few.conflictsTruncated());
        assertEquals(3, few.conflicts().size());
        var nether = ApproachNavigation.hazards(ID, frame(NETHER, NORTHBOUND), hazards, 15, null, NOW);
        assertEquals(List.of("elsewhere"), nether.conflicts().stream().map(Conflict::obstructionId).toList());
    }

    @Test void lookaheadIsBoundedAndUnusableTelemetryReportsNoPrediction() {
        var tower = List.of(obstruction("tower", 4.0, new Cylinder(0, -100, 5, 0, 200)));
        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, tower, 0.5));
        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, tower, 121));
        assertThrows(IllegalArgumentException.class, () -> ApproachNavigation.hazards(ID, frame(WORLD, NORTHBOUND), tower,
                Double.NaN, null, NOW));
        assertEquals(1, ApproachNavigation.predictConflicts(ORIGIN, NORTHBOUND, tower, 120).size());

        var stale = ApproachNavigation.hazards(ID, frame(WORLD, NORTHBOUND), tower, 15, null, NOW + 5_000);
        assertEquals("stale", stale.status());
        assertNull(stale.conflicts());
        assertEquals("airship_unavailable",
                ApproachNavigation.hazards(new UUID(0, 12), frame(WORLD, NORTHBOUND), tower, 15, null, NOW).status());
        assertEquals("reference_unavailable",
                ApproachNavigation.hazards(ID, frame(WORLD, NORTHBOUND), tower, 15, new Vector(0, 0, 3), NOW).status());

        var extreme = new Vector(Double.MAX_VALUE, 0, 0);
        var unusable = ApproachNavigation.hazards(ID, frame(WORLD, extreme), tower, 15, null, NOW);
        assertEquals("ready", unusable.status());
        assertTrue(unusable.conflicts().isEmpty());
    }

    @Test void guidanceChecksObstructionsInTheRouteDimension() {
        var route = new Route("north", "North", WORLD, 2, List.of(
                new Gate("Entry", 0, 100, 0, 0, 2, 2, 15, null), new Gate("Dock", 0, 100, -200, 0, 2, 2, 15, null)));
        var hazards = List.of(obstruction("tower", 4.0, new Cylinder(0, -100, 5, 0, 200)),
                obstruction("portal", 4.0, new Cylinder(0, -50, 5, 0, 200), NETHER));
        var guidance = ApproachNavigation.guide(route, 1, ID, frame(WORLD, NORTHBOUND), 0, null, null, hazards, 30, NOW);
        assertEquals(30, guidance.lookaheadSeconds());
        assertEquals(List.of("tower"), guidance.conflicts().stream().map(Conflict::obstructionId).toList());
        assertFalse(guidance.conflictsTruncated());
        assertEquals(List.of(), ApproachNavigation.guide(route, 1, ID, frame(WORLD, NORTHBOUND), 0, NOW).conflicts());
    }

    @Test void shapesAreBoundedAxisAlignedVolumes() {
        assertThrows(IllegalArgumentException.class, () -> new Cylinder(0, 0, 0.4, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new Cylinder(0, 0, 4_097, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new Cylinder(0, 0, 4, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> new Box(0, 0, 0, 8_193, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Box(0, 0, 0, 1, -1, 1));
        new Box(0, -64, 0, 8_192, 8_128, 8_192);
        assertThrows(IllegalArgumentException.class, () -> new ObstructionDefinition("Tower", WORLD, 256.5,
                new Cylinder(0, 0, 4, 0, 10)));
        assertThrows(IllegalArgumentException.class, () -> new ObstructionDefinition("Tower", WORLD, -1.0,
                new Cylinder(0, 0, 4, 0, 10)));
    }

    private static Conflict only(List<Conflict> conflicts) {
        assertEquals(1, conflicts.size());
        return conflicts.getFirst();
    }

    private static Obstruction obstruction(String id, Double buffer, Shape shape) {
        return obstruction(id, buffer, shape, WORLD);
    }

    private static Obstruction obstruction(String id, Double buffer, Shape shape, String dimension) {
        String name = Character.toUpperCase(id.charAt(0)) + id.substring(1);
        return Obstruction.of(id, 1, new ObstructionDefinition(name, dimension, buffer, shape));
    }

    private static Snapshot frame(String dimension, Vector velocity) {
        var ship = new State(ID, dimension, "Hazard ship", ORIGIN, null, 0.0, velocity, null);
        return new Snapshot(1, NOW - 50, 3, 4, "available", false, List.of(ship));
    }
}
