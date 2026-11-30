package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapAccessTest {
    private static final String KEY = "A".repeat(43);
    private static final String REPLACEMENT = "B".repeat(42) + "E";
    private static final String MANAGE = "C".repeat(42) + "I";
    private static final String MANAGE_REPLACEMENT = "D".repeat(42) + "M";
    private static final Path MARKER = Path.of("observatory-map/world-id-v1");

    @TempDir Path directory;

    @Test
    void savesAccessOutsideTheWorldAndLeavesUnmanagedWorldsAlone() throws Exception {
        Path world = Files.createDirectory(directory.resolve("world"));
        Path settings = directory.resolve("settings");
        var access = new MapAccess(world, settings);
        assertNull(access.load());
        assertFalse(Files.exists(world.resolve(MARKER.getParent())));
        assertFalse(Files.exists(settings));

        var enabled = access.enable(8214, KEY, MANAGE);
        assertEquals(new MapAccess.State(true, 8214, KEY, MANAGE), enabled);
        assertEquals(enabled, new MapAccess(world, settings).load());
        assertNull(new MapAccess(world, directory.resolve("different-installation")).load());
        String marker = Files.readString(world.resolve(MARKER)).strip();
        assertEquals(marker, UUID.fromString(marker).toString());

        Path credential = storedFile(settings);
        if (Files.getFileAttributeView(credential, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(credential));
        }
        assertFalse(enabled.toString().contains(KEY));
        assertFalse(enabled.toString().contains(MANAGE));
    }

    @Test
    void aCopyOrReplacementSaveDoesNotInheritTheCredential() throws Exception {
        Path world = Files.createDirectory(directory.resolve("world"));
        Path settings = directory.resolve("settings");
        var original = new MapAccess(world, settings);
        original.enable(8214, KEY, MANAGE);

        Path copy = directory.resolve("copy");
        Files.createDirectories(copy.resolve(MARKER.getParent()));
        Files.copy(world.resolve(MARKER), copy.resolve(MARKER));
        assertNull(new MapAccess(copy, settings).load());

        Path moved = Files.move(world, directory.resolve("moved"));
        assertNull(new MapAccess(moved, settings).load());
        Files.createDirectory(world);
        assertNull(original.load());
        assertEquals(new MapAccess.State(true, 8214, REPLACEMENT, MANAGE_REPLACEMENT),
                original.enable(8214, REPLACEMENT, MANAGE_REPLACEMENT));
    }

    @Test
    void stoppingRetainsThePortAndRemovesTheOldKey() throws Exception {
        Path world = Files.createDirectory(directory.resolve("world"));
        Path settings = directory.resolve("settings");
        var access = new MapAccess(world, settings);
        access.enable(8214, KEY, MANAGE);
        access.disable(8214);

        var reopened = new MapAccess(world, settings);
        assertEquals(new MapAccess.State(false, 8214, null, null), reopened.load());
        Path file = storedFile(settings);
        assertFalse(Files.readString(file).contains(KEY));
        assertFalse(Files.readString(file).contains(MANAGE));

        var restarted = reopened.enable(8214, REPLACEMENT, MANAGE_REPLACEMENT);
        assertEquals(new MapAccess.State(true, 8214, REPLACEMENT, MANAGE_REPLACEMENT), restarted);
        assertEquals(restarted, access.load());
        assertFalse(Files.readString(file).contains(KEY));
        access.disable(0);
        assertEquals(new MapAccess.State(false, 0, null, null), reopened.load());
    }

    @Test
    void addsManagementAccessToAnExistingReadOnlyRecord() throws Exception {
        Path world = Files.createDirectory(directory.resolve("world"));
        Path settings = directory.resolve("settings");
        var access = new MapAccess(world, settings);
        access.enable(8214, KEY, MANAGE);
        Files.writeString(storedFile(settings), "enabled 8214 " + KEY + "\n");
        var legacy = access.load();
        assertEquals(new MapAccess.State(true, 8214, KEY, null), legacy);
        access.enable(legacy.port(), legacy.key(), MANAGE);
        assertEquals(new MapAccess.State(true, 8214, KEY, MANAGE), access.load());
    }

    @Test
    void rejectsMalformedAccessRecordsAndKeys() throws Exception {
        Path world = Files.createDirectory(directory.resolve("world"));
        Path settings = directory.resolve("settings");
        var access = new MapAccess(world, settings);
        assertThrows(IllegalArgumentException.class, () -> access.enable(0, KEY, MANAGE));
        assertThrows(IllegalArgumentException.class, () -> access.enable(8214, "A".repeat(42) + "B", MANAGE));
        assertThrows(IllegalArgumentException.class, () -> access.enable(8214, KEY, KEY));
        assertFalse(Files.exists(settings));
        access.enable(8214, KEY, MANAGE);
        Path file = storedFile(settings);
        for (String malformed : List.of("disabled 65536\n", "disabled 08124\n", "enabled 8214 " + KEY,
                "enabled 8214 " + KEY + "\n\n", "enabled 8214 " + KEY + " " + KEY + "\n",
                "enabled 8214 " + KEY + "x".repeat(1000))) {
            Files.writeString(file, malformed);
            assertThrows(IOException.class, access::load);
        }
        assertTrue(MapAccess.validKey(REPLACEMENT));
        assertFalse(MapAccess.validKey(null));
    }

    private static Path storedFile(Path settings) throws IOException {
        try (var files = Files.list(settings)) {
            var entries = files.toList();
            assertEquals(1, entries.size());
            return entries.getFirst();
        }
    }
}
