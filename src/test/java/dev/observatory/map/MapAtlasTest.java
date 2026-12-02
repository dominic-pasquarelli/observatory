package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.DataOutputStream;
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
    void keepsOlderOverviewByRegionAfterTheRecentFeedEvictsIt() throws InterruptedException {
        Path world = saves.resolve("world");
        String dimension = "minecraft:overworld";
        try (var atlas = new MapAtlas(world, 2)) {
            atlas.observeOverview(dimension, overview(-33, -1));
            atlas.observeOverview(dimension, overview(-32, -1));
            atlas.observeOverview(dimension, overview(33, 65));
            atlas.observeOverview("minecraft:the_end", overview(-33, -1));
        }
        String tag;
        try (var atlas = new MapAtlas(world, 2)) {
            loaded(atlas);
            var index = frame(atlas.index(dimension));
            assertEquals(32, index.get("regionSize").getAsInt());
            assertEquals(32, index.get("previewSize").getAsInt());
            assertEquals(-33, index.get("minX").getAsInt());
            assertEquals(-1, index.get("minZ").getAsInt());
            assertEquals(33, index.get("maxX").getAsInt());
            assertEquals(65, index.get("maxZ").getAsInt());
            assertEquals(3, index.get("count").getAsInt());
            assertEquals(3, index.getAsJsonArray("regions").size());
            assertEquals(-64, index.getAsJsonArray("regions").get(0).getAsJsonObject().get("x").getAsInt());
            assertTrue(atlas.contains(dimension, -33, -1));
            assertEquals(List.of(-33), xCoordinates(atlas.region(dimension, -64, -32)));
            assertEquals(List.of(-32), xCoordinates(atlas.region(dimension, -32, -32)));
            assertEquals(List.of(), xCoordinates(atlas.region(dimension, 0, 0)));
            assertEquals(1, frame(atlas.index("minecraft:the_end")).get("count").getAsInt());
            assertFalse(xCoordinates(atlas.snapshot()).contains(-33));
            tag = atlas.index(dimension).etag();
        }
        try (var atlas = new MapAtlas(world, 2)) {
            loaded(atlas);
            assertEquals(tag, atlas.index(dimension).etag());
        }
    }

    @Test
    void reusesAnArchivedResponseUntilThatRegionChanges() {
        String dimension = "minecraft:overworld";
        var regions = new MapAtlasRegions(saves.resolve("world/observatory-map/atlas-v1.bin"));
        regions.ready();
        regions.observe(dimension, 0, 0, overview(0, 0));
        assertTrue(regions.checkpoint());
        var first = regions.region(dimension, 0, 0);
        assertSame(first, regions.region(dimension, 0, 0));
        assertSame(first.payload(), regions.region(dimension, 0, 0).payload());

        regions.observe(dimension, 64, 64, overview(64, 64));
        assertTrue(regions.checkpoint());
        assertSame(first, regions.region(dimension, 0, 0));

        regions.observe(dimension, 1, 0, overview(1, 0));
        assertTrue(regions.checkpoint());
        var updated = regions.region(dimension, 0, 0);
        assertNotEquals(first.etag(), updated.etag());
        assertEquals(List.of(0, 1), xCoordinates(updated));
        assertSame(updated, regions.region(dimension, 0, 0));
    }

    @Test
    void importsOverviewFromTheLegacySaveWithoutChangingItsColors() throws Exception {
        Path world = saves.resolve("world");
        Path legacy = world.resolve("observatory-map/atlas-v1.bin");
        Files.createDirectories(legacy.getParent());
        var tile = overview(-1000, 120);
        try (var out = new DataOutputStream(Files.newOutputStream(legacy))) {
            out.writeInt(0x4f425341);
            out.writeInt(1);
            out.writeInt(1);
            out.writeUTF("minecraft:overworld");
            out.writeInt(tile.x());
            out.writeInt(tile.z());
            out.write(tile.rgb());
            out.write(tile.height());
        }
        try (var atlas = new MapAtlas(world)) {
            loaded(atlas);
            var region = atlas.region("minecraft:overworld", -1024, 96);
            assertEquals(List.of(tile.x()), xCoordinates(region));
            var restored = frame(region).getAsJsonArray("dimensions").get(0).getAsJsonObject()
                    .getAsJsonArray("tiles").get(0).getAsJsonObject();
            assertEquals(70, decoded(restored, "rgb")[0]);
            assertEquals(-42, ByteBuffer.wrap(decoded(restored, "height")).order(ByteOrder.LITTLE_ENDIAN).getShort());
        }
        assertTrue(Files.isRegularFile(legacy));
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

    @Test
    void keepsUpWithTheDefaultSurveyRateAndTreatsQueuedDetailAsCovered() throws InterruptedException {
        String dimension = "minecraft:overworld";
        try (var atlas = new MapAtlas(saves.resolve("world"))) {
            loaded(atlas);
            atlas.observe(dimension, sample(-5, -5));
            // Waiting detail counts as coverage, so the overview survey skips a chunk that detail just captured.
            assertTrue(atlas.contains(dimension, -5, -5));

            // The default live and survey limits can queue about 17 observations per tick at 20 ticks per second.
            int observed = 1;
            for (int tick = 0; tick < 60; tick++) {
                for (int index = 0; index < 17; index++) atlas.observe(dimension, sample(observed++, 100));
                Thread.sleep(50);
            }
            int expected = observed;
            for (int attempt = 0; attempt < 500 && tiles(atlas.snapshot()) < expected; attempt++) Thread.sleep(10);
            assertEquals(expected, tiles(atlas.snapshot()));
        }
    }

    @Test
    void savesRegionsWhileOpenAndTheLegacyArchiveOnlyOnClose() throws Exception {
        Path world = saves.resolve("world");
        Path legacy = world.resolve("observatory-map/atlas-v1.bin");
        Path regions = world.resolve("observatory-map/atlas-regions-v1");
        try (var atlas = new MapAtlas(world)) {
            loaded(atlas);
            atlas.observe("minecraft:overworld", sample(3, 4));
            for (int attempt = 0; attempt < 500 && !hasRegionFile(regions); attempt++) Thread.sleep(10);
            assertTrue(hasRegionFile(regions));
            assertFalse(Files.exists(legacy));
        }
        assertTrue(Files.isRegularFile(legacy));
        try (var reopened = new MapAtlas(world)) {
            assertEquals(List.of(3), xCoordinates(loaded(reopened)));
        }
    }

    private static boolean hasRegionFile(Path directory) throws java.io.IOException {
        if (!Files.isDirectory(directory)) return false;
        try (var files = Files.list(directory)) {
            return files.anyMatch(file -> file.getFileName().toString().endsWith(".region"));
        }
    }

    private static int tiles(MapAtlas.Snapshot snapshot) {
        var dimensions = frame(snapshot).getAsJsonArray("dimensions");
        return dimensions.isEmpty() ? 0 : dimensions.get(0).getAsJsonObject().getAsJsonArray("tiles").size();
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
