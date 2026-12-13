package dev.observatory.map;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The listener publishes a complete generation independently of its world and HTTP state. */
final class WebMapAssets {
    static final String STAGED_FILE = "browser.zip";
    private static final String SELECTION_FILE = "browser-selection-v1";
    private static final String MANIFEST = "browser.json";
    static final String PREFIX = "/map-assets/";
    private static final int MAX_ARCHIVE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ASSET_BYTES = 1024 * 1024;
    private static final int MAX_MANIFEST_BYTES = 4096;
    private static final int MAX_SELECTION_BYTES = 512;
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VERSION = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9.+_-]{0,63}");
    private static final List<String> NAMES = List.of("index.html", "app.css", "app.js", "protocol.js", "feed.js", "camera.js", "overlay.js", "panels.js",
            "navigation.js", "navigation-geometry.js", "navigation-draw.js", "approach-legs.js", "navigation-areas.js", "navigation-controls.js", "procedure-draw.js", "procedure-editor.js", "airfields-panel.js", "procedures.js",
            "trail-camera.js", "flight-instruments.js", "relief.js", "relief-mesh.js", "relief-jobs.js", "relief-worker.js",
            "overhead.js", "airship-top.js", "web-update.js", "terrain-schedule.js", "ship-controls.js", "panel-dom.js", "map-pick.js", "area-survey.js",
            "terrain-detail.js", "terrain-store.js", "chart-svg.js", "chart-viewer.js", "map-edit.js", "map-editor.js",
            "seed-tiles.js", "seed-palette.js", "seed-client.js", "seed-explorer.js", "seed-panel.js");
    private static final Set<String> ALLOWED = Set.copyOf(NAMES);
    private static final Logger LOGGER = LoggerFactory.getLogger(WebMapAssets.class);

    private final Path directory;
    private final Bundle builtIn;
    private volatile Selection selection;

    static WebMapAssets builtIn() throws IOException {
        String version = WebMapAssets.class.getPackage().getImplementationVersion();
        return new WebMapAssets(null, version == null ? "development" : version);
    }

    WebMapAssets(Path directory, String hostVersion) throws IOException {
        this.directory = directory;
        var files = new HashMap<String, byte[]>();
        for (String name : NAMES) {
            try (var input = WebMapAssets.class.getResourceAsStream("/observatory-map/" + name)) {
                if (input == null) throw new IOException("Missing built-in map resource " + name);
                byte[] body = input.readNBytes(MAX_ASSET_BYTES + 1);
                if (body.length == 0 || body.length > MAX_ASSET_BYTES) throw new IOException("Invalid built-in map resource " + name);
                files.put(name, body);
            }
        }
        this.builtIn = createBundle(hostVersion, "bundled", files);
        this.selection = loadSelection();
    }

    boolean canUpdate() { return directory != null; }

    Status status() {
        Selection current = selection;
        Stamp staged = null;
        if (directory != null) {
            try {
                staged = stamp(directory.resolve(STAGED_FILE));
            } catch (IOException ignored) {
                // An absent or unreadable staged bundle does not affect the installed one.
            }
        }
        return status(current, staged);
    }

    private static Status status(Selection current, Stamp staged) {
        Bundle active = current.active();
        return new Status(active.version(), active.id(), active.source(), staged != null && !staged.equals(current.consumed()),
                current.previous() != null);
    }

    synchronized Status update(boolean rollback) throws IOException {
        if (directory == null) throw new UpdateFailure(409, "Browser bundle updates are unavailable.");
        Selection current = selection;
        if (rollback) {
            if (current.previous() == null) throw new UpdateFailure(409, "No previous browser bundle is available.");
            saveSelection(new Selection(current.previous(), current.active(), current.consumed()));
            return status();
        }
        Path file = directory.resolve(STAGED_FILE);
        Stamp staged = stamp(file);
        if (staged == null || staged.equals(current.consumed())) throw new UpdateFailure(409, "No new browser bundle has been staged.");
        var loaded = readArchive(file);
        if (!staged.equals(stamp(file))) throw new UpdateFailure(409, "The staged bundle changed. Try applying it again.");
        Bundle next = loaded.bundle();
        if (next.id().equals(current.active().id())) {
            saveSelection(new Selection(current.active(), current.previous(), staged));
        } else {
            Path destination = bundlePath(next.id());
            boolean alreadyStored = storageId(current.previous()).equals(next.id());
            if (!alreadyStored) writeAtomic(destination, loaded.archive());
            try {
                saveSelection(new Selection(next, current.active(), staged));
            } catch (IOException failure) {
                if (!alreadyStored) deleteOldBundle(next);
                throw failure;
            }
            if (!alreadyStored) deleteOldBundle(current.previous());
        }
        return status();
    }

    private void deleteOldBundle(Bundle bundle) {
        if (bundle == null || bundle == builtIn) return;
        try {
            Files.deleteIfExists(bundlePath(bundle.id()));
        } catch (IOException ignored) {
            // An unused file must not roll back a committed selection.
        }
    }

    Asset resource(String path) {
        if (path == null) return null;
        Selection current = selection;
        if ("/".equals(path)) return current.active().index();
        if (!path.startsWith(PREFIX)) return path.length() > 1 ? builtIn.assets().get(path.substring(1)) : null;
        int split = path.indexOf('/', PREFIX.length());
        if (split != PREFIX.length() + 64) return null;
        String generation = path.substring(PREFIX.length(), split);
        String name = path.substring(split + 1);
        Bundle bundle = generation.equals(current.active().id()) ? current.active() : current.previous();
        if (bundle == null || !generation.equals(bundle.id())) bundle = builtIn;
        return generation.equals(bundle.id()) ? bundle.assets().get(name) : null;
    }

    private Selection loadSelection() {
        if (directory == null) return new Selection(builtIn, null, null);
        byte[] bytes;
        try {
            bytes = boundedRead(directory.resolve(SELECTION_FILE), MAX_SELECTION_BYTES);
        } catch (NoSuchFileException absent) {
            return new Selection(builtIn, null, null);
        } catch (IOException failure) {
            LOGGER.warn("Observatory browser selection could not be read. Using built-in assets.");
            return new Selection(builtIn, null, null);
        }
        try {
            String[] fields = decode(bytes).split("\n", -1);
            if (fields.length != 4 || !fields[0].equals("1") || fields[1].equals("-")) throw new IOException("Invalid selection");
            Bundle active = restore(fields[1]);
            Bundle previous = restore(fields[2]);
            Stamp consumed = Stamp.parse(fields[3]);
            if (active == null) return new Selection(previous == null ? builtIn : previous, null, consumed);
            return new Selection(active, previous != null && previous.id().equals(active.id()) ? null : previous, consumed);
        } catch (IOException | IllegalArgumentException failure) {
            LOGGER.warn("Observatory browser selection was invalid. Using built-in assets.");
            return new Selection(builtIn, null, null);
        }
    }

    private Bundle restore(String storageId) {
        if ("bundled".equals(storageId)) return builtIn;
        if ("-".equals(storageId)) return null;
        if (DIGEST.matcher(storageId).matches()) {
            try {
                Bundle loaded = readArchive(bundlePath(storageId)).bundle();
                if (storageId.equals(loaded.id())) return loaded;
            } catch (IOException ignored) {
                // A lost or incompatible generation should not prevent the map from opening.
            }
        }
        LOGGER.warn("An installed Observatory browser bundle could not be restored.");
        return null;
    }

    private Path bundlePath(String id) { return directory.resolve("bundle-" + id + ".zip"); }

    private String storageId(Bundle bundle) { return bundle == null ? "-" : bundle == builtIn ? "bundled" : bundle.id(); }

    private void saveSelection(Selection next) throws IOException {
        String stamp = next.consumed() == null ? "-" : next.consumed().toString();
        String value = String.join("\n", "1", storageId(next.active()), storageId(next.previous()), stamp);
        writeAtomic(directory.resolve(SELECTION_FILE), value.getBytes(StandardCharsets.UTF_8));
        selection = next;
    }

    private static void writeAtomic(Path destination, byte[] bytes) throws IOException {
        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(), ".browser-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Stamp stamp(Path file) throws IOException {
        try {
            var attr = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attr.isRegularFile()) return null;
            return new Stamp(attr.size(), attr.lastModifiedTime().toString());
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    private static byte[] boundedRead(Path path, int maximum) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new NoSuchFileException(path.toString());
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(maximum + 1);
            if (bytes.length == 0 || bytes.length > maximum) throw new UpdateFailure(422, "The browser bundle size is invalid.");
            return bytes;
        }
    }

    private static Archive readArchive(Path path) throws IOException {
        byte[] archive = boundedRead(path, MAX_ARCHIVE_BYTES);
        var files = new HashMap<String, byte[]>();
        int remaining = MAX_ARCHIVE_BYTES;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                boolean manifest = MANIFEST.equals(name);
                if (entry.isDirectory() || (!manifest && !ALLOWED.contains(name)) || files.containsKey(name)) {
                    throw new UpdateFailure(422, "The browser bundle contains an unexpected file.");
                }
                int maximum = Math.min(remaining, manifest ? MAX_MANIFEST_BYTES : MAX_ASSET_BYTES);
                byte[] body = zip.readNBytes(maximum + 1);
                if (body.length == 0 || body.length > maximum) throw new UpdateFailure(422, "The browser bundle size is invalid.");
                remaining -= body.length;
                files.put(name, body);
            }
            byte[] manifestBytes = files.remove(MANIFEST);
            if (manifestBytes == null || !files.keySet().equals(ALLOWED)) {
                throw new UpdateFailure(422, "The browser bundle is incomplete.");
            }
            Manifest manifest = readManifest(manifestBytes);
            for (String name : NAMES) {
                byte[] bytes = files.get(name);
                if (!manifest.files().get(name).equals(hash(bytes))) {
                    throw new UpdateFailure(422, "The browser bundle checksum did not match.");
                }
                decode(bytes);
            }
            return new Archive(createBundle(manifest.version(), "installed", files), archive);
        } catch (UpdateFailure invalid) {
            throw invalid;
        } catch (IOException | IllegalArgumentException | IllegalStateException invalid) {
            throw new UpdateFailure(422, "The browser bundle could not be read.");
        }
    }

    private static Manifest readManifest(byte[] body) throws IOException {
        String version = null;
        Map<String, String> files = null;
        var fields = new HashSet<String>();
        try (var input = new JsonReader(new StringReader(decode(body)))) {
            input.beginObject();
            while (input.hasNext()) {
                String field = input.nextName();
                if (!fields.add(field)) throw new IOException("Duplicate bundle field");
                switch (field) {
                    case "schemaVersion", "apiVersion" -> {
                        if (input.peek() != JsonToken.NUMBER || !"1".equals(input.nextString())) {
                            throw new UpdateFailure(422, "The browser bundle requires a different map host version.");
                        }
                    }
                    case "version" -> version = readString(input);
                    case "files" -> {
                        files = new HashMap<>();
                        input.beginObject();
                        while (input.hasNext()) {
                            String name = input.nextName();
                            String digest = readString(input);
                            if (!ALLOWED.contains(name) || !DIGEST.matcher(digest).matches() || files.put(name, digest) != null) {
                                throw new IOException("Invalid asset digest");
                            }
                        }
                        input.endObject();
                    }
                    default -> throw new IOException("Unexpected bundle field");
                }
            }
            input.endObject();
            if (input.peek() != JsonToken.END_DOCUMENT || fields.size() != 4 || version == null
                    || !VERSION.matcher(version).matches() || files == null || !files.keySet().equals(ALLOWED)) {
                throw new IOException("Incomplete browser manifest");
            }
        }
        return new Manifest(version, files);
    }

    private static String readString(JsonReader input) throws IOException {
        if (input.peek() != JsonToken.STRING) throw new IOException("Expected string");
        return input.nextString();
    }

    private static Bundle createBundle(String version, String source, Map<String, byte[]> files) throws IOException {
        MessageDigest identity = sha256();
        identity.update(version.getBytes(StandardCharsets.UTF_8));
        identity.update((byte) '\n');
        for (String name : NAMES) {
            identity.update(sha256().digest(files.get(name)));
        }
        String id = HexFormat.of().formatHex(identity.digest());
        String prefix = PREFIX + id + "/";
        String html = decode(files.get("index.html"));
        if (!html.contains("<head>") || !html.contains("href=\"/app.css\"") || !html.contains("src=\"/app.js\"")) {
            throw new UpdateFailure(422, "The browser bundle uses an unsupported entry point.");
        }
        // The entry point selects one immutable asset generation. Module imports are relative to it.
        html = html.replace("<head>", "<head>\n  <meta name=\"observatory-web-bundle\" content=\"" + id + "\">")
                .replace("href=\"/app.css\"", "href=\"" + prefix + "app.css\"")
                .replace("src=\"/app.js\"", "src=\"" + prefix + "app.js\"");
        var assets = new HashMap<String, Asset>();
        for (String name : NAMES) {
            if (name.equals("index.html")) continue;
            assets.put(name, new Asset(name.endsWith(".css") ? "text/css; charset=utf-8" : "text/javascript; charset=utf-8",
                    files.get(name)));
        }
        return new Bundle(version, id, source, new Asset("text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8)),
                Map.copyOf(assets));
    }

    private static String decode(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String hash(byte[] body) { return HexFormat.of().formatHex(sha256().digest(body)); }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    record Asset(String contentType, byte[] body) {}
    record Status(String version, String bundleId, String source, boolean staged, boolean rollbackAvailable) {}
    private record Bundle(String version, String id, String source, Asset index, Map<String, Asset> assets) {}
    private record Selection(Bundle active, Bundle previous, Stamp consumed) {}
    private record Archive(Bundle bundle, byte[] archive) {}
    private record Manifest(String version, Map<String, String> files) {}
    private record Stamp(long size, String modified) {
        @Override public String toString() { return size + " " + modified; }

        static Stamp parse(String saved) throws IOException {
            if ("-".equals(saved)) return null;
            int separator = saved.indexOf(' ');
            if (separator <= 0 || separator == saved.length() - 1) throw new IOException("Invalid stamp");
            return new Stamp(Long.parseLong(saved.substring(0, separator)), saved.substring(separator + 1));
        }
    }

    static final class UpdateFailure extends IOException {
        private final int status;

        UpdateFailure(int status, String message) {
            super(message);
            this.status = status;
        }

        int status() { return status; }
    }
}
