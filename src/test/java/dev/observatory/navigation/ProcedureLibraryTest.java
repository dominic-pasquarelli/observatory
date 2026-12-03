package dev.observatory.navigation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.api.ProcedureNavigation.AirfieldDefinition;
import dev.observatory.api.ProcedureNavigation.Feed;
import dev.observatory.api.ProcedureNavigation.Fix;
import dev.observatory.api.ProcedureNavigation.FixUser;
import dev.observatory.api.ProcedureNavigation.ProcedureDefinition;
import dev.observatory.api.ProcedureNavigation.ProcedurePoint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

class ProcedureLibraryTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final LandingZoneDefinition PAD = zone("Roof pad", OVERWORLD, 0, 0);
    private static final ProcedureDefinition SID = new ProcedureDefinition("North One departure", "sid", "field",
            OVERWORLD, "pad", List.of(new ProcedurePoint("north", null, 80.0, 95.0, null),
                    new ProcedurePoint("east", Leg.arc(Leg.RIGHT, 0, 0), 110.0, null, 20.0)));
    private static final ProcedureDefinition STAR = new ProcedureDefinition("North arrival", "star", "field",
            OVERWORLD, null, List.of(new ProcedurePoint("far"), new ProcedurePoint("north")));
    // Entry over the north fix, then a quarter turn clockwise around the pad to touch down east of it.
    private static final List<Gate> FINAL = List.of(
            new Gate("Entry", 0, 90, 0, 90, 4, 3, 20, null, null, "north"),
            new Gate("Touchdown", 40, 64, 0, 180, 1, 1, 8, 1.0, Leg.arc(Leg.RIGHT, 0, 0)));
    // An approach of its own around a fix that nothing else uses.
    private static final List<Gate> LOOP = List.of(
            new Gate("Start", 0, 80, -20, 90, 4, 3, 20, null),
            new Gate("Loop", 0, 70, 0, 180, 2, 2, 10, null, Leg.arc(Leg.RIGHT, 0, 0), "loop"));

    @TempDir Path directory;
    private final Map<String, Fix> waypoints = new ConcurrentHashMap<>();

    @Test void sidsDepartFromTheirAirfieldsZonesAndReferencesMustExist() throws IOException {
        try (var library = seeded()) {
            library.putZone("spare", zone("Spare pad", OVERWORLD, 200, 0), 0L);
            conflict(() -> library.putProcedure("bad", sid("spare"), 0L), "does not belong to this airfield");
            conflict(() -> library.putProcedure("bad", sid("missing"), 0L), "landing zone does not exist");
            conflict(() -> library.putProcedure("bad", new ProcedureDefinition("Lost", "star", "nowhere", OVERWORLD,
                    null, STAR.points()), 0L), "airfield does not exist");
            place(library, new Fix("portal", "Portal", "dock", NETHER, 0, 70, -300));
            conflict(() -> library.putProcedure("bad", new ProcedureDefinition("Portal arrival", "star", "field",
                    OVERWORLD, null, List.of(new ProcedurePoint("far"), new ProcedurePoint("portal"))), 0L),
                    "waypoint \"portal\" does not exist in this dimension");
            conflict(() -> library.putProcedure("bad", new ProcedureDefinition("Ghost arrival", "star", "field",
                    OVERWORLD, null, List.of(new ProcedurePoint("far"), new ProcedurePoint("ghost"))), 0L),
                    "waypoint \"ghost\"");
            assertThrows(IllegalArgumentException.class, () -> library.putProcedure("bad", new ProcedureDefinition(
                    "Too close", "sid", "field", OVERWORLD, "pad", List.of(new ProcedurePoint("hover"))), 0L),
                    "A route that cannot be built is invalid data");
            assertTrue(library.procedure("bad").isEmpty());

            // An approach's zone must belong to the airfield it names.
            conflict(() -> library.putApproach("spare-final", "Spare final", OVERWORLD, LOOP, "spare", "field", 0L),
                    "does not belong to this airfield");
            conflict(() -> library.putApproach("spare-final", "Spare final", OVERWORLD, LOOP, null, "nowhere", 0L),
                    "airfield does not exist");
            conflict(() -> library.putApproach("spare-final", "Spare final", OVERWORLD,
                    List.of(LOOP.get(0), withFix(LOOP.get(1), "ghost")), null, null, 0L), "waypoint \"ghost\"");
        }
    }

    @Test void aLandingZoneBelongsToOneAirfieldAndUsedRecordsCannotBeDeleted() throws IOException {
        try (var library = seeded()) {
            conflict(() -> library.putAirfield("other", new AirfieldDefinition("Other field", null, OVERWORLD,
                    List.of("pad")), 0L), "belongs to the airfield \"Sky harbor\"");
            library.putZone("nether-pad", zone("Nether pad", NETHER, 0, 0), 0L);
            conflict(() -> library.putAirfield("other", new AirfieldDefinition("Other field", null, OVERWORLD,
                    List.of("nether-pad")), 0L), "does not exist in this dimension");
            var spare = library.putZone("spare", zone("Spare pad", OVERWORLD, 200, 0), 0L);
            var other = library.putAirfield("other", new AirfieldDefinition("Other field", "OTH", OVERWORLD,
                    List.of("spare")), 0L);

            var field = library.airfield("field").orElseThrow();
            conflict(() -> library.deleteAirfield("field", field.revision()), "The SID \"North One departure\" uses");
            conflict(() -> library.putAirfield("field", new AirfieldDefinition("Sky harbor", "SKY1", NETHER,
                    List.of()), field.revision()), "uses this airfield");
            conflict(() -> library.putAirfield("field", new AirfieldDefinition("Sky harbor", "SKY1", OVERWORLD,
                    List.of()), field.revision()), "departs from the landing zone \"pad\"");
            conflict(() -> library.deleteZone("spare", spare.revision()), "The airfield \"Other field\" lists");
            conflict(() -> library.deleteZone("pad", library.zone("pad").orElseThrow().revision()),
                    "An approach uses this landing zone");

            // Without its procedures, the airfield still keeps the zone that its approach lands on.
            library.deleteProcedure("north-one", library.procedure("north-one").orElseThrow().revision());
            library.deleteProcedure("north-arrival", library.procedure("north-arrival").orElseThrow().revision());
            conflict(() -> library.putAirfield("field", new AirfieldDefinition("Sky harbor", "SKY1", OVERWORLD,
                    List.of()), field.revision()), "The approach \"Final\" lands on the landing zone \"pad\"");
            conflict(() -> library.deleteAirfield("field", field.revision()), "The approach \"Final\" uses");
            library.deleteApproach("final", library.approach("final").orElseThrow().revision());
            assertTrue(library.deleteAirfield("field", field.revision()));
            assertTrue(library.deleteAirfield("other", other.revision()));
            assertTrue(library.deleteZone("spare", spare.revision()));
        }
    }

    @Test void waypointsThatRoutesUseCannotBeDeletedOrLeaveTheirDimension() throws IOException {
        try (var library = seeded()) {
            var users = library.fixes(OVERWORLD).stream().filter(fix -> fix.id().equals("north")).findFirst()
                    .orElseThrow().usedBy();
            assertEquals(List.of(new FixUser("sid", "north-one", "North One departure"),
                    new FixUser("star", "north-arrival", "North arrival"), new FixUser("approach", "final", "Final")),
                    users);

            conflict(() -> remove(library, "north"), "The SID \"North One departure\" uses this waypoint");
            conflict(() -> remove(library, "loop"), "The approach \"Loop\" uses this waypoint");
            conflict(() -> place(library, new Fix("north", "North", "fix", NETHER, 0, 100, -40)), "current dimension");
            assertTrue(waypoints.containsKey("north"));
            assertEquals(OVERWORLD, waypoints.get("north").dimension());

            place(library, new Fix("unused", "Unused", "fix", OVERWORLD, 9, 9, 9));
            remove(library, "unused");
            assertFalse(waypoints.containsKey("unused"));
            // A rename and a new height keep the routes buildable, and the SID's window still applies.
            place(library, new Fix("north", "North gate", "fix", OVERWORLD, 0, 70, -40));
            var north = library.procedure("north-one").orElseThrow().points().getFirst();
            assertEquals("North gate", north.name());
            assertEquals(80, north.nominalAltitude());
            assertEquals(90, library.approach("final").orElseThrow().gates().getFirst().y(), "Gates keep their own Y");
        }
    }

    @Test void aMoveMustKeepEveryUserBuildableIncludingArcs() throws IOException {
        try (var library = seeded()) {
            long sidRevision = library.procedure("north-one").orElseThrow().revision();
            // Fifty blocks out, the SID's arc to the east fix no longer has matching radii.
            conflict(() -> place(library, fix("north", 0, 100, -50)),
                    "Moving this waypoint would break the SID \"North One departure\"");
            conflict(() -> place(library, fix("loop", 30, 70, 0)), "would break the approach \"Loop\"");
            conflict(() -> place(library, fix("far", 0, 100, -40.5)), "would break the STAR \"North arrival\"");
            assertEquals(-40, waypoints.get("north").z());

            // West of the pad, at the same radius, every arc still builds and every route follows the fix.
            place(library, fix("north", -40, 100, 0));
            var sid = library.procedure("north-one").orElseThrow();
            assertEquals(-40, sid.points().getFirst().x());
            assertEquals(sidRevision, sid.revision(), "Moving a fix does not edit the procedures that use it");
            var entry = library.approach("final").orElseThrow().gates().getFirst();
            assertEquals(-40, entry.x());
            assertEquals(0, entry.z());
            var geometry = library.procedureGeometry("north-one", 4).orElseThrow();
            assertEquals(180, geometry.legs().get(1).sweepDegrees(), 1e-9);
            assertEquals(-40, library.procedureGeometry("north-arrival", 4).orElseThrow().path().getLast().x(), 1e-9);
            place(library, fix("loop", 0, 70, 20));
            assertEquals(20, library.approach("loop").orElseThrow().gates().get(1).z());

            // A landing zone that a SID departs from moves under the same rule.
            var pad = library.zone("pad").orElseThrow();
            conflict(() -> library.putZone("pad", zone("Roof pad", OVERWORLD, -39.5, 0), pad.revision()),
                    "Moving this landing zone would break the SID \"North One departure\"");
            library.putZone("pad", zone("Roof pad", OVERWORLD, 2, 2), pad.revision());
        }
    }

    @Test void starsFeedTheApproachesThatStartAtTheirLastFix() throws IOException {
        try (var library = seeded()) {
            assertEquals(List.of(new Feed("final", "Final")), library.procedure("north-arrival").orElseThrow().feeds());
            assertNull(library.procedure("north-one").orElseThrow().feeds());
            assertEquals(List.of("north-arrival"), library.procedures(OVERWORLD, "field", "star").stream()
                    .map(ProcedureNavigation.Procedure::id).toList());
            assertEquals(List.of("north-arrival", "north-one"), library.procedures(OVERWORLD, null, null).stream()
                    .map(ProcedureNavigation.Procedure::id).toList());
            assertTrue(library.procedures(NETHER, null, null).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> library.procedures(OVERWORLD, null, "transition"));

            // Starting the approach at another fix, or dropping its airfield, ends the chain.
            var route = library.approach("final").orElseThrow();
            library.putApproach("final", "Final", OVERWORLD, List.of(withFix(route.gates().get(0), null),
                    route.gates().get(1)), "pad", "field", route.revision());
            assertEquals(List.of(), library.procedure("north-arrival").orElseThrow().feeds());
            var rebuilt = library.putApproach("final", "Final", OVERWORLD, FINAL, "pad", null,
                    library.approach("final").orElseThrow().revision());
            assertEquals(List.of(), library.procedure("north-arrival").orElseThrow().feeds());
            library.putApproach("final", "Final", OVERWORLD, FINAL, "pad", "field", rebuilt.revision());
            assertEquals(1, library.procedure("north-arrival").orElseThrow().feeds().size());
        }
    }

    @Test void approachesWithoutFixesKeepTheirExactGeometry() throws IOException {
        var plain = List.of(new Gate("Entry", 0, 90, -40, 90, 4, 3, 20, null),
                new Gate("Touchdown", 40, 64, 0, 180, 1, 1, 8, 1.0, Leg.arc(Leg.RIGHT, 0, 0)));
        try (var library = seeded()) {
            var saved = library.putApproach("plain", "Plain", OVERWORLD, plain, null, 0L);
            var expected = new ApproachNavigation.Route("plain", "Plain", OVERWORLD, saved.revision(), plain);
            assertEquals(expected, saved);
            assertEquals(expected, library.approach("plain").orElseThrow());
            // The same gates through a fix at the same place build the same legs and path.
            var viaFix = ApproachNavigation.geometry(library.approach("final").orElseThrow(), 2);
            var direct = ApproachNavigation.geometry(expected, 2);
            assertEquals(direct.legs(), viaFix.legs());
            assertEquals(direct.path(), viaFix.path());
            assertEquals(direct.length(), viaFix.length());
        }
    }

    @Test void savesKeepTheirLimitsAndReloadEveryRecord() throws IOException {
        try (var library = seeded()) {
            for (int index = 1; index < ProcedureNavigation.MAX_AIRFIELDS; index++) {
                library.putAirfield("field-" + index, new AirfieldDefinition("Field " + index, null, OVERWORLD,
                        List.of()), 0L);
            }
            assertThrows(RevisionedStore.LimitReached.class, () -> library.putAirfield("one-more",
                    new AirfieldDefinition("One more", null, OVERWORLD, List.of()), 0L));
            for (int index = 2; index < ProcedureNavigation.MAX_PROCEDURES; index++) {
                library.putProcedure("star-" + index, STAR, 0L);
            }
            assertThrows(RevisionedStore.LimitReached.class, () -> library.putProcedure("one-more", STAR, 0L));
        }
        try (var library = new NavigationLibrary(directory, () -> Map.copyOf(waypoints))) {
            assertEquals(ProcedureNavigation.MAX_AIRFIELDS, library.airfields(OVERWORLD).size());
            assertEquals(ProcedureNavigation.MAX_PROCEDURES, library.procedures(OVERWORLD, null, null).size());
            assertEquals("SKY1", library.airfield("field").orElseThrow().ident());
            var sid = library.procedure("north-one").orElseThrow();
            assertEquals(20.0, sid.points().get(1).maxSpeed());
            assertEquals("arc", sid.points().get(1).leg().type());
            assertEquals("north", library.approach("final").orElseThrow().gates().getFirst().fixId());
        }
    }

    @Test void damagedSavesReportUnresolvedProceduresAndKeepFixGatesWhereTheyWere() throws IOException {
        try (var library = seeded()) {
            assertTrue(library.procedure("north-one").isPresent());
        }
        // A hand-edited waypoint file loses the north fix.
        waypoints.remove("north");
        try (var library = new NavigationLibrary(directory, () -> Map.copyOf(waypoints))) {
            var unresolved = assertThrows(NavigationLibrary.Unresolved.class, () -> library.procedure("north-one"));
            assertTrue(unresolved.revision() > 0);
            assertEquals(List.of(), library.procedures(OVERWORLD, null, null), "Unresolved procedures are left out");
            var entry = library.approach("final").orElseThrow().gates().getFirst();
            assertEquals(-40, entry.z(), "A gate keeps the position it was saved with");
            assertTrue(library.deleteProcedure("north-one", unresolved.revision()));
        }
    }

    @Test void approachFilesMoveToVersionThreeAndOlderFilesStayByteForByte() throws IOException {
        Path folder = directory.resolve("observatory-map");
        Files.createDirectories(folder);
        Path v1 = folder.resolve("approaches-v1.json");
        Path v2 = folder.resolve("approaches-v2.json");
        Path v3 = folder.resolve("approaches-v3.json");
        Files.writeString(v1, """
                {"schemaVersion":1,"lastRevision":2,"approaches":[{"id":"east","name":"Old east","dimension":"minecraft:overworld","revision":2,"gates":[{"name":"Entry","x":0.0,"y":80.0,"z":0.0,"headingDegrees":90.0,"horizontalTolerance":5.0,"verticalTolerance":5.0,"headingToleranceDegrees":30.0},{"name":"Dock","x":12.0,"y":75.0,"z":0.0,"headingDegrees":90.0,"horizontalTolerance":1.0,"verticalTolerance":1.0,"headingToleranceDegrees":8.0}]}]}""");
        Files.writeString(v2, """
                {"schemaVersion":2,"lastRevision":5,"approaches":[{"id":"east","name":"Curved east","dimension":"minecraft:overworld","revision":5,"gates":[{"name":"Entry","x":0.0,"y":80.0,"z":-20.0,"headingDegrees":90.0,"horizontalTolerance":5.0,"verticalTolerance":5.0,"headingToleranceDegrees":30.0},{"name":"Pad","x":20.0,"y":70.0,"z":0.0,"headingDegrees":180.0,"horizontalTolerance":1.0,"verticalTolerance":1.0,"headingToleranceDegrees":8.0,"leg":{"type":"arc","turn":"right","centerX":0.0,"centerZ":0.0}}],"landingZoneId":"pad"}]}""");
        byte[] first = Files.readAllBytes(v1);
        byte[] second = Files.readAllBytes(v2);
        try (var library = seeded()) {
            var east = library.approach("east").orElseThrow();
            assertEquals("Curved east", east.name(), "Version 2 wins over version 1");
            assertEquals(5, east.revision());
            assertTrue(east.gates().getLast().leg().isArc());
            var document = JsonParser.parseString(Files.readString(v3)).getAsJsonObject();
            assertEquals(3, document.get("schemaVersion").getAsInt());
            assertTrue(library.putApproach("final", "Final", OVERWORLD, FINAL, "pad", "field",
                    library.approach("final").orElseThrow().revision()).revision() > 5);
        }
        assertArrayEquals(first, Files.readAllBytes(v1));
        assertArrayEquals(second, Files.readAllBytes(v2));
        assertTrue(Files.readString(v3).contains("\"fixId\":\"north\""));
        assertTrue(Files.readString(v3).contains("\"airfieldId\":\"field\""));

        // Once version 3 exists it alone drives this build, and a damaged copy is not replaced by an older file.
        Files.writeString(v2, Files.readString(v2).replace("Curved east", "Edited by an older build"));
        try (var library = new NavigationLibrary(directory, () -> Map.copyOf(waypoints))) {
            assertEquals("Curved east", library.approach("east").orElseThrow().name());
            assertEquals("field", library.approach("final").orElseThrow().airfieldId());
        }
        Files.writeString(v3, "{");
        try (var library = new NavigationLibrary(directory, () -> Map.copyOf(waypoints))) {
            assertTrue(library.approaches(null).isEmpty());
            assertThrows(IOException.class, () -> library.deleteApproach("east", 5L));
        }
        assertEquals("{", Files.readString(v3));
    }

    /** An airfield with a pad, a SID and a STAR from shared fixes, and approaches that use fixes. */
    private NavigationLibrary seeded() throws IOException {
        var library = new NavigationLibrary(directory, () -> Map.copyOf(waypoints));
        place(library, fix("north", 0, 100, -40));
        place(library, fix("east", 40, 120, 0));
        place(library, fix("far", 0, 150, -200));
        place(library, fix("hover", 0.25, 70, 0.25));
        place(library, fix("loop", 20, 70, 0));
        if (library.zone("pad").isEmpty()) library.putZone("pad", PAD, 0L);
        if (library.airfield("field").isEmpty()) {
            library.putAirfield("field", new AirfieldDefinition("Sky harbor", "SKY1", OVERWORLD, List.of("pad")), 0L);
        }
        if (library.approach("final").isEmpty()) library.putApproach("final", "Final", OVERWORLD, FINAL, "pad", "field", 0L);
        if (library.approach("loop").isEmpty()) library.putApproach("loop", "Loop", OVERWORLD, LOOP, null, 0L);
        if (library.procedure("north-one").isEmpty()) library.putProcedure("north-one", SID, 0L);
        if (library.procedure("north-arrival").isEmpty()) library.putProcedure("north-arrival", STAR, 0L);
        return library;
    }

    private void place(NavigationLibrary library, Fix fix) throws IOException {
        library.changeFix(fix.id(), fix, () -> waypoints.put(fix.id(), fix));
    }

    private void remove(NavigationLibrary library, String id) throws IOException {
        library.changeFix(id, null, () -> waypoints.remove(id));
    }

    private static Fix fix(String id, double x, double y, double z) {
        return new Fix(id, Character.toUpperCase(id.charAt(0)) + id.substring(1), "fix", OVERWORLD, x, y, z);
    }

    private static LandingZoneDefinition zone(String name, String dimension, double x, double z) {
        return new LandingZoneDefinition(name, "landing_pad", dimension, x, 64, z, 6, null, null);
    }

    private static ProcedureDefinition sid(String zoneId) {
        return new ProcedureDefinition("Other departure", "sid", "field", OVERWORLD, zoneId,
                List.of(new ProcedurePoint("north")));
    }

    private static Gate withFix(Gate gate, String fixId) {
        return new Gate(gate.name(), gate.x(), gate.y(), gate.z(), gate.headingDegrees(), gate.horizontalTolerance(),
                gate.verticalTolerance(), gate.headingToleranceDegrees(), gate.maxSpeed(), gate.leg(), fixId);
    }

    private static void conflict(Executable write, String expected) {
        var failure = assertThrows(NavigationLibrary.ReferenceConflict.class, write);
        assertTrue(failure.getMessage().contains(expected), failure.getMessage());
    }
}
