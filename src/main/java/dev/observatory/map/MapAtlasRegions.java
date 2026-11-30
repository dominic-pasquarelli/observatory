package dev.observatory.map;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stores explored overview in independently replaceable files with a bounded hot-page cache. */
final class MapAtlasRegions {
    static final int SIZE = 32;
    private static final Logger LOGGER = LoggerFactory.getLogger(MapAtlasRegions.class);
    private static final int MAGIC = 0x4f425231; // OBR1
    private static final int GRID = MapTerrain.OVERVIEW_SIDE;
    private static final int CELLS = GRID * GRID;
    private static final int COORDINATES = SIZE * SIZE;
    private static final int MASK_BYTES = COORDINATES / Byte.SIZE;
    private static final int COLOR_BYTES = CELLS * 3;
    private static final int HEIGHT_BYTES = CELLS * Short.BYTES;
    private static final int MAX_FILE_BYTES = 1024 + COORDINATES * (Short.BYTES + COLOR_BYTES + HEIGHT_BYTES);
    private static final int MAX_PREVIEWS = 8192;
    private static final int MAX_INDEXES = 8;
    private static final int MAX_PAGES = 24;
    private static final int MAX_PENDING = 16384;
    private static final short NO_SURFACE = Short.MIN_VALUE;
    private static final Comparator<MapAtlas.WireTile> WIRE_ORDER =
            Comparator.comparingInt(MapAtlas.WireTile::x).thenComparingInt(MapAtlas.WireTile::z);

    private final Path directory;
    private final ConcurrentHashMap<RegionKey, Metadata> metadata = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> prefixes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> revisions = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, CachedIndex> indexes = new LinkedHashMap<>(8, .75f, true);
    private final LinkedHashMap<RegionKey, RegionPage> pages = new LinkedHashMap<>(16, .75f, true);
    private final LinkedHashMap<ChunkKey, MapAtlas.Tile> pending = new LinkedHashMap<>();
    private volatile boolean ready;

    MapAtlasRegions(Path file) { directory = file.resolveSibling("atlas-regions-v1"); }

    boolean contains(String dimension, int x, int z) {
        var key = RegionKey.containing(dimension, x, z);
        var region = metadata.get(key);
        return region != null && region.occupied().get(key.local(x, z));
    }

