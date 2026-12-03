package dev.observatory.navigation;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.MapMarkers.Draft;
import dev.observatory.api.MapMarkers.Marker;
import dev.observatory.api.MapMarkers.Snapshot;
import dev.observatory.api.MapMarkers.Stored;
import dev.observatory.api.ProcedureNavigation;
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
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns waypoint definitions for one save. Readers use immutable data and never query the world. Saved {@code manual}
 * waypoints are the fixes that procedures and approaches share.
 */
public final class MarkerStore implements FixSource, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(MarkerStore.class);
    private static final Gson GSON = new Gson();
    private static final int MAX_FILE_BYTES = 1024 * 1024;
    private static final long MAX_POSE_AGE_MS = 5000;
    private static final Set<String> DRAFT_FIELDS = Set.of("label", "category", "dimension", "x", "y", "z",
            "ttlSeconds", "airshipId", "offsetX", "offsetY", "offsetZ");
    private static final Set<String> SAVED_FIELDS = Set.of("id", "source", "label", "category", "dimension", "x", "y", "z");
    private static final Comparator<Stored> STORED_ORDER = Comparator.comparing(Stored::source).thenComparing(Stored::id);
    private static final Comparator<Marker> MARKER_ORDER = Comparator.comparing(Marker::source).thenComparing(Marker::id);

    private final Path file;
    private final boolean writable;
    private volatile Map<Identity, Stored> markers;
    private boolean closed;

    public MarkerStore(Path worldDirectory) {
        file = worldDirectory.resolve("observatory-map/markers-v1.json");
        Map<Identity, Stored> loaded = Map.of();
        boolean canWrite = false;
        try {
            loaded = read();
            canWrite = true;
        } catch (IOException | SecurityException failure) {
            LOGGER.warn("Unable to load Observatory waypoints at {}: {}", file, failure.getMessage());
        }
        markers = loaded;
        writable = canWrite;
    }

    /** The caller supplies the authenticated source. It is independent of the submitted draft. */
    public synchronized Stored put(String source, String id, Draft draft, long now) throws IOException {
        ensureOpen();
        Objects.requireNonNull(draft, "draft");
        var key = new Identity(MapMarkers.requireIdentifier(source), MapMarkers.requireIdentifier(id));
        Long expires = draft.ttlSeconds() == null ? null : now + 1000L * draft.ttlSeconds();
        var updated = store(key, draft, expires);
        var next = new HashMap<>(markers);
        next.values().removeIf(marker -> expired(marker, now));
        Stored previous = next.put(key, updated);
        if (updated.equals(previous)) return updated;
        checkCapacity(next, source);
        if (updated.expiresAt() == null || (previous != null && previous.expiresAt() == null)) persist(next);
        markers = Map.copyOf(next);
        return updated;
    }

    public synchronized boolean delete(String source, String id, long now) throws IOException {
        ensureOpen();
        var key = new Identity(MapMarkers.requireIdentifier(source), MapMarkers.requireIdentifier(id));
        Stored existing = markers.get(key);
        if (existing == null || expired(existing, now)) return false;
        var next = new HashMap<>(markers);
        next.remove(key);
        if (existing.expiresAt() == null) persist(next);
        markers = Map.copyOf(next);
        return true;
    }

    /** Returns the markers ready to render, excluding expired contacts and attachments without a recent pose. */
    public Snapshot snapshot(String dimension, AirshipTelemetry.Snapshot telemetry, long now) {
        MapMarkers.requireDimension(dimension);
        var craft = new HashMap<UUID, AirshipTelemetry.State>();
        if (telemetry != null && telemetry.sampledAt() >= now - MAX_POSE_AGE_MS
                && "available".equals(telemetry.availability())) {
            for (var state : telemetry.airships()) {
                if (dimension.equals(state.dimension())) craft.put(state.id(), state);
            }
        }
        var visible = new ArrayList<Marker>();
        for (var marker : markers.values()) {
            if (!dimension.equals(marker.dimension()) || expired(marker, now)) continue;
            if (marker.airshipId() == null) {
                visible.add(resolve(marker, marker.x(), marker.y(), marker.z()));
            } else {
                var position = resolveAttachment(marker, craft.get(marker.airshipId()));
                if (position != null) visible.add(resolve(marker, position.x, position.y, position.z));
            }
        }
        visible.sort(MARKER_ORDER);
        return new Snapshot(MapMarkers.SCHEMA_VERSION, dimension, visible);
    }

    @Override
    public Map<String, ProcedureNavigation.Fix> fixes() {
        var fixes = new HashMap<String, ProcedureNavigation.Fix>();
        for (Stored marker : markers.values()) {
            ProcedureNavigation.Fix.of(marker).ifPresent(fix -> fixes.put(fix.id(), fix));
        }
        return Map.copyOf(fixes);
    }

    @Override public synchronized void close() { closed = true; }

    /** Requires JSON numbers for coordinates and a JSON integer for TTL. */
    public static Draft parseDraft(JsonObject body) {
        if (!DRAFT_FIELDS.containsAll(body.keySet())) throw new IllegalArgumentException("Unknown marker field");
        String attached = string(body, "airshipId");
        UUID airshipId = null;
        if (attached != null) {
            airshipId = UUID.fromString(attached);
            if (!airshipId.toString().equals(attached)) throw new IllegalArgumentException("Invalid airship ID");
        }
        return new Draft(string(body, "label"), string(body, "category"), string(body, "dimension"),
                coordinate(body, "x"), coordinate(body, "y"), coordinate(body, "z"), integer(body, "ttlSeconds"), airshipId,
                coordinate(body, "offsetX"), coordinate(body, "offsetY"), coordinate(body, "offsetZ"));
    }

    private static Stored store(Identity key, Draft draft, Long expires) {
        return new Stored(key.id(), key.source(), draft.label(), draft.category(), draft.dimension(),
                draft.x(), draft.y(), draft.z(), expires, draft.airshipId(), draft.offsetX(), draft.offsetY(), draft.offsetZ());
    }

    private static Marker resolve(Stored marker, double x, double y, double z) {
        return new Marker(marker.id(), marker.source(), marker.label(), marker.category(), marker.dimension(), x, y, z,
                marker.expiresAt(), marker.airshipId(), marker.offsetX(), marker.offsetY(), marker.offsetZ());
    }

    private static Vector3d resolveAttachment(Stored marker, AirshipTelemetry.State craft) {
        if (craft == null) return null;
        AirshipTelemetry.Vector pivot = craft.position();
        var position = new Vector3d(marker.offsetX(), marker.offsetY(), marker.offsetZ());
        if (position.lengthSquared() == 0) return position.set(pivot.x(), pivot.y(), pivot.z());
        AirshipTelemetry.Orientation pose = craft.orientation();
        if (pose == null) return null;
        var rotation = new Quaterniond(pose.x(), pose.y(), pose.z(), pose.w());
        double magnitude = rotation.lengthSquared();
        if (!Double.isFinite(magnitude) || magnitude <= 0) return null;
        return rotation.normalize().transform(position).add(pivot.x(), pivot.y(), pivot.z());
    }

    private static boolean expired(Stored marker, long now) {
        return marker.expiresAt() != null && marker.expiresAt() <= now;
    }

    private static void checkCapacity(Map<Identity, Stored> next, String source) {
        int durable = 0;
        int temporaryForSource = 0;
        for (Stored marker : next.values()) {
            if (marker.expiresAt() == null) durable++;
            else if (marker.source().equals(source)) temporaryForSource++;
        }
        if (durable > MapMarkers.MAX_PERSISTENT || next.size() - durable > MapMarkers.MAX_TEMPORARY
                || temporaryForSource > MapMarkers.MAX_TEMPORARY_PER_SOURCE) {
            throw new IllegalStateException("Marker limit reached for this save or publisher");
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Map markers are shutting down");
    }

    private Map<Identity, Stored> read() throws IOException {
        byte[] bytes;
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES) throw new IOException("Invalid marker file");
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            }
        } catch (NoSuchFileException absent) {
            return Map.of();
        }
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Marker file exceeds the size limit");
        try {
            var document = JsonParser.parseString(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
                    .getAsJsonObject();
            var pins = document.getAsJsonArray("markers");
            if (!Integer.valueOf(MapMarkers.SCHEMA_VERSION).equals(integer(document, "schemaVersion"))
                    || pins == null || pins.size() > MapMarkers.MAX_PERSISTENT) throw new IOException("Invalid marker file");
            var result = new HashMap<Identity, Stored>();
            for (var element : pins) {
                var pin = element.getAsJsonObject();
                if (!SAVED_FIELDS.equals(pin.keySet())) throw new IOException("Invalid saved waypoint");
                var key = new Identity(MapMarkers.requireIdentifier(string(pin, "source")),
                        MapMarkers.requireIdentifier(string(pin, "id")));
                var draft = new Draft(string(pin, "label"), string(pin, "category"), string(pin, "dimension"),
                        coordinate(pin, "x"), coordinate(pin, "y"), coordinate(pin, "z"), null, null, null, null, null);
                if (result.putIfAbsent(key, store(key, draft, null)) != null) throw new IOException("Duplicate saved waypoint");
            }
            return Map.copyOf(result);
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ClassCastException malformed) {
            throw new IOException("Invalid marker file", malformed);
        }
    }

    private void persist(Map<Identity, Stored> next) throws IOException {
        if (!writable) throw new IOException("Saved waypoints could not be loaded");
        var document = new JsonObject();
        document.addProperty("schemaVersion", MapMarkers.SCHEMA_VERSION);
        document.add("markers", GSON.toJsonTree(next.values().stream().filter(marker -> marker.expiresAt() == null)
                .sorted(STORED_ORDER).toList()));
        byte[] content = document.toString().getBytes(StandardCharsets.UTF_8);
        if (content.length > MAX_FILE_BYTES) throw new IOException("Marker file exceeds the size limit");
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "markers-", ".tmp");
        try {
            Files.write(temporary, content);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String string(JsonObject object, String key) {
        JsonPrimitive value = primitive(object, key);
        if (value == null) return null;
        if (!value.isString()) throw new IllegalArgumentException(key + " must be a string");
        return value.getAsString();
    }

    private static Double coordinate(JsonObject object, String key) {
        JsonPrimitive value = primitive(object, key);
        if (value == null) return null;
        if (!value.isNumber()) throw new IllegalArgumentException(key + " must be a number");
        return value.getAsDouble();
    }

    private static Integer integer(JsonObject object, String key) {
        JsonPrimitive value = primitive(object, key);
        if (value == null) return null;
        if (value.isNumber()) {
            try {
                return value.getAsBigDecimal().intValueExact();
            } catch (ArithmeticException | NumberFormatException malformed) {
                // Invalid integer. Report the field name below.
            }
        }
        throw new IllegalArgumentException(key + " must be an integer");
    }

    private static JsonPrimitive primitive(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive()) throw new IllegalArgumentException(key + " must be a scalar");
        return value.getAsJsonPrimitive();
    }

    private record Identity(String source, String id) {}
}
