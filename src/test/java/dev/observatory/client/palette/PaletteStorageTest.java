package dev.observatory.client.palette;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.PaletteBook.Entry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaletteStorageTest {
    @TempDir Path folder;

    private Path file() { return folder.resolve("observatory").resolve("palettes.json"); }

    @Test void savedPalettesComeBackUnchanged() throws IOException {
        var book = PaletteBook.empty().rename("Roofs")
                .addAll(List.of(new Entry("minecraft:dark_oak_planks", 0x432B14), new Entry("create:andesite_casing", 0xA0A39B)))
                .create().add(new Entry("minecraft:white_concrete", 0xCFD5D6));
        var storage = new PaletteStorage(file());
        storage.save(book);
        assertEquals(book, new PaletteStorage(file()).load());
    }

    @Test void aMissingFileIsAnEmptyBookAndLoadingCreatesNothing() throws IOException {
        assertEquals(PaletteBook.empty(), new PaletteStorage(file()).load());
        assertFalse(Files.exists(file().getParent()));
    }

    @Test void anUnreadableFileIsKeptAsideBeforeTheNextSave() throws IOException {
        Files.createDirectories(file().getParent());
        byte[] original = "{\"format\": 1, \"palettes\": [ {\"name\": \"Half writ".getBytes(StandardCharsets.UTF_8);
        Files.write(file(), original);
        var storage = new PaletteStorage(file());
        assertThrows(IOException.class, storage::load);
        storage.save(PaletteBook.empty().add(new Entry("minecraft:stone", 0x7E7E7E)));

        List<Path> aside;
        try (Stream<Path> files = Files.list(file().getParent())) {
            aside = files.filter(path -> path.getFileName().toString().startsWith("palettes.json.unreadable-")).toList();
        }
        assertEquals(1, aside.size());
        assertArrayEquals(original, Files.readAllBytes(aside.getFirst()));
        assertEquals("minecraft:stone", storage.load().current().entries().getFirst().block());
    }

    @Test void aNewerFormatIsNotOverwrittenSilently() throws IOException {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"format\": 2, \"palettes\": []}");
        var storage = new PaletteStorage(file());
        assertThrows(IOException.class, storage::load);
        storage.save(PaletteBook.empty());
        try (Stream<Path> files = Files.list(file().getParent())) {
            assertEquals(1, files.filter(path -> path.getFileName().toString().contains("unreadable")).count());
        }
    }

    @Test void skipsBadEntriesAndKeepsWithinLimits() {
        var blocks = new StringBuilder();
        for (int i = 0; i < PaletteBook.MAX_ENTRIES + 5; i++) blocks.append("{\"id\":\"test:b").append(i).append("\",\"color\":\"#010203\"},");
        String json = """
                {"format": 1, "active": 999, "palettes": [
                  {"name": "Mixed", "blocks": [
                    {"id": "Not An Id", "color": "#FFFFFF"},
                    {"id": "minecraft:stone", "color": "grey"},
                    {"id": "minecraft:stone", "color": "#7E7E7E"},
                    {"id": "minecraft:stone", "color": "#000000"},
                    "not an object",
                    {"color": "#123456"}
                  ]},
                  {"name": "Long", "blocks": [%s {"id": "test:last", "color": "#000000"}]},
                  42
                ]}
                """.formatted(blocks);
        PaletteBook book = PaletteStorage.decode(json);
        assertEquals(List.of(new Entry("minecraft:stone", 0x7E7E7E)), book.palettes().getFirst().entries());
        assertEquals(PaletteBook.MAX_ENTRIES, book.palettes().get(1).entries().size());
        assertEquals(2, book.palettes().size());
        assertEquals(0, book.active(), "an out-of-range active palette falls back to the first");
    }
}
