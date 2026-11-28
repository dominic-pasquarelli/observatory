package dev.observatory.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.observatory.api.Observation;
import dev.observatory.model.InspectionData.Snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/** Writes the standalone JSON contract without accessing Minecraft state. */
final class ObservationJson {
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping()
            .setPrettyPrinting().create();
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private ObservationJson() {}

    static Path write(Path gameDirectory, Observation observation) throws IOException {
        Path directory = gameDirectory.resolve("observatory").resolve("exports").toAbsolutePath().normalize();
        Files.createDirectories(directory);
        String prefix = "observation-" + FILE_TIME.format(Instant.now()) + "-" + UUID.randomUUID();
        Path destination = directory.resolve(prefix + ".json");
        var document = new Document(Observation.SCHEMA_VERSION, observation.source(), observation.selectedMob(),
                observation.ageMillis(), observation.snapshot());
        Path pending = Files.createTempFile(directory, prefix + "-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(pending, StandardCharsets.UTF_8)) {
                GSON.toJson(document, writer);
                writer.newLine();
            }
            try {
                return Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                return Files.move(pending, destination);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private record Document(int schemaVersion, Observation.Source source, UUID selectedMob,
            long ageMillis, Snapshot snapshot) {}
}