    void load() {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.newDirectoryStream(directory, "*.region")) {
            for (Path file : files) {
                try (var input = open(file)) {
                    var region = readHeader(input);
                    if (!file.equals(file(region.key())) || Files.size(file) != encodedBytes(region)) {
                        throw new IOException("Incorrect atlas region path or size");
                    }
                    metadata.put(region.key(), region);
                } catch (IOException malformed) {
                    LOGGER.warn("Ignoring an unreadable Observatory atlas region {}: {}", file, malformed.toString());
                }
            }
        } catch (IOException failure) {
            LOGGER.warn("Unable to open the Observatory atlas regions at {}: {}", directory, failure.toString());
        }
    }

    void ready() { ready = true; }

    boolean needsLegacyImport() {
        return !Files.isRegularFile(directory.resolve("legacy-imported-v1"), LinkOption.NOFOLLOW_LINKS);
    }

    void markLegacyImported() throws IOException {
        Files.createDirectories(directory);
        try {
            Files.createFile(directory.resolve("legacy-imported-v1"));
        } catch (FileAlreadyExistsException alreadyMarked) {
            // A previous checkpoint completed the import.
        }
    }

    void observe(String dimension, int x, int z, MapAtlas.Tile tile) {
        var key = new ChunkKey(dimension, x, z);
        pending.remove(key);
        pending.put(key, tile);
        if (pending.size() > MAX_PENDING) pending.pollFirstEntry();
    }

    boolean checkpoint() {
        if (pending.isEmpty()) return true;
        var batch = new LinkedHashMap<RegionKey, List<ChunkKey>>();
        for (var chunk : pending.keySet()) {
            batch.computeIfAbsent(RegionKey.containing(chunk.dimension(), chunk.x(), chunk.z()),
                    ignored -> new ArrayList<>()).add(chunk);
        }
        for (var entry : batch.entrySet()) {
            try {
                write(entry.getKey(), entry.getValue());
                entry.getValue().forEach(pending::remove);
            } catch (IOException | RuntimeException failure) {
                LOGGER.warn("Unable to update Observatory atlas region {}: {}", entry.getKey(), failure.toString());
            }
        }
        return pending.isEmpty();
    }

    MapAtlas.Snapshot region(String dimension, int x, int z) {
        if (!ready) return null;
        var key = new RegionKey(dimension, x, z);
        try {
            return page(key).snapshot();
        } catch (IOException failure) {
            return null;
        }
    }

    synchronized MapAtlas.Snapshot index(String dimension) {
        if (!ready) return null;
        long revision = revisions.getOrDefault(dimension, 0L);
        var cached = indexes.get(dimension);
        if (cached != null && cached.revision() == revision) return cached.snapshot();
        var regions = metadata.values().stream().filter(region -> dimension.equals(region.key().dimension())).toList();
        int size = SIZE;
        Map<RegionKey, TerrainSummary> merged = Map.of();
        if (regions.size() > MAX_PREVIEWS) {
            do {
                size *= 2;
                merged = merge(regions, size);
            } while (merged.size() > MAX_PREVIEWS);
        }
        List<MapAtlas.WireTile> previews = size == SIZE
                ? regions.stream().map(region -> MapAtlas.wire(region.preview())).sorted(WIRE_ORDER).toList()
                : merged.entrySet().stream().map(entry -> MapAtlas.wire(entry.getValue().tile(entry.getKey())))
                        .sorted(WIRE_ORDER).toList();
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        long count = 0;
        for (var region : regions) {
            minX = Math.min(minX, region.minX());
            minZ = Math.min(minZ, region.minZ());
            maxX = Math.max(maxX, region.maxX());
            maxZ = Math.max(maxZ, region.maxZ());
            count += region.count();
        }
        var snapshot = MapAtlas.encode(count == 0 ? new Index(1, dimension, SIZE, SIZE, 0, 0, 0, 0, 0, List.of())
                : new Index(1, dimension, SIZE, size, minX, minZ, maxX, maxZ, count, previews));
        // Typical dimensions keep a cached validator. Arbitrary missing dimensions allocate no entries.
        if (!regions.isEmpty()) indexes.put(dimension, new CachedIndex(revision, snapshot));
        else indexes.remove(dimension);
        if (indexes.size() > MAX_INDEXES) indexes.pollFirstEntry();
        return snapshot;
    }

    private static Map<RegionKey, TerrainSummary> merge(List<Metadata> regions, int size) {
        var merged = new HashMap<RegionKey, TerrainSummary>();
        for (var region : regions) {
            var source = region.key();
            var key = new RegionKey(source.dimension(), origin(source.x(), size), origin(source.z(), size));
            var summary = merged.computeIfAbsent(key, ignored -> new TerrainSummary());
            int cellSpan = size / GRID;
            int sourceSpan = SIZE / GRID;
            byte[] colors = region.preview().rgb();
            byte[] heights = region.preview().height();
            for (int z = 0; z < GRID; z++) {
                int row = (source.z() - key.z() + z * sourceSpan) / cellSpan;
                for (int x = 0; x < GRID; x++) {
                    int column = (source.x() - key.x() + x * sourceSpan) / cellSpan;
                    summary.add(column + row * GRID, colors, heights, x + z * GRID);
                }
            }
        }
        return merged;
    }

    private RegionPage page(RegionKey key) throws IOException {
        Metadata expected;
        synchronized (pages) {
            expected = metadata.get(key);
            var previous = pages.get(key);
            if (previous != null && previous.metadata() == expected) return previous;
        }
        var loaded = page(key, expected, expected == null ? Map.of() : read(key));
        synchronized (pages) {
            if (metadata.get(key) == expected) {
                var concurrent = pages.get(key);
                if (concurrent != null && concurrent.metadata() == expected) return concurrent;
                remember(key, loaded);
            }
        }
        return loaded;
    }

    private static RegionPage page(RegionKey key, Metadata metadata, Map<Integer, MapAtlas.Tile> tiles) {
        var captured = Map.copyOf(tiles);
        return new RegionPage(metadata, captured, new MapAtlas.Snapshot(() -> {
            var wire = captured.values().stream().map(MapAtlas::wire).sorted(WIRE_ORDER).toList();
            return new MapAtlas.Frame(1, List.of(new MapAtlas.Dimension(key.dimension(), wire)));
        }));
    }

    private void remember(RegionKey key, RegionPage page) {
        pages.put(key, page);
        if (pages.size() > MAX_PAGES) pages.pollFirstEntry();
    }

    private Map<Integer, MapAtlas.Tile> read(RegionKey key) throws IOException {
        var tiles = new HashMap<Integer, MapAtlas.Tile>();
        try (var input = open(file(key))) {
            var current = readHeader(input);
            if (!current.key().equals(key)) throw new IOException("Incorrect region address");
            for (int index = 0; index < current.count(); index++) {
                int slot = input.readUnsignedShort();
                if (!current.occupied().get(slot) || tiles.containsKey(slot)) {
                    throw new IOException("Invalid or duplicate region tile");
                }
                tiles.put(slot, readTile(input, key.x() + slot % SIZE, key.z() + slot / SIZE));
            }
            if (input.read() != -1) throw new IOException("Unexpected atlas region data");
        }
        return tiles;
    }

    private void write(RegionKey key, List<ChunkKey> chunks) throws IOException {
        var tiles = new HashMap<>(page(key).tiles());
        boolean changed = false;
        for (var chunk : chunks) {
            int local = key.local(chunk.x(), chunk.z());
            var newest = pending.get(chunk);
            var prior = newest == null ? tiles.remove(local) : tiles.put(local, newest);
            changed |= !sameTile(prior, newest);
        }
        if (!changed) return;
        Path target = file(key);
        if (tiles.isEmpty()) {
            Files.deleteIfExists(target);
            synchronized (pages) {
                metadata.remove(key);
                pages.remove(key);
            }
        } else {
            var region = summarize(key, tiles);
            Files.createDirectories(directory);
            Path temporary = Files.createTempFile(directory, "atlas-", ".tmp");
            try {
                try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                    writeHeader(out, region);
                    for (var entry : tiles.entrySet()) {
                        out.writeShort(entry.getKey());
                        writeTile(out, entry.getValue());
                    }
                }
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            synchronized (pages) {
                metadata.put(key, region);
                remember(key, page(key, region, tiles));
            }
        }
        revisions.merge(key.dimension(), 1L, Long::sum);
    }

    private static boolean sameTile(MapAtlas.Tile left, MapAtlas.Tile right) {
        if (left == null || right == null) return left == right;
        return Arrays.equals(left.rgb(), right.rgb()) && Arrays.equals(left.height(), right.height());
    }

    private static Metadata summarize(RegionKey key, Map<Integer, MapAtlas.Tile> tiles) {
        var mask = new BitSet(COORDINATES);
        var summary = new TerrainSummary();
        for (var entry : tiles.entrySet()) {
            int slot = entry.getKey();
            mask.set(slot);
            int width = SIZE / GRID;
            int cell = (slot % SIZE / width) + (slot / SIZE / width) * GRID;
            byte[] colors = entry.getValue().rgb();
            byte[] heights = entry.getValue().height();
            for (int i = 0; i < CELLS; i++) summary.add(cell, colors, heights, i);
        }
        return metadata(key, mask, summary.tile(key));
    }

    private static Metadata metadata(RegionKey key, BitSet occupied, MapAtlas.Tile preview) {
        int minX = SIZE, minZ = SIZE, maxX = -1, maxZ = -1;
        for (int slot = occupied.nextSetBit(0); slot >= 0; slot = occupied.nextSetBit(slot + 1)) {
            int x = slot % SIZE;
            int z = slot / SIZE;
            minX = Math.min(minX, x);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxZ = Math.max(maxZ, z);
        }
        return new Metadata(key, occupied, key.x() + minX, key.z() + minZ, key.x() + maxX, key.z() + maxZ, preview);
    }

    private static DataInputStream open(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_FILE_BYTES) {
            throw new IOException("Invalid atlas region file");
        }
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)));
    }

    private static long encodedBytes(Metadata region) {
        int header = Integer.BYTES * 3 + Short.BYTES + region.key().dimension().length()
                + MASK_BYTES + COLOR_BYTES + HEIGHT_BYTES;
        return header + (long) region.count() * (Short.BYTES + COLOR_BYTES + HEIGHT_BYTES);
    }

    private static Metadata readHeader(DataInputStream input) throws IOException {
        if (input.readInt() != MAGIC) throw new IOException("Unrecognized atlas region");
        var key = new RegionKey(input.readUTF(), input.readInt(), input.readInt());
        if (!key.valid()) throw new IOException("Invalid atlas region address");
        byte[] bits = new byte[MASK_BYTES];
        input.readFully(bits);
        var occupied = BitSet.valueOf(bits);
        if (occupied.isEmpty()) throw new IOException("Empty atlas region");
        return metadata(key, occupied, readTile(input, key.x(), key.z()));
    }

    private static void writeHeader(DataOutputStream out, Metadata region) throws IOException {
        out.writeInt(MAGIC);
        out.writeUTF(region.key().dimension());
        out.writeInt(region.key().x());
        out.writeInt(region.key().z());
        out.write(Arrays.copyOf(region.occupied().toByteArray(), MASK_BYTES));
        writeTile(out, region.preview());
    }

    private static MapAtlas.Tile readTile(DataInputStream input, int x, int z) throws IOException {
        byte[] colors = new byte[COLOR_BYTES];
        byte[] heights = new byte[HEIGHT_BYTES];
        input.readFully(colors);
        input.readFully(heights);
        return new MapAtlas.Tile(x, z, colors, heights);
    }

    private static void writeTile(DataOutputStream out, MapAtlas.Tile tile) throws IOException {
        out.write(tile.rgb());
        out.write(tile.height());
    }

    private Path file(RegionKey key) {
        String prefix = prefixes.computeIfAbsent(key.dimension(), MapAtlasRegions::dimensionPrefix);
        return directory.resolve(prefix + "." + key.x() + "." + key.z() + ".region");
    }

    private static String dimensionPrefix(String dimension) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(dimension.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime lacks SHA-256", impossible);
        }
    }

    private static int origin(int coordinate, int size) { return Math.floorDiv(coordinate, size) * size; }

    private record ChunkKey(String dimension, int x, int z) {}

    private record RegionKey(String dimension, int x, int z) {
        static RegionKey containing(String dimension, int x, int z) {
            return new RegionKey(dimension, origin(x, SIZE), origin(z, SIZE));
        }

        boolean valid() {
            return MapAtlas.validRegion(dimension, x, z);
        }

        int local(int chunkX, int chunkZ) { return (chunkX - x) + (chunkZ - z) * SIZE; }
    }

    private record Metadata(RegionKey key, BitSet occupied, int minX, int minZ, int maxX, int maxZ, MapAtlas.Tile preview) {
        int count() { return occupied.cardinality(); }
    }
    private record CachedIndex(long revision, MapAtlas.Snapshot snapshot) {}
    private record RegionPage(Metadata metadata, Map<Integer, MapAtlas.Tile> tiles, MapAtlas.Snapshot snapshot) {}
    private record Index(int schemaVersion, String dimension, int regionSize, int previewSize, int minX, int minZ,
            int maxX, int maxZ, long count, List<MapAtlas.WireTile> regions) {}

    private static final class TerrainSummary {
        private final long[] red = new long[CELLS], green = new long[CELLS], blue = new long[CELLS];
        private final long[] elevation = new long[CELLS], count = new long[CELLS];

        void add(int destination, byte[] colors, byte[] heights, int source) {
            short y = (short) (Byte.toUnsignedInt(heights[source * 2]) | heights[source * 2 + 1] << 8);
            if (y == NO_SURFACE) return;
            red[destination] += Byte.toUnsignedInt(colors[source * 3]);
            green[destination] += Byte.toUnsignedInt(colors[source * 3 + 1]);
            blue[destination] += Byte.toUnsignedInt(colors[source * 3 + 2]);
            elevation[destination] += y;
            count[destination]++;
        }

        MapAtlas.Tile tile(RegionKey key) {
            byte[] colors = new byte[COLOR_BYTES], heights = new byte[HEIGHT_BYTES];
            for (int i = 0; i < CELLS; i++) {
                short y = NO_SURFACE;
                if (count[i] > 0) {
                    colors[i * 3] = (byte) (red[i] / count[i]);
                    colors[i * 3 + 1] = (byte) (green[i] / count[i]);
                    colors[i * 3 + 2] = (byte) (blue[i] / count[i]);
                    y = (short) Math.round((double) elevation[i] / count[i]);
                }
                heights[i * 2] = (byte) y;
                heights[i * 2 + 1] = (byte) (y >> 8);
            }
            return new MapAtlas.Tile(key.x(), key.z(), colors, heights);
        }
    }
}
