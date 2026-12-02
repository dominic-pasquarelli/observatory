package dev.observatory.navigation;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.MapMarkers.Draft;
import dev.observatory.api.MapMarkers.Marker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarkerStoreTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final long NOW = 10_000L;

    @TempDir Path save;

    @Test void sourcesDoNotReplaceEachOthersMarkersAndOnlyWaypointsSurviveRestart() throws IOException {
        try (var store = new MarkerStore(save)) {
            store.put("manual", "dock", pin("Harbor & dock", OVERWORLD, null), NOW);
            store.put("station", "dock", pin("Loading bay", NETHER, null), NOW);
            store.put("radar", "dock", pin("Temporary contact", OVERWORLD, 2), NOW);

            assertFalse(store.delete("other", "dock", NOW));
            assertEquals(List.of("manual", "radar"), store.snapshot(OVERWORLD, null, NOW).markers().stream()
                    .map(Marker::source).toList());
            assertEquals(List.of("Loading bay"), store.snapshot(NETHER, null, NOW).markers().stream()
                    .map(Marker::label).toList());
        }

        try (var store = new MarkerStore(save); var otherSave = new MarkerStore(save.resolve("other"))) {
            assertEquals(List.of("Harbor & dock"), store.snapshot(OVERWORLD, null, NOW).markers().stream()
                    .map(Marker::label).toList());
            assertTrue(otherSave.snapshot(OVERWORLD, null, NOW).markers().isEmpty());
            assertTrue(store.delete("manual", "dock", NOW));
        }
        try (var store = new MarkerStore(save)) {
            assertTrue(store.snapshot(OVERWORLD, null, NOW).markers().isEmpty());
            assertEquals(1, store.snapshot(NETHER, null, NOW).markers().size());
        }
    }

    @Test void craftLocalOffsetsUseParentWorldPoseAndDisappearWhenPoseOrTtlExpires() throws IOException {
        UUID airship = UUID.randomUUID();
        double quarterTurn = Math.sqrt(0.5);
        var orientation = new AirshipTelemetry.Orientation(0, quarterTurn, 0, quarterTurn);
        try (var store = new MarkerStore(save)) {
            store.put("radar", "bow", new Draft("Bow", "contact", OVERWORLD, null, null, null, 10, airship,
                    4.0, 1.0, null), NOW);
            store.put("radar", "pivot", new Draft("Pivot", "contact", OVERWORLD, null, null, null, 10, airship,
                    null, null, null), NOW);

            var visible = store.snapshot(OVERWORLD, telemetry(airship, OVERWORLD, orientation, NOW), NOW).markers();
            assertEquals(2, visible.size());
            Marker bow = visible.getFirst();
            assertEquals("bow", bow.id());
            assertEquals(20, bow.x(), 1e-8);
            assertEquals(31, bow.y(), 1e-8);
            assertEquals(36, bow.z(), 1e-8);

            assertEquals(List.of("pivot"), store.snapshot(OVERWORLD, telemetry(airship, OVERWORLD, null, NOW), NOW)
                    .markers().stream().map(Marker::id).toList());
            assertTrue(store.snapshot(OVERWORLD, telemetry(airship, NETHER, orientation, NOW), NOW).markers().isEmpty());
            assertTrue(store.snapshot(OVERWORLD, telemetry(airship, OVERWORLD, orientation, NOW), NOW + 5001)
                    .markers().isEmpty());
            assertEquals(2, store.snapshot(OVERWORLD, telemetry(airship, OVERWORLD, orientation, NOW + 9999), NOW + 9999)
                    .markers().size());
            assertTrue(store.snapshot(OVERWORLD, telemetry(airship, OVERWORLD, orientation, NOW + 10000), NOW + 10000)
                    .markers().isEmpty());
        }
    }

    @Test void expiryMakesRoomForNewContactsWithoutDependingOnMapReads() throws IOException {
        try (var store = new MarkerStore(save)) {
            Draft contact = pin("Radar contact", OVERWORLD, 1);
            for (int index = 0; index < MapMarkers.MAX_TEMPORARY_PER_SOURCE; index++) {
                store.put("radar", "contact-" + index, contact, NOW);
            }
            assertThrows(IllegalStateException.class, () -> store.put("radar", "next", contact, NOW));
            store.put("other", "next", contact, NOW + 500);
            store.put("radar", "fresh", contact, NOW + 1000);
            assertEquals(List.of("next", "fresh"), store.snapshot(OVERWORLD, null, NOW + 1000).markers().stream()
                    .map(Marker::id).toList());
        }
    }

    @Test void failedDurableWriteKeepsPreviousSnapshotEvenWhenReplacingItWithATemporaryContact() throws IOException {
        try (var store = new MarkerStore(save)) {
            store.put("manual", "dock", pin("Existing dock", OVERWORLD, null), NOW);
            Path file = save.resolve("observatory-map/markers-v1.json");
            Files.delete(file);
            Files.createDirectory(file);

            assertThrows(IOException.class, () -> store.put("manual", "dock", pin("Temporary", OVERWORLD, 1), NOW));
            assertEquals("Existing dock", store.snapshot(OVERWORLD, null, NOW + 1000).markers().getFirst().label());
            assertThrows(IOException.class, () -> store.delete("manual", "dock", NOW));
            assertEquals(1, store.snapshot(OVERWORLD, null, NOW).markers().size());
        }
    }

    @Test void invalidMarkerInputCannotSpoofSourceOrAcceptCoercedAndNonFiniteCoordinates() {
        var body = JsonParser.parseString("""
                {"label":"  Harbor  ","category":"landing_pad","dimension":"minecraft:overworld",
                 "x":-4.5,"y":64,"z":12,"ttlSeconds":1}
                """).getAsJsonObject();
        assertEquals("Harbor", MarkerStore.parseDraft(body).label());
        body.addProperty("source", "manual");
        assertThrows(IllegalArgumentException.class, () -> MarkerStore.parseDraft(body));
        body.remove("source");
        body.addProperty("x", "3");
        assertThrows(IllegalArgumentException.class, () -> MarkerStore.parseDraft(body));
        body.addProperty("x", Double.POSITIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> MarkerStore.parseDraft(body));
        body.addProperty("x", 0);
        body.addProperty("ttlSeconds", 1.5);
        assertThrows(IllegalArgumentException.class, () -> MarkerStore.parseDraft(body));
        body.addProperty("ttlSeconds", 1);
        body.addProperty("airshipId", UUID.randomUUID().toString());
        assertThrows(IllegalArgumentException.class, () -> MarkerStore.parseDraft(body));
    }

    private static Draft pin(String label, String dimension, Integer ttl) {
        return new Draft(label, "dock", dimension, 1.5, 65.0, -20.0, ttl, null, null, null, null);
    }

    private static AirshipTelemetry.Snapshot telemetry(UUID airship, String dimension, AirshipTelemetry.Orientation orientation,
            long sampledAt) {
        var state = new AirshipTelemetry.State(airship, dimension, "Airship", new AirshipTelemetry.Vector(20, 30, 40),
                orientation, null, null, null);
        return new AirshipTelemetry.Snapshot(1, sampledAt, 1, 4, "available", false, List.of(state));
    }
}
