package dev.observatory.map;

import com.google.gson.Gson;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A durable overview built from surface observations of resident chunks. */
final class MapAtlas implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(MapAtlas.class);
    private static final Gson JSON = new Gson();
    private static final int FORMAT_VERSION = 1;
    private static final int MAGIC = 0x4f425341; // OBSA
    static final int REGION_SIZE = MapAtlasRegions.SIZE;
    private static final int MAX_CHUNKS = 8192;
    private static final int MAX_PENDING = 512;
    // Drain early instead of waiting for the next scheduled refresh. Default survey limits can exceed the
    // scheduled rate of 512 observations per 2 s.
    private static final int WAKE_PENDING = MAX_PENDING / 2;
    private static final int MAX_DIMENSION_LENGTH = 256;
    private static final int MAX_CHUNK_COORDINATE = 1_875_000;
    private static final int SIDE = MapTerrain.OVERVIEW_SIDE;
    private static final int INPUT_SIDE = 16;
    private static final int INPUT_COLOR_BYTES = INPUT_SIDE * INPUT_SIDE * 3;
    private static final int INPUT_HEIGHT_BYTES = INPUT_SIDE * INPUT_SIDE * 2;
    private static final int CELLS = SIDE * SIDE;
    private static final int COLOR_BYTES = CELLS * 3;
    private static final int HEIGHT_BYTES = CELLS * 2;
    private static final int NO_SURFACE = Short.MIN_VALUE;
    private static final long CHECKPOINT_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static final long MAX_FILE_BYTES = 12L + MAX_CHUNKS * (2 + MAX_DIMENSION_LENGTH + 8 + COLOR_BYTES + HEIGHT_BYTES);
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");
    private static final ConcurrentHashMap<Path, FileGate> FILE_GATES = new ConcurrentHashMap<>();

    private final Path file;
    private final MapAtlasRegions regions;
    private final int maxChunks;
    private final Object lease = new Object();
    private final FileGate gate;
    private final ArrayDeque<Observation> pending = new ArrayDeque<>(MAX_PENDING);
    private final Set<Key> archived = ConcurrentHashMap.newKeySet();
    private final Set<Key> queuedOverview = ConcurrentHashMap.newKeySet();
    private final Set<Key> queuedDetail = ConcurrentHashMap.newKeySet();
    private final ScheduledThreadPoolExecutor worker;
    // Access order drives eviction. Only the atlas worker reads or changes these entries.
    private final LinkedHashMap<Key, Tile> tiles = new LinkedHashMap<>(128, 0.75f, true);
    private final Set<Key> waitingForFirstObservation = new HashSet<>();
    private volatile Snapshot published;
    private boolean closed;
    private boolean drainQueued;
    private boolean dirty;
    private boolean unsavedRegions;
    private boolean markLegacyImported;
    private long lastCheckpoint = System.nanoTime();

    MapAtlas(Path worldDirectory) { this(worldDirectory, MAX_CHUNKS); }

    MapAtlas(Path worldDirectory, int maxChunks) {
        if (maxChunks < 1 || maxChunks > MAX_CHUNKS) throw new IllegalArgumentException("Invalid archive limit");
        this.maxChunks = maxChunks;
        file = worldDirectory.toAbsolutePath().normalize().resolve("observatory-map/atlas-v1.bin");
        regions = new MapAtlasRegions(file);
        gate = FILE_GATES.compute(file, (path, current) -> {
            var selected = current == null ? new FileGate() : current;
            selected.owner = lease;
            selected.users++;
            return selected;
        });
        worker = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("Observatory world atlas").factory()) {
            @Override
            protected void terminated() {
                FILE_GATES.computeIfPresent(file, (path, current) -> --current.users == 0 ? null : current);
            }
        };
        worker.execute(this::load);
        worker.scheduleWithFixedDelay(() -> refresh(false), 2, 2, TimeUnit.SECONDS);
    }

    /** Called on the owning tick thread. Disk IO and downsampling stay on the worker. */
    void observe(String dimension, MapTerrain.Tile raw) {
        enqueue(new DetailedObservation(new Key(dimension, raw.x(), raw.z()), raw.rgb(), raw.height()));
    }

    /** True when the chunk is archived or already waiting for the worker, so a survey can skip it. */
    boolean contains(String dimension, int x, int z) {
        var key = new Key(dimension, x, z);
        return archived.contains(key) || queuedDetail.contains(key) || queuedOverview.contains(key)
                || regions.contains(dimension, x, z);
    }

    /** Coarse observations fill unexplored cells. Live detail alone can replace a cached tile. */
    void observeOverview(String dimension, Tile tile) {
        var key = new Key(dimension, tile.x(), tile.z());
        enqueue(new OverviewObservation(key, tile));
    }

    private void enqueue(Observation observation) {
        synchronized (pending) {
            if (closed) return;
            if (observation instanceof OverviewObservation
                    && (contains(observation.key().dimension(), observation.key().x(), observation.key().z())
                            || !queuedOverview.add(observation.key()))) return;
            if (pending.size() == MAX_PENDING) {
                var discarded = pending.removeFirst();
                if (discarded instanceof OverviewObservation) queuedOverview.remove(discarded.key());
                else queuedDetail.remove(discarded.key());
            }
            if (observation instanceof DetailedObservation) queuedDetail.add(observation.key());
            pending.addLast(observation);
            if (pending.size() > WAKE_PENDING && !drainQueued) {
                drainQueued = true;
                worker.execute(this::drain);
            }
        }
    }

    Snapshot snapshot() { return published; }

    Snapshot index(String dimension) { return regions.index(dimension); }

    Snapshot region(String dimension, int x, int z) { return regions.region(dimension, x, z); }

    @Override
    public void close() {
        synchronized (pending) {
            if (closed) return;
            closed = true;
            worker.execute(() -> refresh(true));
            worker.shutdown();
        }
        try {
            if (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                LOGGER.warn("Observatory atlas checkpoint is still pending for {}", file);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void load() {
        try {
            synchronized (gate) {
                if (gate.owner == lease) {
                    regions.load();
                    if (Files.isRegularFile(file)) {
                        read();
                        waitingForFirstObservation.addAll(tiles.keySet());
                        if (regions.needsLegacyImport()) {
                            // Preserve the old atlas before its samples age out. A newer
                            // regional observation takes precedence over legacy samples.
                            for (var entry : tiles.entrySet()) {
                                var key = entry.getKey();
                                if (!regions.contains(key.dimension(), key.x(), key.z())) {
                                    regions.observe(key.dimension(), key.x(), key.z(), entry.getValue());
                                }
                            }
                            markLegacyImported = true;
                            checkpointRegions();
                        }
                    }
                }
            }
            archived.addAll(tiles.keySet());
        } catch (IOException | RuntimeException failure) {
            tiles.clear();
            LOGGER.warn("Ignoring an unreadable Observatory atlas at {}: {}", file, failure.toString());
        }
        regions.ready();
        publish();
    }

    private void read() throws IOException {
        if (Files.size(file) > MAX_FILE_BYTES) throw new IOException("Atlas exceeds its size limit");
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION) {
                throw new IOException("Unrecognized atlas format");
            }
            int count = input.readInt();
            if (count < 0 || count > MAX_CHUNKS) throw new IOException("Invalid atlas count");
            for (int index = 0; index < count; index++) {
                var key = new Key(input.readUTF(), input.readInt(), input.readInt());
                if (!key.valid() || tiles.containsKey(key)) throw new IOException("Invalid or duplicate atlas position");
                byte[] colors = new byte[COLOR_BYTES];
                byte[] heights = new byte[HEIGHT_BYTES];
                input.readFully(colors);
                input.readFully(heights);
                tiles.put(key, new Tile(key.x(), key.z(), colors, heights));
            }
            if (input.read() != -1) throw new IOException("Unexpected atlas data after last tile");
        }
        trim();
    }

    /** The scheduled pass: accept queued observations, then save changed regions. */
    private void refresh(boolean checkpoint) {
        drain();
        synchronized (gate) {
            if (gate.owner == lease) {
                if (unsavedRegions && !Files.isRegularFile(file)) markLegacyImported = true;
                checkpointRegions();
            }
        }
        unsavedRegions = false;
        if (dirty && (checkpoint || System.nanoTime() - lastCheckpoint >= CHECKPOINT_NANOS)) {
            lastCheckpoint = System.nanoTime();
            try {
                write();
                dirty = false;
            } catch (IOException | RuntimeException failure) {
                LOGGER.warn("Unable to save the Observatory atlas at {}: {}", file, failure.toString());
            }
        }
    }

    /** Accepts queued observations in memory. Region files wait for the scheduled refresh. */
    private void drain() {
        List<Observation> batch;
        synchronized (pending) {
            batch = new ArrayList<>(pending);
            pending.clear();
            drainQueued = false;
        }
        boolean changed = false;
        for (var observation : batch) {
            if (observation instanceof OverviewObservation overview) {
                changed |= acceptOverview(overview);
                queuedOverview.remove(overview.key());
            } else if (observation instanceof DetailedObservation detailed) {
                changed |= acceptDetail(detailed);
                queuedDetail.remove(detailed.key());
            }
        }
        if (changed) {
            dirty = true;
            unsavedRegions = true;
            publish();
        }
    }

    private void checkpointRegions() {
        if (!regions.checkpoint() || !markLegacyImported) return;
        try {
            regions.markLegacyImported();
            markLegacyImported = false;
        } catch (IOException failure) {
            LOGGER.warn("Unable to record completed Observatory atlas import at {}: {}", file, failure.toString());
        }
    }

    private boolean acceptOverview(OverviewObservation observation) {
        var key = observation.key();
        if (!key.valid() || tiles.containsKey(key) || regions.contains(key.dimension(), key.x(), key.z())) return false;
        var tile = observation.tile();
        if (tile.rgb.length != COLOR_BYTES || tile.height.length != HEIGHT_BYTES) return false;
        tiles.put(key, tile);
        archived.add(key);
        regions.observe(key.dimension(), key.x(), key.z(), tile);
        trim();
        return true;
    }

    private boolean acceptDetail(DetailedObservation observation) {
        var key = observation.key();
        if (!key.valid()) return false;
        String rgb = observation.rgb();
        String height = observation.height();
        if (rgb == null || rgb.length() != 4 * ((INPUT_COLOR_BYTES + 2) / 3)
                || height == null || height.length() != 4 * ((INPUT_HEIGHT_BYTES + 2) / 3)) return false;
        byte[] colors;
        byte[] heights;
        try {
            var decoder = Base64.getDecoder();
            colors = decoder.decode(rgb);
            heights = decoder.decode(height);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        if (colors.length != INPUT_COLOR_BYTES || heights.length != INPUT_HEIGHT_BYTES) return false;
        var tile = coarsen(key, colors, heights);
        boolean firstObservation = waitingForFirstObservation.remove(key);
        if (tile == null) {
            archived.remove(key);
            regions.observe(key.dimension(), key.x(), key.z(), null);
            return tiles.remove(key) != null;
        }
        var older = tiles.put(key, tile);
        archived.add(key);
        boolean changed = older == null || !Arrays.equals(tile.rgb, older.rgb) || !Arrays.equals(tile.height, older.height);
        if (changed || firstObservation) {
            regions.observe(key.dimension(), key.x(), key.z(), tile);
        }
        trim();
        return changed;
    }

    private void trim() {
        while (tiles.size() > maxChunks) archived.remove(tiles.pollFirstEntry().getKey());
    }

    private static Tile coarsen(Key key, byte[] rgb, byte[] height) {
        int step = INPUT_SIDE / SIDE;
        byte[] colors = new byte[COLOR_BYTES];
        byte[] heights = new byte[HEIGHT_BYTES];
        boolean visible = false;
        for (int row = 0; row < SIDE; row++) {
            for (int column = 0; column < SIDE; column++) {
                int red = 0, green = 0, blue = 0, elevation = 0, count = 0;
                for (int z = row * step; z < (row + 1) * step; z++) {
                    for (int x = column * step; x < (column + 1) * step; x++) {
                        int cell = z * INPUT_SIDE + x;
                        int y = Byte.toUnsignedInt(height[cell * 2]) | height[cell * 2 + 1] << 8;
                        if (y == NO_SURFACE) continue;
                        elevation += y;
                        red += Byte.toUnsignedInt(rgb[cell * 3]);
                        green += Byte.toUnsignedInt(rgb[cell * 3 + 1]);
                        blue += Byte.toUnsignedInt(rgb[cell * 3 + 2]);
                        count++;
                    }
                }
                int cell = row * SIDE + column;
                int y = NO_SURFACE;
                if (count > 0) {
                    visible = true;
                    y = Math.round((float) elevation / count);
                    colors[cell * 3] = (byte) (red / count);
                    colors[cell * 3 + 1] = (byte) (green / count);
                    colors[cell * 3 + 2] = (byte) (blue / count);
                }
                heights[cell * 2] = (byte) y;
                heights[cell * 2 + 1] = (byte) (y >>> 8);
            }
        }
        return visible ? new Tile(key.x(), key.z(), colors, heights) : null;
    }

    private void write() throws IOException {
        if (gate.owner != lease) return;
        Files.createDirectories(file.getParent());
        var temp = Files.createTempFile(file.getParent(), "atlas-", ".tmp");
        try {
            try (var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                output.writeInt(MAGIC);
                output.writeInt(FORMAT_VERSION);
                output.writeInt(tiles.size());
                for (var entry : tiles.entrySet()) {
                    var key = entry.getKey();
                    var tile = entry.getValue();
                    output.writeUTF(key.dimension());
                    output.writeInt(key.x());
                    output.writeInt(key.z());
                    output.write(tile.rgb);
                    output.write(tile.height);
                }
            }
            synchronized (gate) {
                // A later map session cannot load between this lease check and its replacement.
                if (gate.owner != lease) return;
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void publish() {
        // The legacy feed is retained for clients that still request it. The normal map
        // reads region pages, so don't convert the entire recent atlas to JSON on checkpoint.
        var captured = tiles.entrySet().stream().map(entry -> Map.entry(entry.getKey(), entry.getValue())).toList();
        published = new Snapshot(() -> frame(captured));
    }

    private static Frame frame(List<Map.Entry<Key, Tile>> captured) {
        var groups = new TreeMap<String, List<WireTile>>();
        for (var entry : captured) {
            groups.computeIfAbsent(entry.getKey().dimension(), ignored -> new ArrayList<>())
                    .add(wire(entry.getValue()));
        }
        var dimensions = new ArrayList<Dimension>();
        groups.forEach((id, group) -> {
            group.sort(Comparator.comparingInt(WireTile::x).thenComparingInt(WireTile::z));
            dimensions.add(new Dimension(id, group));
        });
        return new Frame(FORMAT_VERSION, dimensions);
    }

    static WireTile wire(Tile tile) {
        var encoder = Base64.getEncoder();
        return new WireTile(tile.x(), tile.z(), encoder.encodeToString(tile.rgb), encoder.encodeToString(tile.height));
    }

    static Snapshot encode(Object frame) {
        return new Snapshot(() -> frame);
    }

    static boolean validRegion(String dimension, int x, int z) {
        int edge = Math.floorDiv(-MAX_CHUNK_COORDINATE, REGION_SIZE) * REGION_SIZE;
        return validDimension(dimension) && x >= edge && z >= edge
                && x <= MAX_CHUNK_COORDINATE && z <= MAX_CHUNK_COORDINATE
                && x % REGION_SIZE == 0 && z % REGION_SIZE == 0;
    }

    private static boolean validDimension(String dimension) {
        return dimension != null && dimension.length() <= MAX_DIMENSION_LENGTH && DIMENSION.matcher(dimension).matches();
    }

    /** Encodes on the first request. Every overview route shares the same validator and compression rules. */
    static final class Snapshot {
        private final Supplier<HttpPayload> payload;

        Snapshot(byte[] json, String etag) {
            var fixed = HttpPayload.of(json.clone(), etag);
            payload = () -> fixed;
        }

        Snapshot(Supplier<?> frame) {
            payload = HttpPayload.lazy(() -> JSON.toJson(frame.get()).getBytes(StandardCharsets.UTF_8));
        }

        byte[] json() { return payload().bytes().clone(); }

        String etag() { return payload().etag(); }

        // HTTP treats the payload as read-only and can reuse its compressed representation.
        HttpPayload payload() { return payload.get(); }
    }

    private record Key(String dimension, int x, int z) {
        boolean valid() {
            return validDimension(dimension)
                    && x >= -MAX_CHUNK_COORDINATE && x <= MAX_CHUNK_COORDINATE
                    && z >= -MAX_CHUNK_COORDINATE && z <= MAX_CHUNK_COORDINATE;
        }
    }

    private sealed interface Observation permits DetailedObservation, OverviewObservation { Key key(); }
    private record DetailedObservation(Key key, String rgb, String height) implements Observation {}
    private record OverviewObservation(Key key, Tile tile) implements Observation {}
    record Tile(int x, int z, byte[] rgb, byte[] height) {
        Tile {
            rgb = rgb.clone();
            height = height.clone();
        }

        @Override public byte[] rgb() { return rgb.clone(); }
        @Override public byte[] height() { return height.clone(); }
    }
    record WireTile(int x, int z, String rgb, String height) {}
    record Dimension(String id, List<WireTile> tiles) {}
    record Frame(int schemaVersion, List<Dimension> dimensions) {}

    private static final class FileGate {
        // Ownership and user count change under the file-key map computation. Only the workers
        // take this gate's monitor, so a slow archive read or rename cannot stall a new map session.
        volatile Object owner;
        int users;
    }
}
