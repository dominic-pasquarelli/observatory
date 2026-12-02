package dev.observatory.navigation;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.Route;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Save-local approach library. Readers see the last complete successful write. */
public final class ApproachStore implements AutoCloseable {
    public static final int MAX_ROUTES = 128;
    private static final Logger LOGGER = LoggerFactory.getLogger(ApproachStore.class);
    private static final Gson JSON = new Gson();
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> GATE_FIELDS = Set.of("name", "x", "y", "z", "headingDegrees",
            "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees", "maxSpeed");

    private final Path file;
    private final boolean writable;
    private volatile State state;
    private boolean closed;

    public ApproachStore(Path worldDirectory) {
        file = worldDirectory.resolve("observatory-map/approaches-v1.json");
        State loaded = new State(0, Map.of());
        boolean canWrite = false;
        try {
            loaded = read();
            canWrite = true;
        } catch (IOException | SecurityException failure) {
            LOGGER.warn("Unable to load Observatory approaches at {}: {}", file, failure.getMessage());
        }
        state = loaded;
        writable = canWrite;
    }

    public List<Route> list(String dimension) {
        if (dimension != null) ApproachNavigation.requireDimension(dimension);
        return state.routes().values().stream()
                .filter(route -> dimension == null || dimension.equals(route.dimension()))
                .sorted(Comparator.comparing(Route::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Route::id)).toList();
    }

    public Optional<Route> get(String id) {
        return Optional.ofNullable(state.routes().get(ApproachNavigation.requireId(id)));
    }

    /**
     * Stores a route and assigns its revision. Pass zero to require a new ID, the current revision to
     * edit a known route, or null to allow either. Repeating the identical write preserves its revision.
     */
    public synchronized Route put(String id, String name, String dimension, List<Gate> gates, Long expectedRevision)
            throws IOException {
        ensureWritable();
        ApproachNavigation.requireId(id);
        Route previous = state.routes().get(id);
        checkRevision(previous, expectedRevision);
        if (previous == null && state.routes().size() >= MAX_ROUTES) {
            throw new LimitReached("The saved approach limit has been reached");
        }

        long revision = previous == null ? nextRevision() : previous.revision();
        var route = new Route(id, name, dimension, revision, gates);
        if (route.equals(previous)) return previous;
        if (previous != null) route = new Route(id, route.name(), route.dimension(), nextRevision(), route.gates());
        var routes = new LinkedHashMap<>(state.routes());
        routes.put(id, route);
        persist(new State(route.revision(), Map.copyOf(routes)));
        return route;
    }

    public synchronized boolean delete(String id, Long expectedRevision) throws IOException {
        ensureWritable();
        ApproachNavigation.requireId(id);
        Route previous = state.routes().get(id);
        checkRevision(previous, expectedRevision);
        if (previous == null) return false;
        var routes = new LinkedHashMap<>(state.routes());
        routes.remove(id);
        persist(new State(state.lastRevision(), Map.copyOf(routes)));
        return true;
    }

    @Override
    public synchronized void close() { closed = true; }

    /** Decodes the documented gate fields without coercing strings or missing values into numbers. */
    public static Gate decodeGate(JsonObject value) {
        Objects.requireNonNull(value, "gate");
        for (String field : value.keySet()) {
            if (!GATE_FIELDS.contains(field)) throw new IllegalArgumentException("Unknown gate field " + field);
        }
        JsonElement limit = value.get("maxSpeed");
        return new Gate(string(value, "name"), number(value, "x"), number(value, "y"), number(value, "z"),
                number(value, "headingDegrees"), number(value, "horizontalTolerance"), number(value, "verticalTolerance"),
                number(value, "headingToleranceDegrees"), limit == null || limit.isJsonNull() ? null : number(value, "maxSpeed"));
    }

    private void ensureWritable() throws IOException {
        if (closed) throw new IllegalStateException("Approaches are shutting down");
        if (!writable) throw new IOException("Saved approaches could not be loaded");
    }

    private long nextRevision() {
        if (state.lastRevision() >= ApproachNavigation.MAX_REVISION) {
            throw new LimitReached("The saved approach revision limit has been reached");
        }
        return state.lastRevision() + 1;
    }

    private static void checkRevision(Route route, Long expected) {
        if (expected == null) return;
        if (expected < 0 || expected > ApproachNavigation.MAX_REVISION) {
            throw new IllegalArgumentException("Invalid expected approach revision");
        }
        long actual = route == null ? 0 : route.revision();
        if (expected != actual) throw new RevisionConflict(actual);
    }

    private State read() throws IOException {
        byte[] bytes;
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES) {
                throw new IOException("Invalid approach file");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            }
        } catch (NoSuchFileException absent) {
            return new State(0, Map.of());
        }
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Approach file exceeds the size limit");

        try {
            var document = JsonParser.parseString(StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes)).toString()).getAsJsonObject();
            long version = integer(document, "schemaVersion");
            long lastRevision = integer(document, "lastRevision");
            var entries = document.getAsJsonArray("approaches");
            if (version != ApproachNavigation.SCHEMA_VERSION || lastRevision < 0
                    || lastRevision > ApproachNavigation.MAX_REVISION || entries == null || entries.size() > MAX_ROUTES) {
                throw new IOException("Invalid approach file header");
            }
            var routes = new LinkedHashMap<String, Route>();
            for (var entry : entries) {
                var saved = entry.getAsJsonObject();
                var encodedGates = saved.getAsJsonArray("gates");
                if (encodedGates == null || encodedGates.size() > ApproachNavigation.MAX_GATES) {
                    throw new IOException("Invalid saved gates");
                }
                var gates = new ArrayList<Gate>(encodedGates.size());
                for (var encoded : encodedGates) gates.add(decodeGate(encoded.getAsJsonObject()));
                var route = new Route(string(saved, "id"), string(saved, "name"), string(saved, "dimension"),
                        integer(saved, "revision"), gates);
                if (route.revision() > lastRevision || routes.putIfAbsent(route.id(), route) != null) {
                    throw new IOException("Invalid saved route revision or duplicate ID");
                }
            }
            return new State(lastRevision, Map.copyOf(routes));
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ClassCastException
                | ArithmeticException malformed) {
            throw new IOException("Invalid approach file", malformed);
        }
    }

    private void persist(State next) throws IOException {
        var document = new Document(ApproachNavigation.SCHEMA_VERSION, next.lastRevision(),
                List.copyOf(next.routes().values()));
        byte[] encoded = JSON.toJson(document).getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_FILE_BYTES) throw new IOException("Approach file exceeds the size limit");
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "approaches-", ".tmp");
        try {
            Files.write(temporary, encoded);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        state = next;
    }

    private static String string(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return value.getAsString();
    }

    private static double number(JsonObject document, String field) {
        return numericField(document, field).getAsDouble();
    }

    private static long integer(JsonObject document, String field) {
        return numericField(document, field).getAsBigDecimal().longValueExact();
    }

    private static JsonElement numericField(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return value;
    }

    public static final class RevisionConflict extends IllegalStateException {
        private final long currentRevision;

        RevisionConflict(long currentRevision) {
            super("The approach changed after it was opened");
            this.currentRevision = currentRevision;
        }

        /** Zero means the requested route does not exist. */
        public long currentRevision() { return currentRevision; }
    }

    public static final class LimitReached extends IllegalStateException {
        LimitReached(String message) { super(message); }
    }

    private record State(long lastRevision, Map<String, Route> routes) {}
    private record Document(int schemaVersion, long lastRevision, List<Route> approaches) {}
}
