package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientPreferencesTest {
    private static final ClientPreferences.Values DEFAULTS = new ClientPreferences.Values(
            true, true, false, true, false, true, true, true, true, false, false, true, true, 0.8F, 32);

    @TempDir Path folder;

    @Test
    void keepsDefaultsForInvalidFieldsWithoutDiscardingValidFields() throws IOException {
        Path file = folder.resolve("observatory-client.properties");
        assertEquals(DEFAULTS, ClientPreferences.read(file, DEFAULTS));

        Files.writeString(file, "paths=nope\nopacity=NaN\nradius=33\nrouteTrace=false\n");
        var loaded = ClientPreferences.read(file, DEFAULTS);
        assertTrue(loaded.paths());
        assertEquals(DEFAULTS.opacity(), loaded.opacity());
        assertEquals(DEFAULTS.radius(), loaded.radius());
        assertFalse(loaded.routeTrace());
        assertFalse(loaded.routeHeatmap());
        assertFalse(loaded.bellRange());
        assertFalse(loaded.attackTargets());
        assertTrue(loaded.labels());
        assertTrue(loaded.hudLegend());
    }

    @Test
    void replacesExistingPreferencesWithoutLeavingStagedFiles() throws IOException {
        Path file = folder.resolve("observatory-client.properties");
        ClientPreferences.write(file, DEFAULTS);
        var customized = new ClientPreferences.Values(false, true, true, false, true, false, false,
                false, false, true, true, false, false, 0.37F, 64);
        ClientPreferences.write(file, customized);
        assertEquals(customized, ClientPreferences.read(file, DEFAULTS));
        try (var files = Files.list(folder)) {
            assertEquals(1, files.count());
        }
    }
}
