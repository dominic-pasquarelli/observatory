package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonSerializer;
import com.google.gson.reflect.TypeToken;
import dev.observatory.integration.SableMapGeometry;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import net.minecraft.world.level.ChunkPos;

/**
 * One published version-one browser frame and its split parts. HTTP workers share one encoding per part and never
 * touch live objects. A part whose content is unchanged since the previous publication keeps its encoding.
 */
final class MapPublication {
    static final int MAX_MATERIAL_STATES = 384;
    private static final int MAX_HULL_MATERIAL_STATES = MAX_MATERIAL_STATES / 2;
    private static final Comparator<MapTerrain.Tile> TILE_ORDER =
            Comparator.comparingInt(MapTerrain.Tile::x).thenComparingInt(MapTerrain.Tile::z);
    private static final Center STATIC_CENTER = new Center(0, 0);
    static final Gson JSON = new GsonBuilder().registerTypeAdapter(SableMapGeometry.Block.class,
            (JsonSerializer<SableMapGeometry.Block>) (block, type, context) -> {
                var tuple = new JsonArray(6);
                tuple.add(block.x());
                tuple.add(block.y());
                tuple.add(block.z());
                tuple.add(block.r());
                tuple.add(block.g());
                tuple.add(block.b());
                return tuple;
            }).registerTypeAdapter(SableMapGeometry.Face.class,
            (JsonSerializer<SableMapGeometry.Face>) (face, type, context) -> {
                var tuple = new JsonArray(10);
                tuple.add(face.x());
                tuple.add(face.y());
                tuple.add(face.z());
                tuple.add(face.side());
                tuple.add(face.u());
                tuple.add(face.v());
                tuple.add(face.r());
                tuple.add(face.g());
                tuple.add(face.b());
                tuple.add(face.material());
                return tuple;
            }).registerTypeAdapter(SableMapGeometry.Detail.class,
            (JsonSerializer<SableMapGeometry.Detail>) (detail, type, context) -> {
                var tuple = new JsonArray(4);
                tuple.add(detail.x());
                tuple.add(detail.y());
                tuple.add(detail.z());
                tuple.add(detail.material());
                return tuple;
            }).create();

    private static final Type MARKERS = new TypeToken<List<Marker>>() {}.getType();
    private static final Type MODELS = new TypeToken<List<SableMapGeometry.Model>>() {}.getType();
    private static final Type INTEGRATIONS = new TypeToken<List<Integration>>() {}.getType();

    private final Frame frame;
    private final EnumMap<MapHttp.FramePart, EncodedFrame> parts = new EnumMap<>(MapHttp.FramePart.class);
    private final Supplier<HttpPayload> payload;
    private Set<String> materialKeys;

    MapPublication(Frame frame, MapPublication previous, TileJson tiles) {
        this.frame = frame;
        this.payload = HttpPayload.lazy(() -> encode(frame, tiles));
        for (var part : MapHttp.FramePart.values()) {
            var dimensions = frame.dimensions().stream().map(dimension -> switch (part) {
                case MARKERS -> new Dimension(dimension.id(), dimension.center(), List.of(), dimension.markers(), List.of());
                case TERRAIN -> new Dimension(dimension.id(), STATIC_CENTER,
                        dimension.tiles().stream().sorted(TILE_ORDER).toList(), List.of(), List.of());
                case MODELS -> new Dimension(dimension.id(), STATIC_CENTER, List.of(), List.of(), dimension.airshipModels());
            }).toList();
            var integrations = part == MapHttp.FramePart.MARKERS ? frame.integrations() : List.<Integration>of();
            var current = new Frame(frame.schemaVersion(), frame.sampledAt(), dimensions, integrations);
            var before = previous == null ? null : previous.parts.get(part);
            if (before != null && before.frame.dimensions().equals(dimensions)
                    && before.frame.integrations().equals(integrations)) {
                parts.put(part, before);
            } else {
                parts.put(part, new EncodedFrame(current, tiles, before));
            }
        }
    }

    long sampledAt() { return frame.sampledAt(); }

    /** The aggregate frame for existing clients. */
    HttpPayload payload() { return payload.get(); }

