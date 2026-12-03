package dev.observatory.navigation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.ObstructionDefinition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NavigationLibraryTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final List<Gate> GATES = List.of(
            new Gate("Entry", 0, 80, 0, 90, 5, 5, 30, null),
            new Gate("Dock", 12, 75, 0, 90, 1, 1, 8, 1.0));
    private static final List<Gate> CIRCLING = List.of(
            new Gate("Entry", 0, 80, -20, 90, 5, 5, 30, null),
            new Gate("Pad", 20, 70, 0, 180, 1, 1, 8, 1.0, Leg.arc(Leg.RIGHT, 0, 0)));
    private static final LandingZoneDefinition PAD = new LandingZoneDefinition("Roof pad", "landing_pad", OVERWORLD,
            0, 64, 0, 6, 180.0, 1.5);
    // Written by alpha.37, which knows neither legs nor landing zones.
    private static final String V1 = """
            {"schemaVersion":1,"lastRevision":3,"approaches":[{"id":"east","name":"East dock","dimension":"minecraft:overworld","revision":3,"gates":[{"name":"Entry","x":0.0,"y":80.0,"z":0.0,"headingDegrees":90.0,"horizontalTolerance":5.0,"verticalTolerance":5.0,"headingToleranceDegrees":30.0},{"name":"Dock","x":12.0,"y":75.0,"z":0.0,"headingDegrees":90.0,"horizontalTolerance":1.0,"verticalTolerance":1.0,"headingToleranceDegrees":8.0,"maxSpeed":1.0}]}]}""";

    @TempDir Path directory;

    @Test void reloadsEachSaveAndRetainsRevisionAcrossDeletionAndRecreation() throws IOException {
        Path world = directory.resolve("world");
        var first = new NavigationLibrary(world);
        var initial = first.putApproach("east", "East harbor", OVERWORLD, GATES, null, 0L);
        var published = first.approaches(OVERWORLD);
        first.putApproach("north", "North harbor", NETHER, GATES, null, 0L);
        var revised = first.putApproach("east", "East dock", OVERWORLD, GATES, null, initial.revision());
        assertEquals(initial, published.getFirst());
        assertEquals(revised, first.putApproach("east", "East dock", OVERWORLD, GATES, null, revised.revision()));
        var conflict = assertThrows(RevisionedStore.RevisionConflict.class,
                () -> first.putApproach("east", "Stale edit", OVERWORLD, GATES, null, initial.revision()));
        assertEquals(revised.revision(), conflict.currentRevision());
        assertThrows(RevisionedStore.RevisionConflict.class, () -> first.deleteApproach("east", initial.revision()));
        first.close();
        assertThrows(IllegalStateException.class, () -> first.deleteApproach("east", revised.revision()));

        assertTrue(new NavigationLibrary(directory.resolve("other")).approaches(null).isEmpty());
        try (var reopened = new NavigationLibrary(world)) {
            assertEquals(List.of(revised), reopened.approaches(OVERWORLD));
            assertEquals("North harbor", reopened.approaches(NETHER).getFirst().name());
            assertTrue(reopened.deleteApproach("east", revised.revision()));
        }
        try (var reopened = new NavigationLibrary(world)) {
            assertTrue(reopened.approach("east").isEmpty());
            assertTrue(reopened.putApproach("east", "New harbor", OVERWORLD, GATES, null, 0L).revision()
                    > revised.revision());
        }
    }

    @Test void preservesCorruptFilesAndTheLastCommittedStateOnWriteFailure() throws IOException {
        Path file = directory.resolve("observatory-map/approaches-v3.json");
        try (var library = new NavigationLibrary(directory)) {
            var saved = library.putApproach("east", "East dock", OVERWORLD, GATES, null, 0L);
            Files.delete(file);
            Files.createDirectory(file);
            assertThrows(IOException.class, () -> library.deleteApproach("east", saved.revision()));
            assertEquals(saved, library.approach("east").orElseThrow());
        }
        Files.delete(file);
        String damaged = "{\"schemaVersion\":9,\"lastRevision\":0,\"approaches\":[]}";
        Files.writeString(file, damaged);
        try (var library = new NavigationLibrary(directory)) {
            assertThrows(IOException.class, () -> library.putApproach("east", "East dock", OVERWORLD, GATES, null, 0L));
        }
        assertEquals(damaged, Files.readString(file));

        // A zone file from a newer build with an unknown field is kept, not rewritten without it.
        Path zones = directory.resolve("observatory-map/zones-v1.json");
        String newer = """
                {"schemaVersion":1,"lastRevision":1,"zones":[{"id":"pad","name":"Pad","category":"dock",\
                "dimension":"minecraft:overworld","revision":1,"x":0,"y":64,"z":0,"radius":4,"surface":"water"}]}""";
        Files.writeString(zones, newer);
        try (var library = new NavigationLibrary(directory)) {
            assertTrue(library.zones(OVERWORLD).isEmpty());
            assertThrows(IOException.class, () -> library.putZone("pad", PAD, null));
        }
        assertEquals(newer, Files.readString(zones));
    }

    @Test void migratesVersionOneApproachesAndLeavesTheOriginalUntouched() throws IOException {
        Path v1 = directory.resolve("observatory-map/approaches-v1.json");
        Path v2 = directory.resolve("observatory-map/approaches-v3.json");
        Files.createDirectories(v1.getParent());
        Files.writeString(v1, V1);
        byte[] original = Files.readAllBytes(v1);
        try (var library = new NavigationLibrary(directory)) {
            var east = library.approach("east").orElseThrow();
            assertEquals(3, east.revision());
            assertEquals(GATES, east.gates());
            assertNull(east.landingZoneId());
            assertTrue(Files.exists(v2), "The first load copies the approaches forward");
            assertFalse(Files.exists(directory.resolve("observatory-map/approaches-v2.json")),
                    "Migration writes only the current file");
            var document = JsonParser.parseString(Files.readString(v2)).getAsJsonObject();
            assertEquals(3, document.get("schemaVersion").getAsInt());
            assertEquals(3, document.get("lastRevision").getAsLong());

            library.putZone("pad", PAD, 0L);
            var curved = library.putApproach("east", "East dock", OVERWORLD, CIRCLING, "pad", 3L);
            assertEquals(4, curved.revision());
        }
        assertArrayEquals(original, Files.readAllBytes(v1), "An older build still reads its own file");

        // Once the copy exists, the old file no longer drives this build.
        Files.writeString(v1, V1.replace("East dock", "Edited by an older build"));
        try (var library = new NavigationLibrary(directory)) {
            var east = library.approach("east").orElseThrow();
            assertEquals("pad", east.landingZoneId());
            assertTrue(east.gates().getLast().leg().isArc());
        }

        // A damaged copy is not silently replaced by the stale original.
        Files.writeString(v2, "{");
        try (var library = new NavigationLibrary(directory)) {
            assertTrue(library.approaches(null).isEmpty());
            assertThrows(IOException.class, () -> library.deleteApproach("east", 4L));
        }
        assertEquals("{", Files.readString(v2));
    }

    @Test void approachesMayOnlyNameAZoneInTheirDimension() throws IOException {
        try (var library = new NavigationLibrary(directory)) {
            assertThrows(NavigationLibrary.ReferenceConflict.class,
                    () -> library.putApproach("roof", "Roof", OVERWORLD, CIRCLING, "pad", 0L));
            var pad = library.putZone("pad", PAD, 0L);
            var netherPad = library.putZone("nether-pad", new LandingZoneDefinition("Nether pad", "landing_pad", NETHER,
                    0, 64, 0, 6, null, null), 0L);
            assertThrows(NavigationLibrary.ReferenceConflict.class,
                    () -> library.putApproach("roof", "Roof", OVERWORLD, CIRCLING, netherPad.id(), 0L));
            assertTrue(library.approach("roof").isEmpty());
            var roof = library.putApproach("roof", "Roof", OVERWORLD, CIRCLING, "pad", 0L);

            var inUse = assertThrows(NavigationLibrary.ReferenceConflict.class,
                    () -> library.deleteZone("pad", pad.revision()));
            assertTrue(inUse.getMessage().contains("approach"));
            assertThrows(RevisionedStore.RevisionConflict.class, () -> library.deleteZone("pad", pad.revision() + 9));
            var moved = new LandingZoneDefinition("Roof pad", "landing_pad", NETHER, 0, 64, 0, 6, 180.0, 1.5);
            assertThrows(NavigationLibrary.ReferenceConflict.class, () -> library.putZone("pad", moved, pad.revision()));
            var resized = library.putZone("pad", new LandingZoneDefinition("Roof pad", "landing_pad", OVERWORLD,
                    0, 64, 0, 8, 180.0, 1.5), pad.revision());
            assertTrue(resized.revision() > pad.revision());
            assertEquals(resized, library.zone("pad").orElseThrow());

            var straight = library.putApproach("roof", "Roof", OVERWORLD, CIRCLING, null, roof.revision());
            assertTrue(library.deleteZone("pad", resized.revision()));
            assertFalse(library.deleteZone("pad", null));
            assertNull(straight.landingZoneId());
        }
    }

    @Test void zonesAndObstructionsPersistWithinTheirSaveLimits() throws IOException {
        var tower = new ObstructionDefinition("Tower", OVERWORLD, null, new Cylinder(10, 10, 3, 60, 140));
        var hangar = new ObstructionDefinition("Hangar", NETHER, 0.0, new Box(-5, 30, -5, 5, 40, 5));
        try (var library = new NavigationLibrary(directory)) {
            library.putZone("pad", PAD, 0L);
            library.putObstruction("tower", tower, 0L);
            library.putObstruction("hangar", hangar, 0L);
        }
        try (var library = new NavigationLibrary(directory)) {
            assertEquals(PAD, library.zone("pad").orElseThrow().definition());
            assertEquals(List.of("tower"), library.obstructions(OVERWORLD).stream().map(o -> o.id()).toList());
            assertEquals(hangar, library.obstruction("hangar").orElseThrow().definition());
            assertEquals(ApproachNavigation.DEFAULT_BUFFER, library.obstruction("tower").orElseThrow().buffer());

            for (int index = 1; index < ApproachNavigation.MAX_LANDING_ZONES; index++) {
                library.putZone("zone-" + index, PAD, 0L);
            }
            assertThrows(RevisionedStore.LimitReached.class, () -> library.putZone("one-more", PAD, 0L));
            for (int index = 2; index < ApproachNavigation.MAX_OBSTRUCTIONS; index++) {
                library.putObstruction("block-" + index, tower, 0L);
            }
            assertThrows(RevisionedStore.LimitReached.class, () -> library.putObstruction("one-more", tower, 0L));
            // Editing an existing entry at the limit still works.
            library.putObstruction("tower", hangar, null);
        }
        try (var library = new NavigationLibrary(directory)) {
            assertEquals(ApproachNavigation.MAX_LANDING_ZONES, library.zones(null).size());
            assertEquals(ApproachNavigation.MAX_OBSTRUCTIONS, library.obstructions(null).size());
        }
    }

    @Test void decodersRejectCoercedNumbersUnknownFieldsAndInvalidGeometry() {
        var encoded = JsonParser.parseString("""
                {"name":"Gate","x":"0","y":80,"z":0,"headingDegrees":0,
                  "horizontalTolerance":2,"verticalTolerance":2,"headingToleranceDegrees":15}
                """).getAsJsonObject();
        assertThrows(IllegalArgumentException.class, () -> NavigationJson.decodeGate(encoded));
        encoded.addProperty("x", 0);
        Gate gate = NavigationJson.decodeGate(encoded);
        encoded.add("leg", JsonParser.parseString("{\"type\":\"straight\"}"));
        assertEquals(gate, NavigationJson.decodeGate(encoded));
        encoded.add("leg", JsonParser.parseString("{\"type\":\"arc\",\"turn\":\"left\",\"centerX\":1,\"centerZ\":\"2\"}"));
        assertThrows(IllegalArgumentException.class, () -> NavigationJson.decodeGate(encoded));
        encoded.add("leg", JsonParser.parseString("{\"type\":\"arc\",\"turn\":\"left\",\"centerX\":1,\"centerZ\":2,\"r\":3}"));
        assertThrows(IllegalArgumentException.class, () -> NavigationJson.decodeGate(encoded));
        assertThrows(IllegalArgumentException.class, () -> NavigationJson.decodeShape(JsonParser.parseString(
                "{\"type\":\"sphere\",\"x\":0,\"z\":0,\"radius\":3,\"minY\":0,\"maxY\":1}")));
        assertThrows(IllegalArgumentException.class, () -> NavigationJson.decodeShape(JsonParser.parseString(
                "{\"type\":\"box\",\"minX\":0,\"minY\":0,\"minZ\":0,\"maxX\":1,\"maxY\":1}")));
        var shape = new Box(-1, 2, -3, 4, 5, 6);
        assertEquals(shape, NavigationJson.decodeShape(NavigationJson.GSON.toJsonTree(shape)));

        try (var library = new NavigationLibrary(directory)) {
            assertThrows(IllegalArgumentException.class,
                    () -> library.putApproach("same", "Same place", OVERWORLD, List.of(gate, gate), null, 0L));
            assertThrows(IllegalArgumentException.class,
                    () -> library.putApproach("../bad", "Bad ID", OVERWORLD, GATES, null, 0L));
            assertThrows(IllegalArgumentException.class,
                    () -> library.putApproach("bad", "Bad dimension", "Overworld", GATES, null, 0L));
            assertThrows(IllegalArgumentException.class, () -> library.putZone("../pad", PAD, 0L));
        }
    }
}
