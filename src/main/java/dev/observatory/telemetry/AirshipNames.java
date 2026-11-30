package dev.observatory.telemetry;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Observatory labels for stable airship IDs within one save. */
final class AirshipNames {
    private static final Logger LOGGER = LoggerFactory.getLogger(AirshipNames.class);
    private static final int MAX_NAMES = 1024;
    private static final int MAX_LENGTH = 48;
    private static final int MAX_FILE_BYTES = 512 * 1024;

    private final Path file;
    private final boolean writable;
    private volatile Map<UUID, String> names;
    private boolean closed;

    AirshipNames(Path worldDirectory) {
        file = worldDirectory.resolve("observatory-map/airship-names-v1.json");
        Map<UUID, String> loaded = Map.of();
        boolean canWrite = false;
        try {
            loaded = read();
            canWrite = true;
        } catch (IOException | SecurityException failure) {
            LOGGER.warn("Unable to load Observatory airship names at {}: {}", file, failure.getMessage());
        }
        names = loaded;
        writable = canWrite;
    }

    Map<UUID, String> snapshot() { return names; }

    static String normalize(String name) {
        if (name == null || name.codePoints().anyMatch(AirshipNames::invalidCharacter)) {
            throw new IllegalArgumentException("Airship names must be a single line without control characters");
        }
        String trimmed = name.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_LENGTH) {
            throw new IllegalArgumentException("Airship names can contain at most 48 characters");
        }
        return trimmed;
    }

    private static boolean invalidCharacter(int codePoint) {
        return Character.isISOControl(codePoint) || codePoint == 0x2028 || codePoint == 0x2029
                || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE);
    }

    /** Writes first, then publishes an immutable replacement to capture and HTTP threads. */
    synchronized void update(UUID id, String normalized) throws IOException {
        if (closed) throw new IllegalStateException("Airship names are shutting down");
        if (!writable) throw new IOException("Saved airship names could not be loaded");
        String previous = names.get(id);
        if (normalized.equals(previous) || (normalized.isEmpty() && previous == null)) return;

        var next = new LinkedHashMap<>(names);
        if (normalized.isEmpty()) {
            next.remove(id);
        } else {
            if (previous == null && next.size() >= MAX_NAMES) {
                throw new IllegalStateException("The saved airship name limit has been reached");
            }
            next.put(id, normalized);
        }
        write(next);
        names = Map.copyOf(next);
    }

    synchronized void close() { closed = true; }

    private Map<UUID, String> read() throws IOException {
        byte[] bytes;
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES) {
                throw new IOException("Invalid airship name file");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            }
        } catch (NoSuchFileException absent) {
            return Map.of();
        }
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Airship name file exceeds the size limit");
        try {
            var document = JsonParser.parseString(StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes)).toString()).getAsJsonObject();
            var version = document.getAsJsonPrimitive("schemaVersion");
            var saved = document.getAsJsonObject("names");
            if (version == null || !version.isNumber() || !version.getAsString().equals("1")
                    || saved == null || saved.size() > MAX_NAMES) throw new IOException("Invalid airship name file");

            var result = new LinkedHashMap<UUID, String>();
            for (var entry : saved.entrySet()) {
                UUID id = UUID.fromString(entry.getKey());
                var value = entry.getValue().getAsJsonPrimitive();
                if (!id.toString().equals(entry.getKey()) || !value.isString()) throw new IOException("Invalid airship name");
                String name = normalize(value.getAsString());
                if (name.isEmpty()) throw new IOException("Invalid airship name");
                result.put(id, name);
            }
            return Map.copyOf(result);
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ClassCastException malformed) {
            throw new IOException("Invalid airship name file", malformed);
        }
    }

    private void write(Map<UUID, String> next) throws IOException {
        var document = new JsonObject();
        document.addProperty("schemaVersion", 1);
        var aliases = new JsonObject();
        next.forEach((id, name) -> aliases.addProperty(id.toString(), name));
        document.add("names", aliases);
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "airship-names-", ".tmp");
        try {
            Files.writeString(temporary, document.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
