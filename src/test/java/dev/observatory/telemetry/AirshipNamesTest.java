package dev.observatory.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AirshipNamesTest {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    @TempDir Path directory;

    @Test void retainsNamesByAirshipAndSaveAcrossReloads() throws IOException {
        Path world = directory.resolve("world");
        var firstSession = new AirshipNames(world);
        firstSession.update(FIRST, AirshipNames.normalize("  風の船 🛩  "));
        var published = firstSession.snapshot();
        firstSession.update(SECOND, "Cloud Dancer");
        firstSession.close();

        assertThrows(IllegalStateException.class, () -> firstSession.update(FIRST, "Too late"));
        assertEquals(Map.of(FIRST, "風の船 🛩"), published);
        assertTrue(new AirshipNames(directory.resolve("other-world")).snapshot().isEmpty());

        var reopened = new AirshipNames(world);
        assertEquals(Map.of(FIRST, "風の船 🛩", SECOND, "Cloud Dancer"), reopened.snapshot());
        reopened.update(FIRST, AirshipNames.normalize("   "));
        assertEquals(Map.of(SECOND, "Cloud Dancer"), new AirshipNames(world).snapshot());
    }

    @Test void validatesUnicodeNamesByCodePoint() {
        assertEquals("🛩".repeat(48), AirshipNames.normalize("🛩".repeat(48)));
        assertThrows(IllegalArgumentException.class, () -> AirshipNames.normalize("🛩".repeat(49)));
        assertThrows(IllegalArgumentException.class, () -> AirshipNames.normalize("A\nB"));
        assertThrows(IllegalArgumentException.class, () -> AirshipNames.normalize("A\u2028B"));
        assertThrows(IllegalArgumentException.class, () -> AirshipNames.normalize("A\ud800B"));
    }

    @Test void keepsAnUnreadableFileAndTheLastPublishedNamesOnWriteFailure() throws IOException {
        Path folder = Files.createDirectory(directory.resolve("observatory-map"));
        Path file = folder.resolve("airship-names-v1.json");
        var names = new AirshipNames(directory);
        names.update(FIRST, "Saved name");
        Files.delete(file);
        Files.createDirectory(file);

        assertThrows(IOException.class, () -> names.update(FIRST, "Failed edit"));
        assertEquals(Map.of(FIRST, "Saved name"), names.snapshot());

        Files.delete(file);
        String damaged = "{\"schemaVersion\":99,\"names\":{}}";
        Files.writeString(file, damaged);
        var unreadable = new AirshipNames(directory);
        assertThrows(IOException.class, () -> unreadable.update(FIRST, "Failed edit"));
        assertEquals(damaged, Files.readString(file));
    }
}
