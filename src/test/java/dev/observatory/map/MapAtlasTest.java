package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapAtlasTest {
    @TempDir Path saves;

    @Test
    void keepsSparseSignedSurfaceInItsSaveAndDimension() throws InterruptedException {
        Path world = saves.resolve("world");
        try (var atlas = new MapAtlas(world)) {
            atlas.observe("minecraft:overworld", sample(-9, 12));
            atlas.observe("minecraft:the_end", sample(-9, 12));
        }

        try (var atlas = new MapAtlas(world); var other = new MapAtlas(saves.resolve("other"))) {
            var restored = loaded(atlas);
            var frame = frame(restored);
            assertEquals(1, frame.get("schemaVersion").getAsInt());
            var dimensions = frame.getAsJsonArray("dimensions");
            assertEquals(2, dimensions.size());
            assertEquals("minecraft:overworld", dimensions.get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("minecraft:the_end", dimensions.get(1).getAsJsonObject().get("id").getAsString());
            assertTrue(frame(loaded(other)).getAsJsonArray("dimensions").isEmpty());

            var tile = dimensions.get(0).getAsJsonObject().getAsJsonArray("tiles").get(0).getAsJsonObject();
            assertEquals(-9, tile.get("x").getAsInt());
            assertEquals(12, tile.get("z").getAsInt());
            var heights = ByteBuffer.wrap(decoded(tile, "height")).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(32, heights.remaining());
            assertEquals(-58, heights.getShort());
            assertEquals(Short.MIN_VALUE, heights.getShort());
            assertEquals(120, heights.getShort(30));
            var colors = decoded(tile, "rgb");
            assertEquals(48, colors.length);
            assertEquals(50, colors[0]);
            assertEquals(58, colors[1]);
            assertEquals(66, colors[2]);
            assertEquals(10, colors[45]);

            assertTrue(restored.etag().matches("\"[0-9a-f]{64}\""));
            byte[] callerBytes = restored.json();
            callerBytes[0] = '!';
            assertEquals((byte) '{', restored.json()[0]);
        }
    }

    @Test
    void evictsTheLeastRecentlyObservedChunkAndKeepsTheSameTagOnReload() throws InterruptedException {
        Path world = saves.resolve("world");
        var atlas = new MapAtlas(world, 2);
        try (atlas) {
            atlas.observe("minecraft:overworld", sample(0, 0));
            atlas.observe("minecraft:overworld", sample(1, 0));
            atlas.observe("minecraft:overworld", sample(0, 0));
            atlas.observe("minecraft:overworld", sample(2, 0));
        }
        String tag = loaded(atlas).etag();
        try (var reloaded = new MapAtlas(world, 2)) {
            var snapshot = loaded(reloaded);
            assertEquals(tag, snapshot.etag());
            assertEquals(List.of(0, 2), xCoordinates(snapshot));
        }
    }

    @Test
    void overviewFillsNewTerrainAndRetainsFullSurfaceObservations() throws InterruptedException {
        Path world = saves.resolve("world");
        String dimension = "minecraft:overworld";
        try (var atlas = new MapAtlas(world)) {
            assertFalse(atlas.contains(dimension, 4, -2));
            atlas.observeOverview(dimension, overview(4, -2));
            assertTrue(atlas.contains(dimension, 4, -2));
            assertFalse(atlas.contains("minecraft:the_end", 4, -2));
            atlas.observe(dimension, sample(4, -2));
            atlas.observe(dimension, sample(5, -2));
            atlas.observeOverview(dimension, overview(5, -2));
            atlas.observeOverview(dimension, overview(6, -2));
        }

        try (var atlas = new MapAtlas(world)) {
            var snapshot = loaded(atlas);
            assertEquals(List.of(4, 5, 6), xCoordinates(snapshot));
            var tiles = frame(snapshot).getAsJsonArray("dimensions").get(0).getAsJsonObject().getAsJsonArray("tiles");
            assertEquals(50, decoded(tiles.get(0).getAsJsonObject(), "rgb")[0]);
            assertEquals(50, decoded(tiles.get(1).getAsJsonObject(), "rgb")[0]);
            assertEquals(70, decoded(tiles.get(2).getAsJsonObject(), "rgb")[0]);
            assertEquals(-42, ByteBuffer.wrap(decoded(tiles.get(2).getAsJsonObject(), "height"))
                    .order(ByteOrder.LITTLE_ENDIAN).getShort());
            assertTrue(atlas.contains(dimension, 4, -2));
            atlas.observeOverview(dimension, overview(4, -2));
        }

        try (var atlas = new MapAtlas(world)) {
            var tiles = frame(loaded(atlas)).getAsJsonArray("dimensions").get(0).getAsJsonObject().getAsJsonArray("tiles");
            assertEquals(50, decoded(tiles.get(0).getAsJsonObject(), "rgb")[0]);
        }
    }

    @Test
    void ignoresMalformedArchivesAndDoesNotPersistInvalidObservations() throws Exception {
        Path world = saves.resolve("world");
        Path archive = world.resolve("observatory-map/atlas-v1.bin");
        Files.createDirectories(archive.getParent());
        Files.writeString(archive, "torn archive");
        try (var atlas = new MapAtlas(world)) {
            assertTrue(frame(loaded(atlas)).getAsJsonArray("dimensions").isEmpty());
            atlas.observe("../not_a_dimension", sample(0, 0));
            var tile = sample(0, 0);
            atlas.observe("minecraft:overworld", new MapTerrain.Tile(0, 0, "?", tile.height(), List.of(), "", null));
        }
        assertEquals("torn archive", Files.readString(archive));

        try (var atlas = new MapAtlas(world)) {
            atlas.observe("minecraft:overworld", sample(7, 0));
        }
        try (var reloaded = new MapAtlas(world)) {
            assertEquals(List.of(7), xCoordinates(loaded(reloaded)));
        }
    }

    @Test
    void olderSessionCannotReplaceANewerCheckpoint() throws InterruptedException {
        Path world = saves.resolve("world");
        try (var older = new MapAtlas(world)) {
            older.observe("minecraft:overworld", sample(1, 0));
            try (var newer = new MapAtlas(world)) {
                newer.observe("minecraft:overworld", sample(2, 0));
            }
        }
        try (var atlas = new MapAtlas(world)) {
            assertEquals(List.of(2), xCoordinates(loaded(atlas)));
        }
    }

    @Test
    void keepsAnEmptyWorldFreeOfAtlasFiles() throws InterruptedException {
        Path world = saves.resolve("unused");
        try (var atlas = new MapAtlas(world)) {
            assertTrue(frame(loaded(atlas)).getAsJsonArray("dimensions").isEmpty());
        }
        assertFalse(Files.exists(world));
    }

    private static MapAtlas.Snapshot loaded(MapAtlas atlas) throws InterruptedException {
        for (int attempt = 0; attempt < 250 && atlas.snapshot() == null; attempt++) Thread.sleep(8);
        var snapshot = atlas.snapshot();
        assertNotNull(snapshot);
        return snapshot;
    }

    private static JsonObject frame(MapAtlas.Snapshot snapshot) {
        return JsonParser.parseString(new String(snapshot.json(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static List<Integer> xCoordinates(MapAtlas.Snapshot snapshot) {
        return frame(snapshot).getAsJsonArray("dimensions").get(0).getAsJsonObject().getAsJsonArray("tiles")
                .asList().stream().map(tile -> tile.getAsJsonObject().get("x").getAsInt()).toList();
    }

    private static byte[] decoded(JsonObject tile, String key) {
        return Base64.getDecoder().decode(tile.get(key).getAsString());
    }

    private static MapAtlas.Tile overview(int x, int z) {
        byte[] colors = new byte[48];
        colors[0] = 70;
        var heights = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        heights.putShort((short) -42);
        while (heights.hasRemaining()) heights.putShort(Short.MIN_VALUE);
        return new MapAtlas.Tile(x, z, colors, heights.array());
    }

    private static MapTerrain.Tile sample(int x, int z) {
        var colors = ByteBuffer.allocate(16 * 16 * 3);
        var heights = ByteBuffer.allocate(16 * 16 * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int cell = 0; cell < 16 * 16; cell++) heights.putShort(Short.MIN_VALUE);
        heights.putShort(0, (short) -61);
        heights.putShort(2, (short) -55);
        heights.putShort((16 * 16 - 1) * 2, (short) 120);
        colors.put(0, (byte) 6).put(1, (byte) 14).put(2, (byte) 22);
        colors.put(3, (byte) 94).put(4, (byte) 102).put(5, (byte) 110);
        colors.put((16 * 16 - 1) * 3, (byte) 10);
        var encoder = Base64.getEncoder();
        return new MapTerrain.Tile(x, z, encoder.encodeToString(colors.array()), encoder.encodeToString(heights.array()),
                List.of(), "", null);
    }
}
