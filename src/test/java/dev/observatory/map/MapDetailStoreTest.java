package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapDetailStoreTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String END = "minecraft:the_end";
    @TempDir Path saves;

    @Test
    void restoresFullTilesForTheCorrectSaveAndDimension() throws Exception {
        Path world = saves.resolve("world");
        var detailed = tile(-8, 42, 96, "minecraft:oak_stairs[facing=east]");
        var end = tile(-8, 42, -16, "minecraft:end_stone");
        try (var store = new MapDetailStore(world)) {
            store.observe(OVERWORLD, detailed);
            store.observe(END, end);
        }

        try (var store = new MapDetailStore(world); var other = new MapDetailStore(saves.resolve("other"))) {
            await(store::ready);
            await(other::ready);
            assertEquals(2, store.count());
            assertEquals(detailed, store.get(OVERWORLD, -8, 42).orElseThrow());
            assertEquals(end, store.get(END, -8, 42).orElseThrow());
            assertTrue(store.get(OVERWORLD, -8, 43).isEmpty());
            assertTrue(other.get(OVERWORLD, -8, 42).isEmpty());
            var detail = new MapDetail(store);
            assertEquals("{\"schemaVersion\":1,\"dimension\":\"minecraft:overworld\",\"tiles\":[[-8,42]]}",
                    new String(detail.indexSnapshot(OVERWORLD).json(), java.nio.charset.StandardCharsets.UTF_8));
            var full = detail.view(new MapDetail.Query(OVERWORLD, -8, 40, 8));
            var surface = detail.view(new MapDetail.Query(OVERWORLD, -8, 40, 8, true));
            assertEquals(List.of(detailed), full.tiles());
            assertEquals(List.of(new MapTerrain.Tile(detailed.x(), detailed.z(), detailed.rgb(), detailed.height(),
                    detailed.palette(), detailed.materials(), null)), surface.tiles());
            assertNotEquals(full.etag(), surface.etag());
            assertTrue(surface.json().length < full.json().length);
            assertEquals(detailed, store.get(OVERWORLD, -8, 42).orElseThrow());
            assertTrue(detail.view(new MapDetail.Query(OVERWORLD, -16, 40, 8)).tiles().isEmpty());
            assertFalse(Files.exists(saves.resolve("other")));
            assertThrows(UnsupportedOperationException.class,
                    () -> store.get(OVERWORLD, -8, 42).orElseThrow().relief().palette().clear());
        }
    }

    @Test
    void keepsTheLatestObservationAndEvictsTheOldestTileAtCapacity() throws Exception {
        Path world = saves.resolve("world");
        var updated = tile(1, 0, 80, "minecraft:stone_bricks");
        try (var store = new MapDetailStore(world, 2)) {
            store.observe(OVERWORLD, tile(0, 0, 58, "minecraft:dirt"));
            store.observe(OVERWORLD, tile(1, 0, 71, "minecraft:stone"));
            store.observe(OVERWORLD, updated);
            store.observe(OVERWORLD, tile(2, 0, 66, "minecraft:grass_block"));
        }
        try (var store = new MapDetailStore(world, 2)) {
            await(store::ready);
            assertEquals(2, store.count());
            assertTrue(store.get(OVERWORLD, 0, 0).isEmpty());
            assertEquals(updated, store.get(OVERWORLD, 1, 0).orElseThrow());
            assertEquals("minecraft:grass_block", store.get(OVERWORLD, 2, 0).orElseThrow().palette().get(1));
        }
    }

    @Test
    void identicalObservationsDoNotInvalidateArchiveResponses() throws Exception {
        var sample = tile(7, 0, 48, "minecraft:dirt");
        var witness = tile(8, 0, 62, "minecraft:stone");
        try (var store = new MapDetailStore(saves.resolve("world"))) {
            store.observe(OVERWORLD, sample);
            await(() -> store.get(OVERWORLD, 7, 0).isPresent());
            long firstRevision = store.revision();
            store.observe(OVERWORLD, sample);
            store.observe(OVERWORLD, witness);
            await(() -> store.get(OVERWORLD, 8, 0).isPresent());
            assertEquals(firstRevision + 1, store.revision());
        }
    }

    @Test
    void distantWritesLeavePageVersionsAloneAndTileReplacementsLeaveIndexUnchanged() throws Exception {
        var page = new MapDetail.Query(OVERWORLD, -8, 0, 8);
        var original = tile(-1, 0, 64, "minecraft:dirt");
        var updated = tile(-1, 0, 66, "minecraft:stone");
        try (var store = new MapDetailStore(saves.resolve("world"), 2)) {
            store.observe(OVERWORLD, original);
            await(() -> store.get(OVERWORLD, -1, 0).isPresent());
            long[] first = store.viewRevisions(page);
            store.observe(OVERWORLD, tile(32, 32, 64, "minecraft:grass_block"));
            await(() -> store.get(OVERWORLD, 32, 32).isPresent());
            assertArrayEquals(first, store.viewRevisions(page));

            var detail = new MapDetail(store);
            var index = detail.indexSnapshot(OVERWORLD);
            store.observe(OVERWORLD, updated);
            await(() -> store.get(OVERWORLD, -1, 0).filter(updated::equals).isPresent());
            assertFalse(Arrays.equals(first, store.viewRevisions(page)));
            assertSame(index, detail.indexSnapshot(OVERWORLD));

            store.observe(OVERWORLD, tile(64, 64, 70, "minecraft:clay"));
            await(() -> store.get(OVERWORLD, 64, 64).isPresent());
            assertNotSame(index, detail.indexSnapshot(OVERWORLD));
            assertTrue(store.get(OVERWORLD, 32, 32).isEmpty());
            assertTrue(store.get(OVERWORLD, -1, 0).isPresent());
        }
    }

    @Test
    void keepsAFullRenderDistanceAlongsidePreviouslySavedTerrain() throws Exception {
        Path world = saves.resolve("wide");
        var oldTerrain = tile(48, 0, 71, "minecraft:stone");
        try (var legacyStore = new MapDetailStore(world, 2048)) {
            legacyStore.observe(OVERWORLD, oldTerrain);
        }
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            assertTrue(store.hasObservation(OVERWORLD, 48, 0));
            assertFalse(store.hasObservation(OVERWORLD, -32, -32));
            var sample = tile(0, 0, 64, "minecraft:dirt");
            for (int x = -32; x <= 32; x++) {
                for (int z = -32; z <= 32; z++) {
                    await(store::canQueueSurvey);
                    store.observe(OVERWORLD, new MapTerrain.Tile(x, z, sample.rgb(), sample.height(), sample.palette(),
                            sample.materials(), sample.relief()));
                }
            }
            assertTrue(store.hasObservation(OVERWORLD, 32, 32));
        }

        try (var reopened = new MapDetailStore(world)) {
            await(reopened::ready);
            assertEquals(65 * 65 + 1, reopened.coordinates(OVERWORLD).size());
            assertEquals(oldTerrain, reopened.get(OVERWORLD, 48, 0).orElseThrow());
            assertTrue(reopened.get(OVERWORLD, -32, -32).isPresent());
            assertTrue(reopened.get(OVERWORLD, 32, 32).isPresent());
        }
    }

    @Test
    void fallsBackForOneCorruptTileAndRepairsItOnAVisit() throws Exception {
        Path world = saves.resolve("world");
        var first = tile(3, 8, 63, "minecraft:grass_block");
        var second = tile(9, 8, 78, "minecraft:clay");
        try (var store = new MapDetailStore(world)) {
            store.observe(OVERWORLD, first);
            store.observe(OVERWORLD, second);
        }
        try (var files = Files.newDirectoryStream(world.resolve("observatory-map/detail-v1"), "*.3.8.tile")) {
            Files.writeString(files.iterator().next(), "interrupted payload");
        }
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            assertTrue(store.get(OVERWORLD, 3, 8).isEmpty());
            assertEquals(second, store.get(OVERWORLD, 9, 8).orElseThrow());
            store.observe(OVERWORLD, first);
        }
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            assertEquals(first, store.get(OVERWORLD, 3, 8).orElseThrow());
        }
    }

    @Test
    void closingAnOlderSessionCannotOverwriteTheNewerTile() throws Exception {
        Path world = saves.resolve("world");
        var newerTile = tile(0, 0, 78, "minecraft:clay");
        try (var older = new MapDetailStore(world)) {
            older.observe(OVERWORLD, tile(0, 0, 64, "minecraft:dirt"));
            try (var newer = new MapDetailStore(world)) {
                newer.observe(OVERWORLD, newerTile);
            }
        }
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            assertEquals(newerTile, store.get(OVERWORLD, 0, 0).orElseThrow());
        }
    }

    @Test
    void coverageChecksAlternateDimensionsAndRejectInvalidScopes() throws Exception {
        Path world = saves.resolve("world");
        String nether = "minecraft:the_nether";
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            store.observe(OVERWORLD, tile(2, 3, 70, "minecraft:stone"));
            store.observe(nether, tile(2, 3, 40, "minecraft:netherrack"));
            store.observe("Bad Dimension", tile(2, 3, 40, "minecraft:stone"));
            store.observe(OVERWORLD, tile(1_875_001, 0, 70, "minecraft:stone"));
            // Queued observations already count, before the disk worker saves them.
            assertTrue(store.hasObservation(nether, 2, 3));
            await(() -> store.count() == 2);
            for (int round = 0; round < 3; round++) {
                for (String dimension : List.of(OVERWORLD, nether, END)) {
                    assertEquals(!dimension.equals(END), store.hasObservation(dimension, 2, 3), dimension);
                    assertFalse(store.hasObservation(dimension, 3, 2));
                }
            }
            assertFalse(store.hasObservation("Bad Dimension", 2, 3));
            assertFalse(store.hasObservation(null, 2, 3));
            assertFalse(store.hasObservation(OVERWORLD, 1_875_001, 0));
            assertTrue(store.get("Bad Dimension", 2, 3).isEmpty());
            assertTrue(store.coordinates("Bad Dimension").isEmpty());
            assertEquals(1, store.coordinates(nether).size());
        }
    }

    @Test
    void rebuiltDetailPagesKeepTheirValidatorUntilTheirTilesChange() throws Exception {
        Path world = saves.resolve("world");
        var page = new MapDetail.Query(OVERWORLD, 0, 0, 8);
        try (var store = new MapDetailStore(world)) {
            await(store::ready);
            store.observe(OVERWORLD, tile(1, 2, 70, "minecraft:stone"));
            store.observe(OVERWORLD, tile(3, 4, 71, "minecraft:dirt"));
            await(() -> store.count() == 2);

            // A view rebuilt after eviction or a restart has the same validator, so a browser revalidates with 304.
            String tag = new MapDetail(store).view(page).etag();
            assertEquals(tag, new MapDetail(store).view(page).etag());
            var detail = new MapDetail(store);
            for (int x = 0; x < 300; x += 8) detail.view(new MapDetail.Query(OVERWORLD, x + 64, 0, 8));
            assertEquals(tag, detail.view(page).etag());

            store.observe(OVERWORLD, tile(3, 4, 90, "minecraft:dirt"));
            await(() -> !tag.equals(new MapDetail(store).view(page).etag()));
        }
    }

    private static void await(java.util.function.BooleanSupplier completed) throws InterruptedException {
        for (int attempt = 0; attempt < 400 && !completed.getAsBoolean(); attempt++) Thread.sleep(10);
        assertTrue(completed.getAsBoolean());
    }

    private static MapTerrain.Tile tile(int x, int z, int y, String material) {
        var rgb = new byte[16 * 16 * 3];
        rgb[2] = (byte) y;
        var height = ByteBuffer.allocate(16 * 16 * 2).order(ByteOrder.LITTLE_ENDIAN);
        var materials = ByteBuffer.allocate(height.capacity()).order(ByteOrder.LITTLE_ENDIAN);
        var profiles = ByteBuffer.allocate(16 * 16 * 6).order(ByteOrder.LITTLE_ENDIAN);
        for (int cell = 0; cell < 16 * 16; cell++) {
            height.putShort((short) (y + 1));
            materials.putShort((short) 1);
            profiles.putShort((short) y).put((byte) 1).put((byte) 1).putShort((short) 1);
        }
        var palette = List.of("", material);
        var encoder = Base64.getEncoder();
        var relief = new MapTerrain.Relief(palette, encoder.encodeToString(new byte[] {0, 0, 0, 42, 86, 30}),
                encoder.encodeToString(profiles.array()));
        return new MapTerrain.Tile(x, z, encoder.encodeToString(rgb), encoder.encodeToString(height.array()), palette,
                encoder.encodeToString(materials.array()), relief);
    }
}
