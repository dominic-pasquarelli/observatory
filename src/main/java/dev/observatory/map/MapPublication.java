package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonSerializer;
import dev.observatory.integration.SableMapGeometry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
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

    private final Frame frame;
    private final EnumMap<MapHttp.FramePart, EncodedFrame> parts = new EnumMap<>(MapHttp.FramePart.class);
    private final Supplier<HttpPayload> payload;
    private Set<String> materialKeys;

    MapPublication(Frame frame, MapPublication previous) {
        this.frame = frame;
        this.payload = HttpPayload.lazy(() -> JSON.toJson(frame).getBytes(StandardCharsets.UTF_8));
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
                parts.put(part, new EncodedFrame(current));
            }
        }
    }

    long sampledAt() { return frame.sampledAt(); }

    /** The aggregate frame for existing clients. */
    HttpPayload payload() { return payload.get(); }

    HttpPayload part(MapHttp.FramePart part) { return parts.get(part).payload.get(); }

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

        private EncodedFrame(Frame frame) {
            this.frame = frame;
            this.payload = HttpPayload.lazy(() -> JSON.toJson(frame).getBytes(StandardCharsets.UTF_8));
        }
    }
}
