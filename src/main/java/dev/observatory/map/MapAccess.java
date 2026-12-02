package dev.observatory.map;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/** Stores the public save identity separately from its installation-local map credentials. */
final class MapAccess {
    private static final String MARKER = "observatory-map/world-id-v1";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern ENABLED = Pattern.compile("enabled ([1-9][0-9]{0,4}) ([A-Za-z0-9_-]{43})(?: ([A-Za-z0-9_-]{43}))?\\n");
    private static final Pattern DISABLED = Pattern.compile("disabled (0|[1-9][0-9]{0,4})\\n");
    private static final int MARKER_BYTES = 37;
    private static final int MAX_STATE_BYTES = 128;

    private final Path worldDirectory;
    private final Path settingsDirectory;

    MapAccess(Path worldDirectory, Path settingsDirectory) {
        this.worldDirectory = worldDirectory;
        this.settingsDirectory = settingsDirectory;
    }

    /** A null state means the owner has never enabled or stopped the map here. */
    State load() throws IOException {
        Path world;
        try {
            world = worldDirectory.toRealPath();
        } catch (NoSuchFileException absent) {
            return null;
        }
        UUID identity = readIdentity(world.resolve(MARKER));
        if (identity == null) return null;
        String stored = readSmall(stateFile(world, identity), MAX_STATE_BYTES);
        if (stored == null) return null;
        var stopped = DISABLED.matcher(stored);
        if (stopped.matches()) {
            int port = Integer.parseInt(stopped.group(1));
            if (port <= 65535) return new State(false, port, null, null);
            throw new IOException("Invalid Observatory map access state");
        }

        var match = ENABLED.matcher(stored);
        if (!match.matches()) throw new IOException("Invalid Observatory map access state");
        int port = Integer.parseInt(match.group(1));
        String key = match.group(2);
        String manageKey = match.group(3);
        if (!validPort(port) || !validKey(key)) throw new IOException("Invalid Observatory map access state");
        if (manageKey != null && !validManagementKey(key, manageKey)) throw new IOException("Invalid Observatory map access state");
        return new State(true, port, key, manageKey);
    }

    State enable(int port, String key, String manageKey) throws IOException {
        if (!validPort(port) || !validKey(key) || !validManagementKey(key, manageKey)) {
            throw new IllegalArgumentException("Invalid Observatory map access");
        }
        writeState("enabled " + port + " " + key + " " + manageKey + "\n");
        return new State(true, port, key, manageKey);
    }

    void disable(int rememberedPort) throws IOException {
        if (rememberedPort < 0 || rememberedPort > 65535) throw new IllegalArgumentException("Invalid Observatory map port");
        writeState("disabled " + rememberedPort + "\n");
    }

    static boolean validKey(String key) {
        if (key == null || !KEY.matcher(key).matches()) return false;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getUrlDecoder().decode(key)).equals(key);
    }

    private static boolean validManagementKey(String key, String manageKey) {
        return validKey(manageKey) && !manageKey.equals(key);
    }

    private void writeState(String state) throws IOException {
        Path world = worldDirectory.toRealPath();
        writeAtomically(stateFile(world, identity(world)), state);
    }

    static UUID identity(Path world) throws IOException {
        Path marker = world.resolve(MARKER);
        UUID identity = readIdentity(marker);
        if (identity == null) {
            identity = UUID.randomUUID();
            writeAtomically(marker, identity + "\n");
        }
        return identity;
    }

    private Path stateFile(Path world, UUID identity) {
        byte[] name = (world + "\n" + identity).getBytes(StandardCharsets.UTF_8);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(name);
            return settingsDirectory.resolve(HexFormat.of().formatHex(hash) + ".access-v1");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static UUID readIdentity(Path marker) throws IOException {
        String stored = readSmall(marker, MARKER_BYTES);
        if (stored == null) return null;
        if (stored.length() == MARKER_BYTES && stored.endsWith("\n")) {
            String text = stored.substring(0, MARKER_BYTES - 1);
            try {
                UUID identity = UUID.fromString(text);
                if (identity.toString().equals(text)) return identity;
            } catch (IllegalArgumentException malformed) {
                // Treat an invalid identity as an unreadable state.
            }
        }
        throw new IOException("Invalid Observatory map world identity");
    }

    private static String readSmall(Path file, int limit) throws IOException {
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > limit) {
                throw new IOException("Invalid Observatory map access file");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException("Invalid Observatory map access file");
                return new String(bytes, StandardCharsets.US_ASCII);
            }
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    private static void writeAtomically(Path path, String content) throws IOException {
        Path directory = Files.createDirectories(path.getParent());
        FileAttribute<?>[] mode = Files.getFileAttributeView(directory, PosixFileAttributeView.class) == null
                ? new FileAttribute<?>[0]
                : new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
        Path temp = Files.createTempFile(directory, ".observatory-", ".tmp", mode);
        try {
            Files.writeString(temp, content, StandardCharsets.US_ASCII);
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean validPort(int port) { return port > 0 && port <= 65535; }

    record State(boolean enabled, int port, String key, String manageKey) {
        @Override public String toString() { return "State[enabled=" + enabled + ", port=" + port + "]"; }
    }
}
