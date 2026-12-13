package dev.observatory.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.api.Observation;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WardenView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservationJsonTest {
    @TempDir Path profile;

    @Test
    void writesVersionedUtf8SnapshotWithStructuredMobDetails() throws IOException {
        var id = UUID.fromString("5e79c122-5d56-414f-b53f-43f46df03d87");
        var attack = new EntityTarget("Scout", "minecraft:piglin", new Point(-3, 64, 5));
        var mob = new MobView(id, 21, "Kūkū", "", new Point(0, 62, 5), "", 0, 0, false, false,
                List.of(), List.of(), 0, List.of(), List.of(), "minecraft:warden", "hostile", "ground",
                "Remembered walk target", new Point(1, 63, 4), 500, 500, null, null, null, null,
                new BlockPoint(1, 63, 4), attack, new WardenView(100, 80, "angry", attack, null));
        var snapshot = new Snapshot(42, 6000, "minecraft:overworld", "ok", "", List.of(mob), List.of(), null);
        var observation = new Observation(Observation.Source.AUTHORITATIVE, id, 125, snapshot);

        Path file = ObservationJson.write(profile, observation);
        assertEquals(profile.resolve("observatory").resolve("exports"), file.getParent());
        assertTrue(file.getFileName().toString().endsWith(".json"));
        JsonObject document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(Set.of("schemaVersion", "source", "selectedMob", "ageMillis", "snapshot"), document.keySet());
        assertEquals(1, document.get("schemaVersion").getAsInt());
        assertEquals("AUTHORITATIVE", document.get("source").getAsString());
        assertEquals(id.toString(), document.get("selectedMob").getAsString());
        assertEquals(125, document.get("ageMillis").getAsLong());
        JsonObject payload = document.getAsJsonObject("snapshot");
        assertEquals(42, payload.get("gameTick").getAsLong());
        assertTrue(payload.get("world").isJsonNull());
        JsonObject exportedMob = payload.getAsJsonArray("mobs").get(0).getAsJsonObject();
        assertEquals("Kūkū", exportedMob.get("name").getAsString());
        assertEquals(1, exportedMob.getAsJsonObject("targetBlock").get("x").getAsInt());
        assertEquals("Scout", exportedMob.getAsJsonObject("attackTarget").get("name").getAsString());
        assertEquals(100, exportedMob.getAsJsonObject("warden").get("anger").getAsInt());
        assertTrue(exportedMob.getAsJsonObject("warden").get("disturbance").isJsonNull());
    }

    @Test
    void spawnerRowsAreAnAdditionWithinSchemaOne() throws IOException {
        var rows = new dev.observatory.model.InspectionData.SpawnerList(List.of(
                new dev.observatory.model.InspectionData.SpawnerRow(new BlockPoint(-8, 20, 31), "minecraft:zombie", 137, 16, true)),
                true);
        var snapshot = new Snapshot(42, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null).withSpawners(rows);
        JsonObject document = JsonParser.parseString(Files.readString(ObservationJson.write(profile,
                new Observation(Observation.Source.AUTHORITATIVE, null, 0, snapshot)))).getAsJsonObject();
        assertEquals(1, document.get("schemaVersion").getAsInt());
        JsonObject spawners = document.getAsJsonObject("snapshot").getAsJsonObject("spawners");
        assertTrue(spawners.get("truncated").getAsBoolean());
        JsonObject row = spawners.getAsJsonArray("rows").get(0).getAsJsonObject();
        assertEquals(Set.of("block", "entityId", "delay", "activationRange", "active"), row.keySet());
        assertEquals(-8, row.getAsJsonObject("block").get("x").getAsInt());
        assertEquals("minecraft:zombie", row.get("entityId").getAsString());
        assertEquals(137, row.get("delay").getAsInt());

        var clientTracked = new Snapshot(8, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null);
        JsonObject empty = JsonParser.parseString(Files.readString(ObservationJson.write(profile,
                new Observation(Observation.Source.CLIENT_TRACKED, null, 0, clientTracked)))).getAsJsonObject();
        assertEquals(0, empty.getAsJsonObject("snapshot").getAsJsonObject("spawners").getAsJsonArray("rows").size());
    }

    @Test
    void repeatedExportsUseDistinctCompleteFiles() throws IOException {
        var snapshot = new Snapshot(8, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null);
        var observation = new Observation(Observation.Source.CLIENT_TRACKED, null, 50, snapshot);
        Path first = ObservationJson.write(profile, observation);
        Path second = ObservationJson.write(profile, observation);

        assertNotEquals(first, second);
        JsonObject document = JsonParser.parseString(Files.readString(second)).getAsJsonObject();
        assertEquals("CLIENT_TRACKED", document.get("source").getAsString());
        assertTrue(document.get("selectedMob").isJsonNull());
        try (var files = Files.list(first.getParent())) {
            assertEquals(Set.of(first, second), Set.copyOf(files.toList()));
        }
    }
}
