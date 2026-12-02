package dev.observatory.map;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Keeps recently observed terrain tiles independently of the world's coarse overview. */
final class MapDetailStore implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(MapDetailStore.class);
    private static final int MAGIC = 0x4f424431; // OBD1
    private static final int DEFAULT_TILES = 16_384;
    private static final int MAX_TILES = 32_768;
    private static final int MAX_PENDING = 512;
    private static final int CHECKPOINT_MILLIS = 250;
    private static final long DEFAULT_BYTES = 256L * 1024 * 1024;
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_HOT_TILES = 512;
    private static final long MAX_HOT_BYTES = 12L * 1024 * 1024;
    private static final int MAX_TILE_BYTES = 256 * 1024;
    private static final int MAX_CHUNK_COORDINATE = 1_875_000;
    private static final int CELLS = 16 * 16;
    private static final int MAX_RELIEF_BYTES = CELLS * (3 + 32 * 3);
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private static final Pattern FILE_NAME = Pattern.compile("[0-9a-f]{64}\\.-?\\d{1,7}\\.-?\\d{1,7}\\.tile");
    private static final Comparator<Existing> SAVE_ORDER = Comparator.comparing(Existing::modified)
            .thenComparing(Existing::name);
    private static final ConcurrentHashMap<Path, FileGate> FILE_GATES = new ConcurrentHashMap<>();
    private static final int MAX_PREFIXES = 64;

    private final Path directory;
    private final int maxTiles;
    private final long maxBytes;
    private final Object lease = new Object();
    private final FileGate gate;
    private final ScheduledThreadPoolExecutor worker;
    private final LinkedHashMap<Key, MapTerrain.Tile> pending = new LinkedHashMap<>();
    private Map<Key, MapTerrain.Tile> writing = Map.of();
    // The worker owns writes and disk eviction. These indexes share the stored monitor, never disk IO.
    private final LinkedHashMap<Position, Entry> stored = new LinkedHashMap<>();
    private final Map<Region, IndexState> regions = new HashMap<>();
    private final Map<String, IndexState> dimensions = new HashMap<>();
    private final LinkedHashMap<Position, HotTile> hot = new LinkedHashMap<>(64, .75f, true);
    // Mirrors the keys of stored, so the tick thread can check coverage without waiting for an index scan.
    private final Set<Position> storedPositions = ConcurrentHashMap.newKeySet();
    // Each valid dimension is matched and hashed once. Invalid names are never cached.
    private final ConcurrentHashMap<String, String> prefixes = new ConcurrentHashMap<>();
    private volatile boolean ready;
    private volatile long revision;
    private boolean closed;
    private long storedBytes;
    private long hotBytes;

    MapDetailStore(Path worldDirectory) { this(worldDirectory, DEFAULT_TILES, DEFAULT_BYTES); }

    MapDetailStore(Path worldDirectory, int maxTiles) {
        this(worldDirectory, maxTiles, DEFAULT_BYTES);
    }

    MapDetailStore(Path worldDirectory, int maxTiles, long maxBytes) {
        if (maxTiles < 1 || maxTiles > MAX_TILES) throw new IllegalArgumentException("Invalid detail cache limit");
        if (maxBytes < MAX_TILE_BYTES || maxBytes > MAX_BYTES) throw new IllegalArgumentException("Invalid detail cache byte limit");
        this.maxTiles = maxTiles;
        this.maxBytes = maxBytes;
        directory = worldDirectory.toAbsolutePath().normalize().resolve("observatory-map/detail-v1");
        gate = FILE_GATES.compute(directory, (path, current) -> {
            var selected = current == null ? new FileGate() : current;
            selected.owner = lease;
            selected.users++;
            return selected;
        });
        worker = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("Observatory terrain detail").factory()) {
            @Override
            protected void terminated() {
                FILE_GATES.computeIfPresent(directory, (path, current) -> --current.users == 0 ? null : current);
            }
        };
        worker.execute(this::loadIndex);
        worker.scheduleWithFixedDelay(this::checkpoint, CHECKPOINT_MILLIS, CHECKPOINT_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** Enqueues an immutable tile on the owning tick thread. */
    void observe(String dimension, MapTerrain.Tile tile) {
        var key = new Key(dimension, tile.x(), tile.z());
        if (!valid(key)) return;
        synchronized (pending) {
            if (closed) return;
            pending.remove(key);
            pending.put(key, tile);
            if (pending.size() > MAX_PENDING) pending.pollFirstEntry();
        }
    }

    /** Leaves room for live observations when the disk worker falls behind the terrain survey. */
    boolean canQueueSurvey() {
        synchronized (pending) { return ready && !closed && pending.size() < MAX_PENDING / 2; }
    }

    /** Checks the capture queue and saved index without reading a tile from disk. */
    boolean hasObservation(String dimension, int x, int z) {
        var key = new Key(dimension, x, z);
        if (!valid(key)) return false;
        synchronized (pending) {
            if (pending.containsKey(key) || writing.containsKey(key)) return true;
        }
        return storedPositions.contains(position(key));
    }

    boolean ready() { return ready; }

    long revision() { return revision; }

    long indexRevision(String dimension) {
        String prefix = prefix(dimension);
        if (prefix == null) return 0;
        synchronized (stored) { return stamp(dimensions.get(prefix)); }
    }

    /** A page only depends on its intersecting regions, even during captures elsewhere in the world. */
    long[] viewRevisions(MapDetail.Query query) {
        String prefix = prefix(query.dimension());
        int minX = query.x();
        int minZ = query.z();
        int maxX;
        int maxZ;
        if (query.size() == MapDetail.REGION_SIZE) {
            maxX = minX + MapDetail.REGION_SIZE - 1;
            maxZ = minZ + MapDetail.REGION_SIZE - 1;
        } else {
            minX -= MapDetail.RADIUS;
            minZ -= MapDetail.RADIUS;
            maxX = query.x() + MapDetail.RADIUS;
            maxZ = query.z() + MapDetail.RADIUS;
        }
        minX = regionCoordinate(minX);
        minZ = regionCoordinate(minZ);
        maxX = regionCoordinate(maxX);
        maxZ = regionCoordinate(maxZ);
        var revisions = new long[(maxX - minX + 1) * (maxZ - minZ + 1)];
        int i = 0;
        synchronized (stored) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    revisions[i++] = stamp(regions.get(new Region(prefix, x, z)));
                }
            }
        }
        return revisions;
    }

    int count() {
        synchronized (stored) { return stored.size(); }
    }

    List<int[]> coordinates(String dimension) {
        String prefix = prefix(dimension);
        var coordinates = new ArrayList<int[]>();
        if (prefix == null) return coordinates;
        synchronized (stored) {
            for (var position : stored.keySet()) {
                if (position.prefix().equals(prefix)) coordinates.add(new int[]{position.x(), position.z()});
            }
        }
        return coordinates;
    }

    /** Called off the tick thread. A missing or unreadable tile leaves the coarse terrain usable. */
    Optional<MapTerrain.Tile> get(String dimension, int x, int z) {
        if (!ready) return Optional.empty();
        var key = new Key(dimension, x, z);
        if (!valid(key)) return Optional.empty();
        var position = position(key);
        Entry entry;
        synchronized (stored) {
            entry = stored.get(position);
            if (entry == null) return Optional.empty();
            var cached = hot.get(position);
            if (cached != null) return Optional.of(cached.tile());
        }
        try {
            var tile = decode(key, readFile(file(position)));
            synchronized (stored) {
                if (stored.get(position) == entry) remember(position, tile);
            }
            return Optional.of(tile);
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    @Override
    public void close() {
        synchronized (pending) {
            if (closed) return;
            closed = true;
            worker.execute(this::checkpoint);
            worker.shutdown();
        }
        try {
            if (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                LOGGER.warn("Observatory terrain detail checkpoint is still pending for {}", directory);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void loadIndex() {
        try {
            synchronized (gate) {
                if (gate.owner != lease || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
                var newest = new PriorityQueue<>(SAVE_ORDER);
                try (var files = Files.newDirectoryStream(directory, "*.tile")) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        if (!FILE_NAME.matcher(name).matches()) continue;
                        var position = Position.parse(name);
                        if (!position.valid() || !position.fileName().equals(name)) continue;
                        var metadata = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!metadata.isRegularFile()) continue;
                        if (metadata.size() == 0 || metadata.size() > MAX_TILE_BYTES) {
                            Files.deleteIfExists(file);
                            continue;
                        }
                        newest.add(new Existing(name, metadata.size(), metadata.lastModifiedTime()));
                        if (newest.size() > maxTiles) Files.deleteIfExists(directory.resolve(newest.remove().name()));
                    }
                }
                synchronized (stored) {
                    long loadedRevision = ++revision;
                    for (var info : newest.stream().sorted(SAVE_ORDER).toList()) {
                        var position = Position.parse(info.name());
                        stored.put(position, new Entry(info.size(), null));
                        storedPositions.add(position);
                        track(regions, position.region(), 1, loadedRevision);
                        track(dimensions, position.prefix(), 1, loadedRevision);
                        storedBytes += info.size();
                    }
                }
                makeRoom(null, 0);
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Unable to load Observatory terrain detail at {}: {}", directory, failure.toString());
        } finally {
            ready = true;
        }
    }

    private void checkpoint() {
        LinkedHashMap<Key, MapTerrain.Tile> batch;
        synchronized (pending) {
            if (pending.isEmpty()) return;
            batch = new LinkedHashMap<>(pending);
            pending.clear();
            writing = batch;
        }
        try {
            for (var observation : batch.entrySet()) {
                if (gate.owner != lease) return;
                write(observation.getKey(), observation.getValue());
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Unable to save Observatory terrain detail at {}: {}", directory, failure.toString());
        } finally {
            synchronized (pending) { writing = Map.of(); }
        }
    }

    private void write(Key key, MapTerrain.Tile tile) throws IOException {
        var position = position(key);
        Entry previous;
        synchronized (stored) {
            previous = stored.get(position);
            var cached = hot.get(position);
            if (cached != null && cached.tile().equals(tile)) return;
        }
        if (!validTile(tile)) return;
        byte[] payload = encode(key, tile);
        if (payload.length > MAX_TILE_BYTES) return;
        byte[] digest = digest(payload);
        Path target = file(position);
        if (previous != null && previous.size() == payload.length) {
            boolean same = previous.digest() == null ? Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    && Arrays.equals(payload, readFile(target)) : Arrays.equals(previous.digest(), digest);
            if (same) {
                // Seed the digest after the first observation of a tile restored from disk.
                synchronized (stored) {
                    if (previous.digest() == null) stored.put(position, new Entry(payload.length, digest));
                    remember(position, tile);
                }
                return;
            }
        }
        synchronized (gate) {
            if (gate.owner != lease) return;
            Files.createDirectories(directory);
            Path temporary = Files.createTempFile(directory, "detail-", ".tmp");
            try {
                Files.write(temporary, payload);
                makeRoom(position, payload.length);
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                synchronized (stored) {
                    Entry replaced = stored.remove(position);
                    if (replaced != null) storedBytes -= replaced.size();
                    stored.put(position, new Entry(payload.length, digest));
                    storedPositions.add(position);
                    storedBytes += payload.length;
                    long changed = ++revision;
                    int added = replaced == null ? 1 : 0;
                    track(regions, position.region(), added, changed);
                    if (added != 0) track(dimensions, position.prefix(), added, changed);
                    remember(position, tile);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private void makeRoom(Position replacement, long bytes) throws IOException {
        for (;;) {
            Position discard;
            synchronized (stored) {
                Entry old = stored.get(replacement);
                int additional = replacement == null || old != null ? 0 : 1;
                long increase = bytes - (old == null ? 0 : old.size());
                if (stored.size() + additional <= maxTiles && storedBytes + increase <= maxBytes) return;
                var iterator = stored.keySet().iterator();
                discard = iterator.next();
                if (discard.equals(replacement)) discard = iterator.next();
            }
            Files.deleteIfExists(file(discard));
            synchronized (stored) {
                storedBytes -= stored.remove(discard).size();
                storedPositions.remove(discard);
                long changed = ++revision;
                track(regions, discard.region(), -1, changed);
                track(dimensions, discard.prefix(), -1, changed);
                forget(discard);
            }
        }
    }

    private void remember(Position position, MapTerrain.Tile tile) {
        var entry = new HotTile(tile, MapDetail.wireBytes(tile));
        forget(position);
        hot.put(position, entry);
        hotBytes += entry.bytes();
        while (hot.size() > MAX_HOT_TILES || hotBytes > MAX_HOT_BYTES) {
            hotBytes -= hot.pollFirstEntry().getValue().bytes();
        }
    }

    private void forget(Position position) {
        var entry = hot.remove(position);
        if (entry != null) hotBytes -= entry.bytes();
    }

    private static <K> void track(Map<K, IndexState> index, K key, int change, long revision) {
        var state = index.computeIfAbsent(key, ignored -> new IndexState());
        state.count += change;
        state.revision = revision;
        if (state.count == 0) index.remove(key);
    }

    private static long stamp(IndexState state) { return state == null ? 0 : state.revision; }

    private static int regionCoordinate(int coordinate) { return Math.floorDiv(coordinate, MapDetail.REGION_SIZE); }

    /** Only called for a key that passed {@link #valid(Key)}. */
    private Position position(Key key) { return new Position(prefix(key.dimension()), key.x(), key.z()); }

    private boolean valid(Key key) {
        return prefix(key.dimension()) != null
                && Math.abs((long) key.x()) <= MAX_CHUNK_COORDINATE && Math.abs((long) key.z()) <= MAX_CHUNK_COORDINATE;
    }

    private Path file(Position position) {
        return directory.resolve(position.fileName());
    }

    /** The file name prefix of a valid dimension, or null for an invalid one. */
    private String prefix(String dimension) {
        if (dimension == null) return null;
        String cached = prefixes.get(dimension);
        if (cached != null) return cached;
        if (dimension.length() > 256 || !DIMENSION.matcher(dimension).matches()) return null;
        String hex = HexFormat.of().formatHex(digest(dimension.getBytes(StandardCharsets.UTF_8)));
        if (prefixes.size() < MAX_PREFIXES) prefixes.putIfAbsent(dimension, hex);
        return hex;
    }

    private static byte[] readFile(Path file) throws IOException {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_TILE_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_TILE_BYTES) throw new IOException("Invalid terrain tile size");
            return bytes;
        }
    }

    private static byte[] encode(Key key, MapTerrain.Tile tile) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(MAGIC);
            out.writeUTF(key.dimension());
            out.writeInt(key.x());
            out.writeInt(key.z());
            out.writeUTF(tile.rgb());
            out.writeUTF(tile.height());
            writePalette(out, tile.palette());
            out.writeUTF(tile.materials());
            out.writeBoolean(tile.relief() != null);
            if (tile.relief() != null) {
                writePalette(out, tile.relief().palette());
                out.writeUTF(tile.relief().rgb());
                out.writeUTF(tile.relief().columns());
            }
        }
        return bytes.toByteArray();
    }

    private static MapTerrain.Tile decode(Key key, byte[] payload) throws IOException {
        try (var in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            if (in.readInt() != MAGIC || !in.readUTF().equals(key.dimension())
                    || in.readInt() != key.x() || in.readInt() != key.z()) throw new IOException("Invalid terrain tile identity");
            String rgb = in.readUTF();
            String height = in.readUTF();
            var palette = readPalette(in, CELLS + 1);
            String materials = in.readUTF();
            var relief = in.readBoolean() ? new MapTerrain.Relief(readPalette(in, 512), in.readUTF(), in.readUTF()) : null;
            var tile = new MapTerrain.Tile(key.x(), key.z(), rgb, height, palette, materials, relief);
            if (in.read() != -1 || !validTile(tile)) throw new IOException("Invalid terrain tile payload");
            return tile;
        }
    }

    private static void writePalette(DataOutputStream out, List<String> palette) throws IOException {
        out.writeShort(palette.size());
        for (String state : palette) out.writeUTF(state);
    }

    private static List<String> readPalette(DataInputStream in, int max) throws IOException {
        int count = in.readUnsignedShort();
        if (count < 1 || count > max) throw new IOException("Invalid terrain tile palette size");
        var palette = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) {
            String state = in.readUTF();
            if (state.length() > 512) throw new IOException("Invalid terrain tile material");
            palette.add(state);
        }
        return List.copyOf(palette);
    }

    private static boolean validTile(MapTerrain.Tile tile) {
        var relief = tile.relief();
        return validPalette(tile.palette(), CELLS + 1) && validData(tile.rgb(), CELLS * 3, CELLS * 3)
                && validData(tile.height(), CELLS * 2, CELLS * 2) && validData(tile.materials(), CELLS * 2, CELLS * 2)
                && (relief == null || validPalette(relief.palette(), 512)
                && validData(relief.rgb(), relief.palette().size() * 3, relief.palette().size() * 3)
                && validData(relief.columns(), CELLS * 3, MAX_RELIEF_BYTES));
    }

    private static boolean validPalette(List<String> palette, int max) {
        return palette != null && !palette.isEmpty() && palette.size() <= max && "".equals(palette.getFirst())
                && palette.stream().allMatch(state -> state != null && state.length() <= 512);
    }

    private static boolean validData(String data, int min, int max) {
        if (data == null || data.length() < 4 * ((min + 2) / 3) || data.length() > 4 * ((max + 2) / 3)) return false;
        try {
            int length = Base64.getDecoder().decode(data).length;
            return length >= min && length <= max;
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime lacks SHA-256", impossible);
        }
    }

    private record Key(String dimension, int x, int z) {}

    private record Existing(String name, long size, FileTime modified) {}
    private record Entry(long size, byte[] digest) {}
    private record Region(String prefix, int x, int z) {}
    private record HotTile(MapTerrain.Tile tile, long bytes) {}

    private record Position(String prefix, int x, int z) {
        static Position parse(String file) {
            int separator = file.indexOf('.', 65);
            int end = file.length() - ".tile".length();
            return new Position(file.substring(0, 64), Integer.parseInt(file, 65, separator, 10),
                    Integer.parseInt(file, separator + 1, end, 10));
        }

        boolean valid() {
            return Math.abs((long) x) <= MAX_CHUNK_COORDINATE && Math.abs((long) z) <= MAX_CHUNK_COORDINATE;
        }

        String fileName() { return prefix + "." + x + "." + z + ".tile"; }

        Region region() { return new Region(prefix, regionCoordinate(x), regionCoordinate(z)); }
    }

    private static final class IndexState {
        int count;
        long revision;
    }

    private static final class FileGate {
        volatile Object owner;
        int users;
    }
}
