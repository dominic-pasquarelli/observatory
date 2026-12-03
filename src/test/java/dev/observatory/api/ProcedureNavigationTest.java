package dev.observatory.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ProcedureNavigation.AirfieldDefinition;
import dev.observatory.api.ProcedureNavigation.Feed;
import dev.observatory.api.ProcedureNavigation.Fix;
import dev.observatory.api.ProcedureNavigation.ProcedureDefinition;
import dev.observatory.api.ProcedureNavigation.ProcedurePoint;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ProcedureNavigationTest {
    private static final String WORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final double EPSILON = 1e-9;
    private static final LandingZone PAD = new LandingZone("pad", "Roof pad", "landing_pad", WORLD, 1, 0, 64, 0, 6,
            null, null);
    private static final Map<String, Fix> FIXES = Map.of(
            "north", fix("north", 0, 100, -40),
            "east", fix("east", 40, 120, 0),
            "far", fix("far", 0, 150, -200),
            "near", fix("near", 0.5, 70, 0.5),
            "step", fix("step", 1, 70, 0),
            "wide", fix("wide", 60, 100, 0),
            "nether", new Fix("nether", "Nether gate", "dock", NETHER, 0, 70, -40));
    private static final Function<String, Optional<Fix>> LOOKUP = id -> Optional.ofNullable(FIXES.get(id));

    @Test void constraintsBoundAltitudeWindowsAndSpeedLimits() {
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("north", null, 120.0, 100.0, null));
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("north", null, Double.NaN, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("north", null, null, 3e7 + 1, null));
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("north", null, null, null, -0.1));
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("north", null, null, null, 1_024.5));
        assertThrows(IllegalArgumentException.class, () -> new ProcedurePoint("North", null, null, null, null),
                "Fix IDs are waypoint IDs");
        new ProcedurePoint("north", null, 100.0, 100.0, 0.0);
        new ProcedurePoint("north", null, null, null, 1_024.0);
        assertNull(new ProcedurePoint("north", Leg.straight(), null, null, null).leg(), "Straight legs are stored absent");

        // Only a minimum: at or above. Only a maximum: at or below. Both: between. Equal: at.
        assertEquals(120, ProcedureNavigation.nominalAltitude(100, 120.0, null));
        assertEquals(130, ProcedureNavigation.nominalAltitude(130, 120.0, null));
        assertEquals(90, ProcedureNavigation.nominalAltitude(100, null, 90.0));
        assertEquals(80, ProcedureNavigation.nominalAltitude(80, null, 90.0));
        assertEquals(110, ProcedureNavigation.nominalAltitude(150, 100.0, 110.0));
        assertEquals(100, ProcedureNavigation.nominalAltitude(20, 100.0, 110.0));
        assertEquals(105, ProcedureNavigation.nominalAltitude(105, 100.0, 110.0));
        assertEquals(75, ProcedureNavigation.nominalAltitude(200, 75.0, 75.0));
    }

    @Test void sidsAndStarsHaveTheirOwnPointCountsAndZoneRules() {
        assertThrows(IllegalArgumentException.class, () -> sid(points(0)));
        sid(points(1));
        sid(points(ProcedureNavigation.MAX_SID_POINTS));
        assertThrows(IllegalArgumentException.class, () -> sid(points(ProcedureNavigation.MAX_SID_POINTS + 1)));
        assertThrows(IllegalArgumentException.class, () -> star(points(1)));
        star(points(2));
        star(points(ProcedureNavigation.MAX_STAR_POINTS));
        assertThrows(IllegalArgumentException.class, () -> star(points(ProcedureNavigation.MAX_STAR_POINTS + 1)));

        assertThrows(IllegalArgumentException.class, () -> new ProcedureDefinition("Departure", "sid", "field", WORLD,
                null, points(1)), "A SID departs from a zone");
        assertThrows(IllegalArgumentException.class, () -> new ProcedureDefinition("Arrival", "star", "field", WORLD,
                "pad", points(2)), "A STAR has no zone");
        assertThrows(IllegalArgumentException.class, () -> new ProcedureDefinition("Transit", "transition", "field",
                WORLD, null, points(2)));
        assertThrows(IllegalArgumentException.class, () -> new ProcedureDefinition("x".repeat(65), "star", "field",
                WORLD, null, points(2)));
        var arcFirst = List.of(new ProcedurePoint("east", Leg.arc(Leg.RIGHT, 0, 0), null, null, null),
                new ProcedurePoint("north"));
        assertThrows(IllegalArgumentException.class, () -> star(arcFirst), "A STAR's first point has no incoming leg");
        sid(arcFirst);
    }

    @Test void airfieldsValidateIdentsAndListEachZoneOnce() {
        new AirfieldDefinition("Sky harbor", "SKY1", WORLD, List.of("pad"));
        new AirfieldDefinition("Sky harbor", null, WORLD, List.of());
        for (String ident : new String[]{"sky1", "S", "SKY123456", "SKY-1", ""}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new AirfieldDefinition("Sky harbor", ident, WORLD, List.of()), ident);
        }
        assertThrows(IllegalArgumentException.class,
                () -> new AirfieldDefinition("Sky harbor", null, WORLD, List.of("pad", "pad")));
        assertThrows(IllegalArgumentException.class,
                () -> new AirfieldDefinition("Sky harbor", null, WORLD, Collections.nCopies(1, "../pad")));
        var many = new ArrayList<String>();
        for (int index = 0; index <= ProcedureNavigation.MAX_AIRFIELD_ZONES; index++) many.add("zone-" + index);
        assertThrows(IllegalArgumentException.class, () -> new AirfieldDefinition("Sky harbor", null, WORLD, many));
        new AirfieldDefinition("Sky harbor", null, WORLD, many.subList(0, ProcedureNavigation.MAX_AIRFIELD_ZONES));
        assertThrows(IllegalArgumentException.class, () -> new AirfieldDefinition("x".repeat(49), null, WORLD, List.of()));
    }

    @Test void resolutionChecksFixesSeparationAndArcsAtFixPositions() {
        // A fix less than a block from the zone centre, or from the previous fix, cannot follow it.
        assertThrows(IllegalArgumentException.class, () -> resolve(sid(List.of(new ProcedurePoint("near")))));
        resolve(sid(List.of(new ProcedurePoint("step"))));
        assertThrows(IllegalArgumentException.class,
                () -> resolve(star(List.of(new ProcedurePoint("north"), new ProcedurePoint("north")))));

        // Arc radii are measured to the fixes: north is 40 blocks from the centre and wide is 60.
        assertThrows(IllegalArgumentException.class, () -> resolve(star(List.of(new ProcedurePoint("north"),
                new ProcedurePoint("wide", Leg.arc(Leg.RIGHT, 0, 0), null, null, null)))));
        resolve(star(List.of(new ProcedurePoint("north"),
                new ProcedurePoint("east", Leg.arc(Leg.RIGHT, 0, 0), null, null, null))));
        // A SID's first arc starts at the zone centre: here a half turn around (20, 0) to the east fix.
        var halfTurn = resolve(sid(List.of(new ProcedurePoint("east", Leg.arc(Leg.LEFT, 20, 0), null, null, null))));
        assertEquals(20 * Math.PI, ProcedureNavigation.legs(halfTurn, PAD).getFirst().length(), EPSILON);

        assertThrows(IllegalArgumentException.class, () -> resolve(star(List.of(new ProcedurePoint("north"),
                new ProcedurePoint("missing")))));
        assertThrows(IllegalArgumentException.class, () -> resolve(star(List.of(new ProcedurePoint("north"),
                new ProcedurePoint("nether")))), "A fix in another dimension is not available");
        var otherZone = new LandingZone("other", "Other pad", "landing_pad", WORLD, 1, 0, 64, 0, 6, null, null);
        assertThrows(IllegalArgumentException.class, () -> ProcedureNavigation.resolve("north-one", 1,
                sid(List.of(new ProcedurePoint("north"))), LOOKUP, otherZone, null), "The SID needs its own zone");
    }

    @Test void geometryFollowsNominalAltitudesAlongTheRoute() {
        // Straight north out of the pad, then a quarter turn clockwise at 40 blocks to the east fix.
        var procedure = resolve(sid(List.of(new ProcedurePoint("north", null, 80.0, 90.0, 25.0),
                new ProcedurePoint("east", Leg.arc(Leg.RIGHT, 0, 0), 130.0, null, null))));
        assertEquals(90, procedure.points().get(0).nominalAltitude());
        assertEquals(100, procedure.points().get(0).y(), "The fix keeps its own Y");
        assertEquals(130, procedure.points().get(1).nominalAltitude());
        assertNull(procedure.feeds(), "A SID feeds nothing");

        var geometry = ProcedureNavigation.geometry(procedure, PAD, 4);
        assertEquals("pad", geometry.zone().id());
        assertEquals(3, geometry.points().size());
        var start = geometry.points().getFirst();
        assertEquals("pad", start.zoneId());
        assertNull(start.fixId());
        assertEquals(64, start.nominalAltitude());
        assertEquals(40, geometry.points().get(1).distance(), EPSILON);
        assertEquals(40 + 20 * Math.PI, geometry.points().get(2).distance(), EPSILON);
        assertEquals(geometry.points().get(2).distance(), geometry.length(), EPSILON);
        assertEquals(List.of(1, 2), geometry.legs().stream().map(leg -> leg.gate()).toList());
        assertEquals(40, geometry.legs().get(1).radius(), EPSILON);

        var path = geometry.path();
        assertEquals(1 + 10 + 16, path.size());
        var midway = path.get(5);
        assertEquals(20, midway.distance(), EPSILON);
        assertEquals(64 + (90 - 64) / 2.0, midway.y(), EPSILON);
        var end = path.getLast();
        assertEquals(40, end.x(), EPSILON);
        assertEquals(130, end.y(), EPSILON);
        assertEquals(2, end.leg());
        // The densified path climbs monotonically here, because each nominal altitude is higher than the last.
        for (int index = 1; index < path.size(); index++) assertTrue(path.get(index).y() >= path.get(index - 1).y());
    }

    @Test void starsFeedApproachesOnTheSameAirfieldThatStartAtTheirLastFix() {
        var star = star(List.of(new ProcedurePoint("far", null, null, null, 20.0), new ProcedurePoint("north")));
        var feeding = approach("final", "field", gate("Entry", "north"), gate("Pad", null));
        var otherField = approach("other", "elsewhere", gate("Entry", "north"), gate("Pad", null));
        var later = approach("later", "field", gate("Entry", null), gate("Pad", "north"));
        var noField = approach("loose", null, gate("Entry", "north"), gate("Pad", null));
        assertEquals(List.of(new Feed("final", "final")),
                ProcedureNavigation.feeds(star, List.of(feeding, otherField, later, noField)));
        assertNull(ProcedureNavigation.feeds(sid(List.of(new ProcedurePoint("north"))), List.of(feeding)));
        assertEquals(List.of(), resolve(star).feeds(), "A STAR without approaches lists none");
    }

    @Test void approachFixGatesTakeTheFixPositionAndKeepTheirOwnAltitude() {
        var route = approach("final", null, gate("Entry", "far"), gate("Pad", null));
        var placed = ProcedureNavigation.placeGates(route, LOOKUP);
        assertEquals(0, placed.gates().getFirst().x());
        assertEquals(-200, placed.gates().getFirst().z());
        assertEquals(route.gates().getFirst().y(), placed.gates().getFirst().y());
        assertEquals(route.gates().get(1), placed.gates().get(1));
        var plain = approach("plain", null, gate("Entry", null), gate("Pad", null));
        assertTrue(plain == ProcedureNavigation.placeGates(plain, LOOKUP), "A route without fixes is returned as is");
        assertThrows(IllegalArgumentException.class, () -> ProcedureNavigation.placeGates(
                approach("final", null, gate("Entry", "nether"), gate("Pad", null)), LOOKUP));
        assertThrows(IllegalArgumentException.class, () -> ProcedureNavigation.placeGates(
                approach("final", null, gate("Entry", "missing"), gate("Pad", null)), LOOKUP));
    }

    private static ProcedureNavigation.Procedure resolve(ProcedureDefinition procedure) {
        return ProcedureNavigation.resolve("north-one", 1, procedure, LOOKUP, procedure.isSid() ? PAD : null, List.of());
    }

    private static ProcedureDefinition sid(List<ProcedurePoint> points) {
        return new ProcedureDefinition("North One departure", "sid", "field", WORLD, "pad", points);
    }

    private static ProcedureDefinition star(List<ProcedurePoint> points) {
        return new ProcedureDefinition("North arrival", "star", "field", WORLD, null, points);
    }

    private static List<ProcedurePoint> points(int count) {
        var points = new ArrayList<ProcedurePoint>();
        for (int index = 0; index < count; index++) points.add(new ProcedurePoint(index % 2 == 0 ? "north" : "east"));
        return points;
    }

    private static Fix fix(String id, double x, double y, double z) { return new Fix(id, id, "fix", WORLD, x, y, z); }

    private static Gate gate(String name, String fixId) {
        return new Gate(name, name.equals("Pad") ? 0 : 5, 90, name.equals("Pad") ? 0 : -60, 180, 3, 3, 20, null, null,
                fixId);
    }

    private static Route approach(String id, String airfieldId, Gate first, Gate second) {
        return new Route(id, id, WORLD, 1, List.of(first, second), null, airfieldId);
    }
}
