package dev.observatory.map;

import com.google.gson.Gson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;

/** Serves bounded views of saved terrain without consulting the game world. */
final class MapDetail {
    static final int RADIUS = 16;
    private static final int MAX_COORDINATE = 1_875_000;
    private static final int MAX_TILES = 128;
    private static final int MAX_VIEWS = 4;
    private static final long MAX_BYTES = 4 * 1024 * 1024;
    private static final long UPDATE_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final Gson JSON = new Gson();
    private static final List<ChunkPos> OFFSETS = offsets();

    private final MapDetailStore store;
    private final LinkedHashMap<Query, View> views = new LinkedHashMap<>(8, .75f, true);

    MapDetail(MapDetailStore store) { this.store = store; }

    synchronized View view(Query query) {
        if (!store.ready()) return null;
        long revision = store.revision();
        long now = System.nanoTime();
        var previous = views.get(query);
        if (previous != null && (previous.revision == revision || now - previous.readAt < UPDATE_NANOS)) return previous;

        var tiles = new ArrayList<MapTerrain.Tile>();
        long bytes = 512;
        for (ChunkPos offset : OFFSETS) {
            var saved = store.get(query.dimension(), query.x() + offset.x, query.z() + offset.z);
            if (saved.isEmpty()) continue;
            var tile = saved.get();
            bytes += wireBytes(tile);
            if (bytes > MAX_BYTES) break;
            tiles.add(tile);
            if (tiles.size() == MAX_TILES) break;
        }
        if (previous != null && previous.tiles().equals(tiles)) {
            previous.revision = revision;
            previous.readAt = now;
            return previous;
        }
        var view = new View(query, List.copyOf(tiles), revision, now);
        views.put(query, view);
        if (views.size() > MAX_VIEWS) views.pollFirstEntry();
        return view;
    }

    private static long wireBytes(MapTerrain.Tile tile) {
        long bytes = 256L + tile.rgb().length() + tile.height().length() + tile.materials().length()
                + paletteBytes(tile.palette());
        var relief = tile.relief();
        if (relief != null) bytes += relief.rgb().length() + relief.columns().length() + paletteBytes(relief.palette());
        return bytes;
    }

    private static long paletteBytes(List<String> keys) {
        // Gson can escape a single UTF-16 code unit into six ASCII bytes.
        return keys.stream().mapToLong(key -> 3L + key.length() * 6L).sum();
    }

    private static List<ChunkPos> offsets() {
        var positions = new ArrayList<ChunkPos>();
        for (int z = -RADIUS; z <= RADIUS; z++) {
            for (int x = -RADIUS; x <= RADIUS; x++) positions.add(new ChunkPos(x, z));
        }
        positions.sort(Comparator.comparingInt(p -> p.x * p.x + p.z * p.z));
        return List.copyOf(positions);
    }

    record Query(String dimension, int x, int z) {
        static Query parse(String query) {
            if (query == null || query.length() > 512) return null;
            var fields = query.split("&", -1);
            if (fields.length != 3) return null;
            var values = new HashMap<String, String>();
            try {
                for (String field : fields) {
                    int separator = field.indexOf('=');
                    if (separator < 1 || values.putIfAbsent(field.substring(0, separator),
                            URLDecoder.decode(field.substring(separator + 1), StandardCharsets.UTF_8)) != null) return null;
                }
                String dimension = values.getOrDefault("dimension", "");
                var id = ResourceLocation.tryParse(dimension);
                if (dimension.length() > 256 || id == null || !id.toString().equals(dimension)) return null;
                int x = Integer.parseInt(values.get("x"));
                int z = Integer.parseInt(values.get("z"));
                if (Math.abs((long) x) > MAX_COORDINATE || Math.abs((long) z) > MAX_COORDINATE) return null;
                return new Query(dimension, x, z);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
    }

    static final class View {
        private final Frame frame;
        private final String etag = '"' + UUID.randomUUID().toString() + '"';
        private byte[] encoded;
        private long revision;
        private long readAt;

        View(Query query, List<MapTerrain.Tile> tiles, long revision, long readAt) {
            frame = new Frame(1, query.dimension(), query.x(), query.z(), tiles);
            this.revision = revision;
            this.readAt = readAt;
        }

        List<MapTerrain.Tile> tiles() { return frame.tiles(); }
        String dimension() { return frame.dimension(); }
        String etag() { return etag; }

        synchronized byte[] json() {
            if (encoded == null) encoded = JSON.toJson(frame).getBytes(StandardCharsets.UTF_8);
            return encoded;
        }
    }

    private record Frame(int schemaVersion, String dimension, int x, int z, List<MapTerrain.Tile> tiles) {}
}