    HttpPayload part(MapHttp.FramePart part) { return parts.get(part).payload.get(); }

    /**
     * One dimension of a part, or a part with no dimensions when the frame lacks that dimension. A dimension whose
     * content is unchanged keeps its encoding and validator even when another dimension changed.
     */
    HttpPayload part(MapHttp.FramePart part, String dimension) {
        var encoded = parts.get(part);
        if (dimension == null) return encoded.payload.get();
        return encoded.dimensions.getOrDefault(dimension, encoded.none).get();
    }

    synchronized Set<String> materialKeys() {
        if (materialKeys == null) materialKeys = collectMaterialKeys(List.of());
        return materialKeys;
    }

    Set<String> materialKeys(List<MapDetail.View> views) {
        if (views.isEmpty()) return materialKeys();
        var current = new HashSet<Long>();
        for (Dimension dimension : frame.dimensions()) {
            if (!dimension.id().equals(views.getFirst().dimension())) continue;
            for (var tile : dimension.tiles()) current.add(ChunkPos.asLong(tile.x(), tile.z()));
        }
        var saved = new ArrayList<MapTerrain.Tile>();
        for (var view : views) for (var tile : view.tiles()) {
            if (current.add(ChunkPos.asLong(tile.x(), tile.z()))) saved.add(tile);
        }
        return saved.isEmpty() ? materialKeys() : collectMaterialKeys(saved);
    }

    private Set<String> collectMaterialKeys(List<MapTerrain.Tile> saved) {
        var hull = new TreeSet<String>();
        for (Dimension dimension : frame.dimensions()) {
            for (var model : dimension.airshipModels()) {
                for (String key : model.palette()) {
                    if (hull.size() >= MAX_HULL_MATERIAL_STATES) break;
                    if (validMaterial(key)) hull.add(key);
                }
            }
        }
        var detailed = new TreeSet<String>();
        for (var tile : saved) {
            if (tile.relief() != null) collectTerrainMaterials(detailed, hull, tile.relief().palette(), true);
        }
        for (Dimension dimension : frame.dimensions()) {
            for (var tile : dimension.tiles().reversed()) {
                if (tile.relief() == null) continue;
                collectTerrainMaterials(detailed, hull, tile.relief().palette(), true);
            }
        }
        var terrain = new TreeSet<>(detailed);
        for (var tile : saved) collectTerrainMaterials(terrain, hull, tile.palette(), false);
        for (Dimension dimension : frame.dimensions()) {
            for (var tile : dimension.tiles().reversed()) {
                collectTerrainMaterials(terrain, hull, tile.palette(), false);
            }
        }
        for (var tile : saved) {
            if (tile.relief() != null) collectTerrainMaterials(terrain, hull, tile.relief().palette(), false);
        }
        for (Dimension dimension : frame.dimensions()) {
            for (var tile : dimension.tiles().reversed()) {
                if (tile.relief() != null) collectTerrainMaterials(terrain, hull, tile.relief().palette(), false);
            }
        }
        // Sort each part so unchanged state coverage keeps its atlas indices as tile recency rotates.
        var keys = new LinkedHashSet<>(hull);
        keys.addAll(terrain);
        return Collections.unmodifiableSet(keys);
    }

    private static void collectTerrainMaterials(Set<String> terrain, Set<String> hull, List<String> palette,
            boolean detailedOnly) {
        for (String key : palette) {
            if (terrain.size() + hull.size() >= MAX_MATERIAL_STATES) return;
            if (validMaterial(key) && !hull.contains(key) && (!detailedOnly || BlockMaterials.hasPreviewModel(key))) {
                terrain.add(key);
            }
        }
    }

    private static boolean validMaterial(String key) {
        return !key.isEmpty() && key.length() <= 512;
    }

