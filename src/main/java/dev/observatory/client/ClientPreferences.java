package dev.observatory.client;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Persists display choices for this installation, independently of any world. */
final class ClientPreferences {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientPreferences.class);
    private static final String FILE = "observatory-client.properties";
    private static Values saved;

    private ClientPreferences() {}

    static void load() {
        Values defaults = Values.capture();
        try {
            saved = read(FMLPaths.CONFIGDIR.get().resolve(FILE), defaults);
            saved.apply();
        } catch (IOException | IllegalArgumentException | SecurityException exception) {
            saved = defaults;
            LOGGER.warn("Could not read Observatory display preferences; using defaults", exception);
        }
    }

    static void save() {
        Values values = Values.capture();
        if (values.equals(saved)) return;
        try {
            write(FMLPaths.CONFIGDIR.get().resolve(FILE), values);
            saved = values;
        } catch (IOException | SecurityException exception) {
            LOGGER.warn("Could not save Observatory display preferences", exception);
        }
    }

    static Values read(Path file, Values defaults) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        } catch (NoSuchFileException exception) {
            return defaults;
        }
        return new Values(
                readBoolean(properties, "paths", defaults.paths()),
                readBoolean(properties, "intents", defaults.intents()),
                readBoolean(properties, "attackTargets", defaults.attackTargets()),
                readBoolean(properties, "destinations", defaults.destinations()),
                readBoolean(properties, "pois", defaults.pois()),
                readBoolean(properties, "terrain", defaults.terrain()),
                readBoolean(properties, "curtains", defaults.curtains()),
                readBoolean(properties, "showAll", defaults.showAll()),
                readBoolean(properties, "routeTrace", defaults.routeTrace()),
                readBoolean(properties, "routeHeatmap", defaults.routeHeatmap()),
                readBoolean(properties, "bellRange", defaults.bellRange()),
                readBoolean(properties, "labels", defaults.labels()),
                readBoolean(properties, "hudLegend", defaults.hudLegend()),
                parseOpacity(properties.getProperty("opacity"), defaults.opacity()),
                parseRadius(properties.getProperty("radius"), defaults.radius()));
    }

    static void write(Path file, Values values) throws IOException {
        var properties = new Properties();
        properties.setProperty("paths", Boolean.toString(values.paths()));
        properties.setProperty("intents", Boolean.toString(values.intents()));
        properties.setProperty("attackTargets", Boolean.toString(values.attackTargets()));
        properties.setProperty("destinations", Boolean.toString(values.destinations()));
        properties.setProperty("pois", Boolean.toString(values.pois()));
        properties.setProperty("terrain", Boolean.toString(values.terrain()));
        properties.setProperty("curtains", Boolean.toString(values.curtains()));
        properties.setProperty("showAll", Boolean.toString(values.showAll()));
        properties.setProperty("routeTrace", Boolean.toString(values.routeTrace()));
        properties.setProperty("routeHeatmap", Boolean.toString(values.routeHeatmap()));
        properties.setProperty("bellRange", Boolean.toString(values.bellRange()));
        properties.setProperty("labels", Boolean.toString(values.labels()));
        properties.setProperty("hudLegend", Boolean.toString(values.hudLegend()));
        properties.setProperty("opacity", Float.toString(values.opacity()));
        properties.setProperty("radius", Integer.toString(values.radius()));
        Path folder = file.getParent();
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "observatory-client-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                properties.store(writer, "Observatory display preferences");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean readBoolean(Properties properties, String key, boolean fallback) {
        String value = properties.getProperty(key, "").trim();
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        return fallback;
    }

    private static float parseOpacity(String value, float fallback) {
        if (value == null) return fallback;
        try {
            float parsed = Float.parseFloat(value);
            return parsed >= 0.1F && parsed <= 1.0F ? parsed : fallback;
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static int parseRadius(String value, int fallback) {
        // Only expose distances that the options widget can select.
        return switch (value == null ? "" : value.trim()) {
            case "16" -> 16;
            case "32" -> 32;
            case "48" -> 48;
            case "64" -> 64;
            default -> fallback;
        };
    }

    record Values(boolean paths, boolean intents, boolean attackTargets, boolean destinations, boolean pois,
            boolean terrain, boolean curtains, boolean showAll, boolean routeTrace, boolean routeHeatmap,
            boolean bellRange, boolean labels, boolean hudLegend, float opacity, int radius) {

        private static Values capture() {
            return new Values(ClientState.paths, ClientState.intents, ClientState.attackTargets,
                    ClientState.destinations, ClientState.pois,
                    ClientState.terrain, ClientState.curtains, ClientState.showAll, ClientState.routeTrace,
                    ClientState.routeHeatmap, ClientState.bellRange, ClientState.labels, ClientState.hudLegend,
                    ClientState.opacity, ClientState.radius);
        }

        private void apply() {
            ClientState.paths = paths;
            ClientState.intents = intents;
            ClientState.attackTargets = attackTargets;
            ClientState.destinations = destinations;
            ClientState.pois = pois;
            ClientState.terrain = terrain;
            ClientState.curtains = curtains;
            ClientState.showAll = showAll;
            ClientState.routeTrace = routeTrace;
            ClientState.routeHeatmap = routeHeatmap;
            ClientState.bellRange = bellRange;
            ClientState.labels = labels;
            ClientState.hudLegend = hudLegend;
            ClientState.opacity = opacity;
            ClientState.radius = radius;
        }
    }
}
