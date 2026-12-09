package dev.observatory.client.palette;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.observatory.palette.EffortFlags;
import dev.observatory.palette.EffortFlags.Effort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EffortFlagStorageTest {
    @TempDir Path folder;

    private Path file() { return folder.resolve("observatory").resolve("block-flags.json"); }

    @Test void aNewProfileStartsWithTheStarterListAndLoadingCreatesNothing() throws IOException {
        assertEquals(EffortFlags.STARTER, new EffortFlagStorage(file()).load());
        assertFalse(Files.exists(file().getParent()));
    }

    @Test void savedFlagsComeBackUnchangedIncludingAClearedStarterFlag() throws IOException {
        var flags = EffortFlags.STARTER.with("minecraft:gold_block", null).with("create:brass_block", Effort.HIDE);
        new EffortFlagStorage(file()).save(flags);
        var loaded = new EffortFlagStorage(file()).load();
        assertEquals(flags, loaded);
        assertEquals(null, loaded.effort("minecraft:gold_block"));
    }

    @Test void skipsInvalidIdsAndUnknownFlags() {
        var flags = EffortFlagStorage.decode("""
                {"format": 1, "blocks": {"minecraft:gold_block": "AVOID", "Not An Id": "hide",
                  "minecraft:stone": "sometimes", "minecraft:bedrock": 3, "minecraft:sponge": "hide"}}
                """);
        assertEquals(Map.of("minecraft:gold_block", Effort.AVOID, "minecraft:sponge", Effort.HIDE), flags.blocks());
        assertEquals(EffortFlags.NONE, EffortFlagStorage.decode("{\"format\": 1}"));
    }

    @Test void aNewerFormatIsKeptAsideBeforeTheNextSave() throws IOException {
        Files.createDirectories(file().getParent());
        byte[] original = "{\"format\": 2, \"blocks\": {}}".getBytes(StandardCharsets.UTF_8);
        Files.write(file(), original);
        var storage = new EffortFlagStorage(file());
        assertThrows(IOException.class, storage::load);
        storage.save(EffortFlags.NONE.with("minecraft:diamond_block", Effort.AVOID));
        List<Path> aside;
        try (Stream<Path> files = Files.list(file().getParent())) {
            aside = files.filter(path -> path.getFileName().toString().startsWith("block-flags.json.unreadable-")).toList();
        }
        assertEquals(1, aside.size());
        assertArrayEquals(original, Files.readAllBytes(aside.getFirst()));
        assertEquals(Effort.AVOID, storage.load().effort("minecraft:diamond_block"));
    }
}