    /**
     * Writes the same bytes as {@code JSON.toJson(frame)}, but takes each tile's JSON from the cache, so a frame
     * that differs from the previous one by a few tiles encodes only those tiles.
     */
    static byte[] encode(Frame frame, TileJson tiles) {
        var buffer = new StringWriter(16_384);
        try (var writer = JSON.newJsonWriter(buffer)) {
            writer.beginObject();
            writer.name("schemaVersion").value(frame.schemaVersion());
            writer.name("sampledAt").value(frame.sampledAt());
            writer.name("dimensions").beginArray();
            for (var dimension : frame.dimensions()) {
                writer.beginObject();
                writer.name("id").value(dimension.id());
                writer.name("center");
                JSON.toJson(dimension.center(), Center.class, writer);
                writer.name("tiles").beginArray();
                for (var tile : dimension.tiles()) writer.jsonValue(tiles.json(tile));
                writer.endArray();
                writer.name("markers");
                JSON.toJson(dimension.markers(), MARKERS, writer);
                writer.name("airshipModels");
                JSON.toJson(dimension.airshipModels(), MODELS, writer);
                writer.endObject();
            }
            writer.endArray();
            writer.name("integrations");
            JSON.toJson(frame.integrations(), INTEGRATIONS, writer);
            writer.endObject();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return buffer.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Keeps each live tile's JSON while MapSnapshots keeps publishing the same tile object. An unchanged tile is
     * the same object across samples, so identity is the key. The least recently encoded tiles leave first.
     */
    static final class TileJson {
        private final int capacity;
        private final LinkedHashMap<Identity, String> encoded = new LinkedHashMap<>(64, .75f, true);

        TileJson(int capacity) { this.capacity = capacity; }

        String json(MapTerrain.Tile tile) {
            var key = new Identity(tile);
            synchronized (encoded) {
                var cached = encoded.get(key);
                if (cached != null) return cached;
            }
            String json = JSON.toJson(tile);
            synchronized (encoded) {
                encoded.put(key, json);
                while (encoded.size() > capacity) encoded.pollFirstEntry();
            }
            return json;
        }

        int size() {
            synchronized (encoded) { return encoded.size(); }
        }

        private record Identity(MapTerrain.Tile tile) {
            @Override public boolean equals(Object other) { return other instanceof Identity key && key.tile == tile; }
            @Override public int hashCode() { return System.identityHashCode(tile); }
        }
    }

    record Center(double x, double z) {}
    record Marker(String id, String kind, String label, double x, double y, double z, Double yaw) {}
    record Dimension(String id, Center center, List<MapTerrain.Tile> tiles, List<Marker> markers,
            List<SableMapGeometry.Model> airshipModels) {}
    record Integration(String id, String status) {}
    record Frame(int schemaVersion, long sampledAt, List<Dimension> dimensions, List<Integration> integrations) {}

    /** One part's frame, encoded on its first request and reused while the part is unchanged. */
    private static final class EncodedFrame {
        private final Frame frame;
        private final Supplier<HttpPayload> payload;
        // One entry per dimension in this frame, so the filtered encodings stay bounded by the frame.
        private final Map<String, Supplier<HttpPayload>> dimensions;
        private final Supplier<HttpPayload> none;

        private EncodedFrame(Frame frame, TileJson tiles, EncodedFrame before) {
            this.frame = frame;
            this.payload = HttpPayload.lazy(() -> encode(frame, tiles));
            boolean sameIntegrations = before != null && before.frame.integrations().equals(frame.integrations());
            var filtered = new HashMap<String, Supplier<HttpPayload>>();
            for (var dimension : frame.dimensions()) {
                var reused = sameIntegrations ? before.unchanged(dimension) : null;
                var single = new Frame(frame.schemaVersion(), frame.sampledAt(), List.of(dimension), frame.integrations());
                filtered.putIfAbsent(dimension.id(), reused != null ? reused : HttpPayload.lazy(() -> encode(single, tiles)));
            }
            this.dimensions = Map.copyOf(filtered);
            var empty = new Frame(frame.schemaVersion(), frame.sampledAt(), List.of(), frame.integrations());
            this.none = sameIntegrations ? before.none : HttpPayload.lazy(() -> encode(empty, tiles));
        }

        private Supplier<HttpPayload> unchanged(Dimension dimension) {
            for (var previous : frame.dimensions()) {
                if (previous.id().equals(dimension.id())) {
                    return previous.equals(dimension) ? dimensions.get(dimension.id()) : null;
                }
            }
            return null;
        }
    }
}
