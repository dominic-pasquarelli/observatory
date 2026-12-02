package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.observatory.integration.SableMapGeometry;
import dev.observatory.map.MapPublication.Center;
import dev.observatory.map.MapPublication.Dimension;
import dev.observatory.map.MapPublication.Frame;
import dev.observatory.map.MapPublication.Integration;
import dev.observatory.map.MapPublication.Marker;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MapPublicationTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";

    @Test
    void incrementalEncodingMatchesThePlainFrameEncoding() {
        var tiles = new MapPublication.TileJson(16);
        var frame = frame(1_000, List.of(tile(0, 0, "AAAA"), reliefTile(1, -1)), List.of(tile(4, 4, "BBBB")),
                "Cloud <Skipper> & \"crew\"");
        assertArrayEquals(MapPublication.JSON.toJson(frame).getBytes(StandardCharsets.UTF_8),
                MapPublication.encode(frame, tiles));

        // A changed tile is encoded again while the unchanged ones keep their JSON.
        var unchanged = frame.dimensions().getFirst().tiles().getFirst();
        String before = tiles.json(unchanged);
        var changed = frame(2_000, List.of(unchanged, tile(1, -1, "CCCC")), List.of(), "Cloud Skipper");
        assertArrayEquals(MapPublication.JSON.toJson(changed).getBytes(StandardCharsets.UTF_8),
                MapPublication.encode(changed, tiles));
        assertSame(before, tiles.json(unchanged));
    }

    @Test
    void tileJsonStaysWithinItsCapacity() {
        var tiles = new MapPublication.TileJson(4);
        var first = tile(0, 0, "AAAA");
        String json = tiles.json(first);
        for (int x = 1; x <= 8; x++) tiles.json(tile(x, 0, "AAAA"));
        assertEquals(4, tiles.size());
        // An evicted tile still encodes correctly.
        assertEquals(json, tiles.json(first));
    }

    @Test
    void unchangedPartsKeepTheirEncodingAndValidatorAcrossPublications() {
        var tiles = new MapPublication.TileJson(16);
        var terrain = List.of(tile(0, 0, "AAAA"), tile(1, 0, "BBBB"));
        var first = new MapPublication(frame(1_000, terrain, List.of(), "Cloud Skipper"), null, tiles);
        var second = new MapPublication(frame(2_000, terrain, List.of(), "Renamed"), first, tiles);

        assertSame(first.part(MapHttp.FramePart.TERRAIN), second.part(MapHttp.FramePart.TERRAIN));
        assertSame(first.part(MapHttp.FramePart.MODELS), second.part(MapHttp.FramePart.MODELS));
        assertNotEquals(first.part(MapHttp.FramePart.MARKERS).etag(), second.part(MapHttp.FramePart.MARKERS).etag());
        assertEquals(2_000, second.sampledAt());

        // A rebuilt chain with identical content produces the identical validator.
        var rebuilt = new MapPublication(frame(1_000, List.copyOf(terrain), List.of(), "Cloud Skipper"), null,
                new MapPublication.TileJson(16));
        assertEquals(first.part(MapHttp.FramePart.TERRAIN).etag(), rebuilt.part(MapHttp.FramePart.TERRAIN).etag());
        assertEquals(first.payload().etag(), rebuilt.payload().etag());
    }

    @Test
    void dimensionFilterServesOneDimensionAndKeepsItsValidatorWhileAnotherChanges() {
        var tiles = new MapPublication.TileJson(16);
        var overworld = List.of(tile(0, 0, "AAAA"), tile(1, 0, "BBBB"));
        var first = new MapPublication(frame(1_000, overworld, List.of(tile(4, 4, "CCCC")), "Cloud Skipper"), null, tiles);
        var terrain = first.part(MapHttp.FramePart.TERRAIN, OVERWORLD);
        var expected = new Frame(1, 1_000, List.of(new Dimension(OVERWORLD, new Center(0, 0), overworld, List.of(),
                List.of())), List.of());
        assertArrayEquals(MapPublication.JSON.toJson(expected).getBytes(StandardCharsets.UTF_8), terrain.bytes());
        assertSame(first.part(MapHttp.FramePart.TERRAIN), first.part(MapHttp.FramePart.TERRAIN, null));

        // A dimension the frame lacks answers with an empty list instead of growing a cache entry per name.
        var absent = first.part(MapHttp.FramePart.TERRAIN, "example:unknown");
        assertEquals("{\"schemaVersion\":1,\"sampledAt\":1000,\"dimensions\":[],\"integrations\":[]}",
                new String(absent.bytes(), StandardCharsets.UTF_8));
        assertSame(absent, first.part(MapHttp.FramePart.TERRAIN, "example:other"));

        // Only the nether's terrain changes. The overworld filter keeps its bytes and validator.
        var second = new MapPublication(frame(2_000, overworld, List.of(tile(4, 4, "DDDD")), "Cloud Skipper"), first, tiles);
        assertNotEquals(first.part(MapHttp.FramePart.TERRAIN).etag(), second.part(MapHttp.FramePart.TERRAIN).etag());
        assertSame(terrain, second.part(MapHttp.FramePart.TERRAIN, OVERWORLD));
        assertNotEquals(first.part(MapHttp.FramePart.TERRAIN, NETHER).etag(),
                second.part(MapHttp.FramePart.TERRAIN, NETHER).etag());

        // Markers keep their integrations when filtered.
        String markers = new String(second.part(MapHttp.FramePart.MARKERS, NETHER).bytes(), StandardCharsets.UTF_8);
        assertEquals(true, markers.contains("\"integrations\":[{\"id\":\"aeronautics\",\"status\":\"available\"}]"));
        assertEquals(false, markers.contains(OVERWORLD));
    }

    static Frame frame(long sampledAt, List<MapTerrain.Tile> overworld, List<MapTerrain.Tile> nether, String ship) {
        var model = new SableMapGeometry.Model("fa348f2c-0522-41a8-8877-3e4227c79840",
                List.of(new SableMapGeometry.Block(0.5, 1, -2.25, 10, 20, 30)), List.of("minecraft:oak_planks"),
                List.of(new SableMapGeometry.Face(0, 1, 2, 3, 4, 5, 6, 7, 8, 0)),
                List.of(new SableMapGeometry.Detail(1, 2, 3, 0)));
        var markers = new ArrayList<Marker>();
        markers.add(new Marker("player:1", "player", "Steve", 1.5, 64, -3.25, 90.0));
        markers.add(new Marker("sable:1", "aeronautics", ship, 10, 120.5, 4, null));
        return new Frame(1, sampledAt, List.of(
                new Dimension(OVERWORLD, new Center(1.5, -3.25), overworld, List.copyOf(markers), List.of(model)),
                new Dimension(NETHER, new Center(0, 0), nether, List.of(), List.of())),
                List.of(new Integration("aeronautics", "available")));
    }

    static MapTerrain.Tile tile(int x, int z, String rgb) {
        return new MapTerrain.Tile(x, z, rgb, "AAA=", List.of("", "minecraft:stone"), "AAA=", null);
    }

    static MapTerrain.Tile reliefTile(int x, int z) {
        return new MapTerrain.Tile(x, z, "DDDD", "AAA=", List.of("", "minecraft:stone"), "AAA=",
                new MapTerrain.Relief(List.of("", "minecraft:water[level=0]"), "AAAA", "/38A"));
    }
}
