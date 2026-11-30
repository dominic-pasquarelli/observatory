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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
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
    private static final int MAX_TILES = 16_384;
    private static final int MAX_PENDING = 512;
    private static final int CHECKPOINT_MILLIS = 250;
    private static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final int MAX_TILE_BYTES = 256 * 1024;
    private static final int MAX_CHUNK_COORDINATE = 1_875_000;
    private static final int CELLS = 16 * 16;
    private static final int MAX_RELIEF_BYTES = CELLS * (3 + 32 * 3);
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private static final Pattern FILE_NAME = Pattern.compile("[0-9a-f]{64}\\.-?\\d{1,7}\\.-?\\d{1,7}\\.tile");
    private static final Comparator<Existing> SAVE_ORDER = Comparator.comparing(Existing::modified)
            .thenComparing(Existing::name);
    private static final ConcurrentHashMap<Path, FileGate> FILE_GATES = new ConcurrentHashMap<>();

    private final Path directory;
    private final int maxTiles;
    private final Object lease = new Object();
    private final FileGate gate;
    private final ScheduledThreadPoolExecutor worker;
    private final LinkedHashMap<Key, MapTerrain.Tile> pending = new LinkedHashMap<>();
    private Map<Key, MapTerrain.Tile> writing = Map.of();
    // The worker owns writes and eviction. Readers hold this monitor only for a membership lookup.
    private final LinkedHashMap<String, Entry> stored = new LinkedHashMap<>();
    private volatile Prefix priorPrefix;
    private volatile boolean ready;
    private volatile long revision;
    private boolean closed;
    private long storedBytes;

    MapDetailStore(Path worldDirectory) { this(worldDirectory, MAX_TILES); }

    MapDetailStore(Path worldDirectory, int maxTiles) {
        if (maxTiles < 1 || maxTiles > MAX_TILES) throw new IllegalArgumentException("Invalid detail cache limit");
        this.maxTiles = maxTiles;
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
        if (!key.valid()) return;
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
        if (!key.valid()) return false;
        synchronized (pending) {
            if (pending.containsKey(key) || writing.containsKey(key)) return true;
        }
        String name = name(key);
        synchronized (stored) { return stored.containsKey(name); }
    }

    boolean ready() { return ready; }

    long revision() { return revision; }

    int count() {
        synchronized (stored) { return stored.size(); }
    }

    List<int[]> coordinates(String dimension) {
        String prefix = dimensionPrefix(dimension) + ".";
        var coordinates = new ArrayList<int[]>();
        synchronized (stored) {
            for (String name : stored.keySet()) {
                if (!name.startsWith(prefix)) continue;
                int separator = name.indexOf('.', prefix.length());
                int end = name.lastIndexOf('.');
                coordinates.add(new int[]{Integer.parseInt(name, prefix.length(), separator, 10),
                        Integer.parseInt(name, separator + 1, end, 10)});
            }
        }
        return coordinates;
    }

    /** Called off the tick thread. A missing or unreadable tile leaves the coarse terrain usable. */
    Optional<MapTerrain.Tile> get(String dimension, int x, int z) {
        if (!ready) return Optional.empty();
        var key = new Key(dimension, x, z);
        if (!key.valid()) return Optional.empty();
        var name = name(key);
        synchronized (stored) {
            if (!stored.containsKey(name)) return Optional.empty();
        }
        try {
            return Optional.of(decode(key, readFile(directory.resolve(name))));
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
                    for (var info : newest.stream().sorted(SAVE_ORDER).toList()) {
                        stored.put(info.name(), new Entry(info.size(), null));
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
        if (!validTile(tile)) return;
        byte[] payload = encode(key, tile);
        if (payload.length > MAX_TILE_BYTES) return;
        String name = name(key);
        byte[] digest = digest(payload);
        Entry previous;
        synchronized (stored) { previous = stored.get(name); }
        Path target = directory.resolve(name);
        if (previous != null && previous.size() == payload.length) {
            boolean same = previous.digest() == null ? Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    && Arrays.equals(payload, readFile(target)) : Arrays.equals(previous.digest(), digest);
            if (same) {
                // Seed the digest after the first observation of a tile restored from disk.
                if (previous.digest() == null) {
                    synchronized (stored) { stored.put(name, new Entry(payload.length, digest)); }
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
                makeRoom(name, payload.length);
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
                synchronized (stored) {
                    Entry replaced = stored.remove(name);
                    if (replaced != null) storedBytes -= replaced.size();
                    stored.put(name, new Entry(payload.length, digest));
                    storedBytes += payload.length;
                    revision++;
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private void makeRoom(String replacement, long bytes) throws IOException {
        for (;;) {
            String discard;
            synchronized (stored) {
                Entry old = stored.get(replacement);
                int additional = replacement == null || old != null ? 0 : 1;
                long increase = bytes - (old == null ? 0 : old.size());
                if (stored.size() + additional <= maxTiles && storedBytes + increase <= MAX_BYTES) return;
                var iterator = stored.keySet().iterator();
                discard = iterator.next();
                if (discard.equals(replacement)) discard = iterator.next();
            }
            Files.deleteIfExists(directory.resolve(discard));
            synchronized (stored) {
                storedBytes -= stored.remove(discard).size();
                revision++;
            }
        }
    }

    private String name(Key key) {
        return dimensionPrefix(key.dimension()) + "." + key.x() + "." + key.z() + ".tile";
    }

    private String dimensionPrefix(String dimension) {
        Prefix prefix = priorPrefix;
        if (prefix == null || !prefix.dimension().equals(dimension)) {
            prefix = new Prefix(dimension, HexFormat.of().formatHex(digest(dimension.getBytes(StandardCharsets.UTF_8))));
            priorPrefix = prefix;
        }
        return prefix.hex();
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

    private record Key(String dimension, int x, int z) {
        boolean valid() {
            return dimension != null && dimension.length() <= 256 && DIMENSION.matcher(dimension).matches()
                    && Math.abs((long) x) <= MAX_CHUNK_COORDINATE && Math.abs((long) z) <= MAX_CHUNK_COORDINATE;
        }
    }

    private record Existing(String name, long size, FileTime modified) {}
    private record Entry(long size, byte[] digest) {}
    private record Prefix(String dimension, String hex) {}

    private static final class FileGate {
        volatile Object owner;
        int users;
    }
}
