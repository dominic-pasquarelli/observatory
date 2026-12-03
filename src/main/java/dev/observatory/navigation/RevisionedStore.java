package dev.observatory.navigation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.observatory.api.ApproachNavigation;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A save-local collection of revisioned records kept in one size-limited JSON document. Each write replaces the file
 * atomically, and readers see the last complete successful write. One counter per document assigns revisions, so a
 * record that is deleted and recreated never reuses a revision. A file that cannot be read is left untouched and the
 * collection becomes read-only.
 */
public final class RevisionedStore<T> implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(RevisionedStore.class);

    /**
     * How one kind of record is saved. {@code noun} names a record in messages. {@code collection} is the document's
     * array key. When the current file is absent, the first legacy file that exists, newest first, is read once and
     * copied forward. Legacy files are never written.
     */
    public record Format<T>(String noun, String fileName, String collection, int schemaVersion, int maxEntries,
            int maxFileBytes, Function<T, String> id, ToLongFunction<T> revision, Function<JsonObject, T> decode,
            Comparator<T> order, List<Legacy> legacies) {
        public Format {
            Objects.requireNonNull(noun, "noun");
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(collection, "collection");
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(revision, "revision");
            Objects.requireNonNull(decode, "decode");
            Objects.requireNonNull(order, "order");
            legacies = List.copyOf(legacies);
        }
    }

    /** An earlier file name and schema whose records the current decoder still accepts. */
    public record Legacy(String fileName, int schemaVersion) {}

    private final Format<T> format;
    private final Path file;
    private final boolean writable;
    private volatile State<T> state;
    private boolean closed;

    public RevisionedStore(Path worldDirectory, Format<T> format) {
        this.format = Objects.requireNonNull(format, "format");
        Path directory = worldDirectory.resolve("observatory-map");
        file = directory.resolve(format.fileName());
        State<T> loaded = new State<>(0, Map.of());
        boolean canWrite = false;
        try {
            State<T> current = read(file, format.schemaVersion());
            for (Legacy legacy : format.legacies()) {
                if (current != null) break;
                // A damaged legacy file stops the search, so an older file never stands in for a newer one.
                current = read(directory.resolve(legacy.fileName()), legacy.schemaVersion());
                if (current != null) migrate(current);
            }
            if (current != null) loaded = current;
            canWrite = true;
        } catch (IOException | SecurityException failure) {
            LOGGER.warn("Unable to load Observatory {} records at {}: {}", format.noun(), file, failure.getMessage());
        }
        state = loaded;
        writable = canWrite;
    }

    /** Matching records ordered by the format's comparator. */
    public List<T> list(Predicate<? super T> filter) {
        return state.entries().values().stream().filter(filter).sorted(format.order()).toList();
    }

    public Optional<T> get(String id) { return Optional.ofNullable(state.entries().get(id)); }

    /** Every record by ID, as of the last complete write. The map is immutable. */
    public Map<String, T> entries() { return state.entries(); }

    /**
     * Stores the record built for a revision. Pass zero to require a new ID, the current revision to edit a known
     * record, or null to allow either. {@code check} sees the candidate before it is saved and may reject it by
     * throwing. Repeating an identical write keeps the record's revision and does not touch the file.
     */
    public synchronized T put(String id, LongFunction<T> build, Long expectedRevision, Consumer<? super T> check)
            throws IOException {
        ensureWritable();
        T previous = state.entries().get(id);
        checkRevision(previous, expectedRevision);
        if (previous == null && state.entries().size() >= format.maxEntries()) {
            throw new LimitReached("The saved " + format.noun() + " limit has been reached");
        }
        T candidate = build.apply(previous == null ? nextRevision() : format.revision().applyAsLong(previous));
        if (!id.equals(format.id().apply(candidate))) throw new IllegalArgumentException("Record ID mismatch");
        if (check != null) check.accept(candidate);
        if (candidate.equals(previous)) return previous;
        if (previous != null) candidate = build.apply(nextRevision());
        var entries = new LinkedHashMap<>(state.entries());
        entries.put(id, candidate);
        persist(new State<>(format.revision().applyAsLong(candidate), Map.copyOf(entries)));
        return candidate;
    }

    /** Removes a record at the expected revision. {@code check} may reject the removal by throwing. */
    public synchronized boolean delete(String id, Long expectedRevision, Consumer<? super T> check) throws IOException {
        ensureWritable();
        T previous = state.entries().get(id);
        checkRevision(previous, expectedRevision);
        if (previous == null) return false;
        if (check != null) check.accept(previous);
        var entries = new LinkedHashMap<>(state.entries());
        entries.remove(id);
        persist(new State<>(state.lastRevision(), Map.copyOf(entries)));
        return true;
    }

    @Override
    public synchronized void close() { closed = true; }

    private void ensureWritable() throws IOException {
        if (closed) throw new IllegalStateException("Saved " + format.noun() + " records are shutting down");
        if (!writable) throw new IOException("Saved " + format.noun() + " records could not be loaded");
    }

    private long nextRevision() {
        if (state.lastRevision() >= ApproachNavigation.MAX_REVISION) {
            throw new LimitReached("The saved " + format.noun() + " revision limit has been reached");
        }
        return state.lastRevision() + 1;
    }

    private void checkRevision(T record, Long expected) {
        if (expected == null) return;
        if (expected < 0 || expected > ApproachNavigation.MAX_REVISION) {
            throw new IllegalArgumentException("Invalid expected " + format.noun() + " revision");
        }
        long actual = record == null ? 0 : format.revision().applyAsLong(record);
        if (expected != actual) throw new RevisionConflict(format.noun(), actual);
    }

    /** Copies a legacy document forward. Failure leaves the legacy file in use until the next successful write. */
    private void migrate(State<T> legacy) {
        try {
            write(legacy);
            LOGGER.info("Copied Observatory {} records to {}", format.noun(), file);
        } catch (IOException | SecurityException failure) {
            LOGGER.warn("Unable to copy Observatory {} records to {}: {}", format.noun(), file, failure.getMessage());
        }
    }

    private State<T> read(Path source, int schemaVersion) throws IOException {
        byte[] bytes;
        try {
            var attributes = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > format.maxFileBytes()) {
                throw new IOException("Invalid " + format.noun() + " file");
            }
            try (var input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(format.maxFileBytes() + 1);
            }
        } catch (NoSuchFileException absent) {
            return null;
        }
        if (bytes.length > format.maxFileBytes()) throw new IOException(format.noun() + " file exceeds the size limit");

        try {
            var document = JsonParser.parseString(StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes)).toString()).getAsJsonObject();
            long version = NavigationJson.integer(document, "schemaVersion");
            long lastRevision = NavigationJson.integer(document, "lastRevision");
            JsonArray entries = document.getAsJsonArray(format.collection());
            if (version != schemaVersion || lastRevision < 0 || lastRevision > ApproachNavigation.MAX_REVISION
                    || entries == null || entries.size() > format.maxEntries()) {
                throw new IOException("Invalid " + format.noun() + " file header");
            }
            var records = new LinkedHashMap<String, T>();
            for (var entry : entries) {
                T record = format.decode().apply(entry.getAsJsonObject());
                if (format.revision().applyAsLong(record) > lastRevision
                        || records.putIfAbsent(format.id().apply(record), record) != null) {
                    throw new IOException("Invalid saved " + format.noun() + " revision or duplicate ID");
                }
            }
            return new State<>(lastRevision, Map.copyOf(records));
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ClassCastException
                | ArithmeticException | NullPointerException malformed) {
            throw new IOException("Invalid " + format.noun() + " file", malformed);
        }
    }

    private void persist(State<T> next) throws IOException {
        write(next);
        state = next;
    }

    private void write(State<T> next) throws IOException {
        var document = new JsonObject();
        document.addProperty("schemaVersion", format.schemaVersion());
        document.addProperty("lastRevision", next.lastRevision());
        var entries = new JsonArray();
        next.entries().values().stream().sorted(Comparator.comparing(format.id()))
                .forEach(record -> entries.add(NavigationJson.GSON.toJsonTree(record)));
        document.add(format.collection(), entries);
        byte[] encoded = document.toString().getBytes(StandardCharsets.UTF_8);
        if (encoded.length > format.maxFileBytes()) throw new IOException(format.noun() + " file exceeds the size limit");
        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, format.collection() + "-", ".tmp");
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
    }

    /** The edited or deleted record is no longer at the expected revision. */
    public static final class RevisionConflict extends IllegalStateException {
        private final String noun;
        private final long currentRevision;

        RevisionConflict(String noun, long currentRevision) {
            super("The " + noun + " changed after it was opened");
            this.noun = noun;
            this.currentRevision = currentRevision;
        }

        public String noun() { return noun; }

        /** Zero means the requested record does not exist. */
        public long currentRevision() { return currentRevision; }
    }

    public static final class LimitReached extends IllegalStateException {
        LimitReached(String message) { super(message); }
    }

    private record State<T>(long lastRevision, Map<String, T> entries) {}
}
