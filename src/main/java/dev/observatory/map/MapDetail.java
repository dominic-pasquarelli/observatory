package dev.observatory.map;

import com.google.gson.Gson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;

/** Serves bounded views of saved terrain without consulting the game world. */
final class MapDetail {
    static final int RADIUS = 16;
    static final int REGION_SIZE = 8;
    private static final int MAX_COORDINATE = 1_875_000;
    private static final int MAX_MATERIAL_REGIONS = 8;
    private static final int MAX_TILES = 128;
    // The wire-byte cap below bounds memory. This count only stops many tiny pages from crowding the map.
    private static final int MAX_VIEWS = 256;
    private static final int MAX_INDEXES = 8;
    private static final long MAX_BYTES = 4 * 1024 * 1024;
    private static final long MAX_CACHED_WIRE_BYTES = 32 * 1024 * 1024;
    private static final long UPDATE_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final Gson JSON = new Gson();
    private static final List<ChunkPos> OFFSETS = offsets();
    private static final List<ChunkPos> REGION_OFFSETS = regionOffsets();

    private final MapDetailStore store;
    // These monitors guard only the cache maps. Disk reads and index scans run outside them.
    private final LinkedHashMap<Query, View> views = new LinkedHashMap<>(8, .75f, true);
    private final LinkedHashMap<String, IndexSnapshot> indexes = new LinkedHashMap<>(4, .75f, true);
    private final InFlight<Query, View> viewBuilds = new InFlight<>();
    private final InFlight<String, MapAtlas.Snapshot> indexBuilds = new InFlight<>();
    private long cachedWireBytes;

    MapDetail(MapDetailStore store) { this.store = store; }

    MapAtlas.Snapshot indexSnapshot(String dimension) {
        if (!store.ready()) return null;
        var cached = cachedIndex(dimension, store.indexRevision(dimension));
        return cached != null ? cached : indexBuilds.compute(dimension, () -> buildIndex(dimension));
    }

    private MapAtlas.Snapshot cachedIndex(String dimension, long revision) {
        synchronized (indexes) {
            var previous = indexes.get(dimension);
            return previous != null && previous.revision() == revision ? previous.snapshot() : null;
        }
    }

    private MapAtlas.Snapshot buildIndex(String dimension) {
        long revision = store.indexRevision(dimension);
        var cached = cachedIndex(dimension, revision);
        if (cached != null) return cached;
        var coordinates = store.coordinates(dimension);
        coordinates.sort(Comparator.<int[]>comparingInt(tile -> tile[0]).thenComparingInt(tile -> tile[1]));
        var snapshot = MapAtlas.encode(new Index(1, dimension, coordinates));
        synchronized (indexes) {
            indexes.put(dimension, new IndexSnapshot(revision, snapshot));
            if (indexes.size() > MAX_INDEXES) indexes.pollFirstEntry();
        }
        return snapshot;
    }

    /** Serves a current cached view without waiting. Concurrent requests for one stale view share its rebuild. */
    View view(Query query) {
        if (!store.ready()) return null;
        var previous = cachedView(query);
        if (previous != null && previous.current(store.revision(), System.nanoTime())) return previous;
        return viewBuilds.compute(query, () -> buildView(query));
    }

    private View cachedView(Query query) {
        synchronized (views) { return views.get(query); }
    }

    private View buildView(Query query) {
        long revision = store.revision();
        long now = System.nanoTime();
        var previous = cachedView(query);
        if (previous != null && previous.current(revision, now)) return previous;

        long[] scope = store.viewRevisions(query);
        if (previous != null && Arrays.equals(previous.validation.scope(), scope)) {
            previous.validation = new Validation(scope, revision, now);
            return previous;
        }
        var tiles = new ArrayList<MapTerrain.Tile>();
        long bytes = 512;
        for (ChunkPos offset : query.size() == REGION_SIZE ? REGION_OFFSETS : OFFSETS) {
            var saved = store.get(query.dimension(), query.x() + offset.x, query.z() + offset.z);
            if (saved.isEmpty()) continue;
            var tile = saved.get();
            if (query.surface() && tile.relief() != null) {
                tile = new MapTerrain.Tile(tile.x(), tile.z(), tile.rgb(), tile.height(), tile.palette(), tile.materials(), null);
            }
            bytes += wireBytes(tile);
            if (bytes > MAX_BYTES) break;
            tiles.add(tile);
            if (tiles.size() == MAX_TILES) break;
        }
        if (previous != null && previous.tiles().equals(tiles)) {
            previous.validation = new Validation(scope, revision, now);
            return previous;
        }
        var view = new View(query, List.copyOf(tiles), revision, now);
        view.validation = new Validation(scope, revision, now);
        synchronized (views) {
            var replaced = views.put(query, view);
            if (replaced != null) cachedWireBytes -= replaced.wireBytes;
            cachedWireBytes += view.wireBytes;
            while (views.size() > MAX_VIEWS || cachedWireBytes > MAX_CACHED_WIRE_BYTES) {
                cachedWireBytes -= views.pollFirstEntry().getValue().wireBytes;
            }
        }
        return view;
    }

