package dev.observatory.client.palette;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.PaletteBook.Entry;
import dev.observatory.palette.PaletteBook.Palette;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import net.minecraft.resources.ResourceLocation;

/**
 * Reads and writes {@code observatory/palettes.json} in the game profile. A file this version cannot
 * read is never silently replaced: the first save copies it aside, next to the new file.
 */
public final class PaletteStorage {
    public static final int FORMAT = 1;
    static final int MAX_BYTES = 1 << 20;
    private final Path file;
    private boolean keepUnreadable;

    public PaletteStorage(Path file) { this.file = file; }

    public Path file() { return file; }

    /** Returns an empty book when there is no file yet or it cannot be read. */
    public PaletteBook load() throws IOException {
        keepUnreadable = false;
        String text;
        try {
            if (Files.size(file) > MAX_BYTES) {
                keepUnreadable = true;
                throw new IOException("Palette file is larger than " + MAX_BYTES + " bytes");
            }
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException exception) {
            return PaletteBook.empty();
        }
        try {
            return decode(text);
        } catch (RuntimeException exception) {
            keepUnreadable = true;
            throw new IOException("Unreadable palette file " + file, exception);
        }
    }

    public void save(PaletteBook book) throws IOException {
        Path folder = file.getParent();
        Files.createDirectories(folder);
        if (keepUnreadable && Files.exists(file)) {
            Path aside = folder.resolve(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
            Files.copy(file, aside, StandardCopyOption.COPY_ATTRIBUTES);
        }
        keepUnreadable = false;
        Path temporary = Files.createTempFile(folder, "palettes-", ".tmp");
        try {
            Files.writeString(temporary, encode(book), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static String encode(PaletteBook book) {
        var root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("active", book.active());
        var palettes = new JsonArray();
        for (Palette palette : book.palettes()) {
            var object = new JsonObject();
            object.addProperty("name", palette.name());
            var blocks = new JsonArray();
            for (Entry entry : palette.entries()) {
                var block = new JsonObject();
                block.addProperty("id", entry.block());
                block.addProperty("color", ColorMath.hex(entry.rgb()));
                blocks.add(block);
            }
            object.add("blocks", blocks);
            palettes.add(object);
        }
        root.add("palettes", palettes);
        return root + "\n";
    }

    /**
     * Skips entries with an invalid block ID or color, and keeps only as many palettes and blocks
     * as {@link PaletteBook} allows. A newer format or a broken document throws.
     */
    static PaletteBook decode(String text) {
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) throw new JsonParseException("Expected an object");
        JsonObject root = parsed.getAsJsonObject();
        int format = root.has("format") ? root.get("format").getAsInt() : -1;
        if (format != FORMAT) throw new JsonParseException("Unsupported palette format " + format);
        var palettes = new ArrayList<Palette>();
        for (JsonElement value : array(root, "palettes")) {
            if (!value.isJsonObject() || palettes.size() >= PaletteBook.MAX_PALETTES) continue;
            JsonObject object = value.getAsJsonObject();
            var entries = new ArrayList<Entry>();
            for (JsonElement blockValue : array(object, "blocks")) {
                if (!blockValue.isJsonObject() || entries.size() >= PaletteBook.MAX_ENTRIES) continue;
                JsonObject block = blockValue.getAsJsonObject();
                String id = string(block, "id");
                var color = ColorMath.parseHex(string(block, "color"));
                if (id == null || ResourceLocation.tryParse(id) == null || color.isEmpty()) continue;
                if (entries.stream().anyMatch(entry -> entry.block().equals(id))) continue;
                entries.add(new Entry(id, color.getAsInt()));
            }
            palettes.add(new Palette(string(object, "name"), entries));
        }
        int active = 0;
        JsonElement chosen = root.get("active");
        if (chosen != null && chosen.isJsonPrimitive() && chosen.getAsJsonPrimitive().isNumber()) {
            double value = chosen.getAsDouble();
            if (value >= 0 && value < PaletteBook.MAX_PALETTES) active = (int) value;
        }
        return new PaletteBook(palettes, active);
    }

    private static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }
}
