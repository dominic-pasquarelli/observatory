package dev.observatory.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.observatory.api.ApproachNavigation.Gate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApproachStoreTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final List<Gate> GATES = List.of(
            new Gate("Entry", 0, 80, 0, 90, 5, 5, 30, null),
            new Gate("Dock", 12, 75, 0, 90, 1, 1, 8, 1.0));

    @TempDir Path directory;

    @Test void reloadsEachSaveAndRetainsRevisionAcrossDeletionAndRecreation() throws IOException {
        Path world = directory.resolve("world");
        var first = new ApproachStore(world);
        var initial = first.put("east", "East harbor", OVERWORLD, GATES, 0L);
        var published = first.list(OVERWORLD);
        first.put("north", "North harbor", NETHER, GATES, 0L);
        var revised = first.put("east", "East dock", OVERWORLD, GATES, initial.revision());
        assertEquals(initial, published.getFirst());
        assertEquals(revised, first.put("east", "East dock", OVERWORLD, GATES, revised.revision()));
        var conflict = assertThrows(ApproachStore.RevisionConflict.class,
                () -> first.put("east", "Stale edit", OVERWORLD, GATES, initial.revision()));
        assertEquals(revised.revision(), conflict.currentRevision());
        assertThrows(ApproachStore.RevisionConflict.class, () -> first.delete("east", initial.revision()));
        first.close();
        assertThrows(IllegalStateException.class, () -> first.delete("east", revised.revision()));

        assertTrue(new ApproachStore(directory.resolve("other")).list(null).isEmpty());
        try (var reopened = new ApproachStore(world)) {
            assertEquals(List.of(revised), reopened.list(OVERWORLD));
            assertEquals("North harbor", reopened.list(NETHER).getFirst().name());
            assertTrue(reopened.delete("east", revised.revision()));
        }
        try (var reopened = new ApproachStore(world)) {
            assertTrue(reopened.get("east").isEmpty());
            assertTrue(reopened.put("east", "New harbor", OVERWORLD, GATES, 0L).revision() > revised.revision());
        }
    }

    @Test void preservesCorruptFilesAndTheLastCommittedStateOnWriteFailure() throws IOException {
        Path file = directory.resolve("observatory-map/approaches-v1.json");
        try (var store = new ApproachStore(directory)) {
            var saved = store.put("east", "East dock", OVERWORLD, GATES, 0L);
            Files.delete(file);
            Files.createDirectory(file);
            assertThrows(IOException.class, () -> store.delete("east", saved.revision()));
            assertEquals(saved, store.get("east").orElseThrow());
        }
        Files.delete(file);
        String damaged = "{\"schemaVersion\":9,\"lastRevision\":0,\"approaches\":[]}";
        Files.writeString(file, damaged);
        try (var store = new ApproachStore(directory)) {
            assertThrows(IOException.class, () -> store.put("east", "East dock", OVERWORLD, GATES, 0L));
        }
        assertEquals(damaged, Files.readString(file));
    }

    @Test void rejectsCoercedNumbersAndInvalidGateGeometry() {
        var encoded = JsonParser.parseString("""
                {"name":"Gate","x":"0","y":80,"z":0,"headingDegrees":0,
                  "horizontalTolerance":2,"verticalTolerance":2,"headingToleranceDegrees":15}
                """).getAsJsonObject();
        assertThrows(IllegalArgumentException.class, () -> ApproachStore.decodeGate(encoded));
        encoded.addProperty("x", 0);
        Gate gate = ApproachStore.decodeGate(encoded);
        try (var store = new ApproachStore(directory)) {
            assertThrows(IllegalArgumentException.class,
                    () -> store.put("same", "Same place", OVERWORLD, List.of(gate, gate), 0L));
            assertThrows(IllegalArgumentException.class,
                    () -> store.put("../bad", "Bad ID", OVERWORLD, GATES, 0L));
            assertThrows(IllegalArgumentException.class,
                    () -> store.put("bad", "Bad dimension", "Overworld", GATES, 0L));
        }
    }
}