    static long wireBytes(MapTerrain.Tile tile) {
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

    private static List<ChunkPos> regionOffsets() {
        var positions = new ArrayList<ChunkPos>();
        for (int z = 0; z < REGION_SIZE; z++) for (int x = 0; x < REGION_SIZE; x++) positions.add(new ChunkPos(x, z));
        return List.copyOf(positions);
    }

    private static Map<String, String> fields(String query) {
        if (query == null || query.length() > 512) return null;
        var values = new HashMap<String, String>();
        try {
            for (String field : query.split("&", -1)) {
                int separator = field.indexOf('=');
                if (separator < 1 || values.putIfAbsent(field.substring(0, separator),
                        URLDecoder.decode(field.substring(separator + 1), StandardCharsets.UTF_8)) != null) return null;
            }
            return values;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String dimension(Map<String, String> fields) {
        String dimension = fields.getOrDefault("dimension", "");
        return validDimension(dimension) ? dimension : null;
    }

    /** A decoded dimension registry ID in canonical form, at most 256 characters. */
    static boolean validDimension(String dimension) {
        if (dimension == null || dimension.length() > 256) return false;
        var id = ResourceLocation.tryParse(dimension);
        return id != null && id.toString().equals(dimension);
    }

    static String indexDimension(String query) {
        var values = fields(query);
        return values != null && values.size() == 1 ? dimension(values) : null;
    }

    static Query atlasRegion(String query) {
        var values = fields(query);
        if (values == null || values.size() != 3) return null;
        String dimension = dimension(values);
        if (dimension == null) return null;
        try {
            int x = Integer.parseInt(values.get("x"));
            int z = Integer.parseInt(values.get("z"));
            return MapAtlas.validRegion(dimension, x, z) ? new Query(dimension, x, z, MapAtlas.REGION_SIZE) : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    record Query(String dimension, int x, int z, int size, boolean surface) {
        Query(String dimension, int x, int z) { this(dimension, x, z, 0); }
        Query(String dimension, int x, int z, int size) { this(dimension, x, z, size, false); }

        static Query parse(String query) {
            return coordinates(fields(query));
        }

        static List<Query> materials(String query) {
            var values = fields(query);
            if (values == null) return null;
            String regions = values.get("regions");
            if (regions == null) {
                var coordinates = coordinates(values);
                return coordinates == null ? null : List.of(coordinates);
            }
            String dimension = MapDetail.dimension(values);
            var origins = regions.split(",", -1);
            String profile = values.get("profile");
            if (dimension == null || values.size() != (profile == null ? 2 : 3)
                    || (profile != null && !"surface".equals(profile)) || origins.length > MAX_MATERIAL_REGIONS) return null;
            var pages = new LinkedHashSet<Query>();
            try {
                for (String origin : origins) {
                    var coordinates = origin.split(":", -1);
                    if (coordinates.length != 2) return null;
                    int x = Integer.parseInt(coordinates[0]);
                    int z = Integer.parseInt(coordinates[1]);
                    if (!validPosition(x, z) || x % REGION_SIZE != 0 || z % REGION_SIZE != 0) return null;
                    pages.add(new Query(dimension, x, z, REGION_SIZE, profile != null));
                }
                return List.copyOf(pages);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }

        private static Query coordinates(Map<String, String> values) {
            if (values == null) return null;
            String requestedSize = values.get("size");
            boolean region = requestedSize != null;
            String profile = values.get("profile");
            if (values.size() != (region ? 4 : 3) + (profile == null ? 0 : 1)
                    || region && !"8".equals(requestedSize) || profile != null && !"surface".equals(profile)) return null;
            String dimension = MapDetail.dimension(values);
            if (dimension == null) return null;
            try {
                int x = Integer.parseInt(values.get("x"));
                int z = Integer.parseInt(values.get("z"));
                if (!validPosition(x, z) || region && (x % REGION_SIZE != 0 || z % REGION_SIZE != 0)) return null;
                return new Query(dimension, x, z, region ? REGION_SIZE : 0, profile != null);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }

        private static boolean validPosition(int x, int z) {
            return Math.abs((long) x) <= MAX_COORDINATE && Math.abs((long) z) <= MAX_COORDINATE;
        }
    }

    static final class View {
        private final Frame frame;
        private final long wireBytes;
        private final Supplier<HttpPayload> payload;
        // Replaced as a whole by the single builder for this query, and read without a lock.
        private volatile Validation validation;

        View(Query query, List<MapTerrain.Tile> tiles, long revision, long readAt) {
            frame = new Frame(1, query.dimension(), query.x(), query.z(), tiles);
            payload = HttpPayload.lazy(() -> JSON.toJson(frame).getBytes(StandardCharsets.UTF_8));
            wireBytes = 512 + tiles.stream().mapToLong(MapDetail::wireBytes).sum();
            validation = new Validation(null, revision, readAt);
        }

        /** Unchanged since the store's last write, or checked within the last update interval. */
        private boolean current(long revision, long now) {
            var checked = validation;
            return checked.revision() == revision || now - checked.readAt() < UPDATE_NANOS;
        }

        List<MapTerrain.Tile> tiles() { return frame.tiles(); }
        String dimension() { return frame.dimension(); }
        /** Derived from the encoded page, so a rebuilt view of the same tiles keeps its validator. */
        String etag() { return payload().etag(); }

        byte[] json() { return payload().bytes().clone(); }

        HttpPayload payload() { return payload.get(); }
    }

    private record Frame(int schemaVersion, String dimension, int x, int z, List<MapTerrain.Tile> tiles) {}
    private record Index(int schemaVersion, String dimension, List<int[]> tiles) {}
    private record IndexSnapshot(long revision, MapAtlas.Snapshot snapshot) {}
    private record Validation(long[] scope, long revision, long readAt) {}
}
