package dev.observatory.client.palette;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.observatory.palette.EffortFlags;
import dev.observatory.palette.EffortFlags.Effort;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import net.minecraft.resources.ResourceLocation;

/**
 * Reads and writes {@code observatory/block-flags.json} in the game profile:
 * {@code {"format": 1, "blocks": {"minecraft:gold_block": "avoid", "minecraft:bedrock": "hide"}}}.
 * Until the player changes a flag there is no file and {@link EffortFlags#STARTER} applies; after
 * that the file holds every flag, so the starter list can be edited like any other.
 */
public final class EffortFlagStorage {
    public static final int FORMAT = 1;
    static final int MAX_BYTES = 1 << 20;
    private final SafeTextFile file;

    public EffortFlagStorage(Path file) { this.file = new SafeTextFile(file, MAX_BYTES); }

    public Path file() { return file.file(); }

    /** The starter flags when there is no file yet; throws when it cannot be read. */
    public EffortFlags load() throws IOException { return file.read(EffortFlagStorage::decode, EffortFlags.STARTER); }

    public void save(EffortFlags flags) throws IOException { file.write(encode(flags)); }

    static String encode(EffortFlags flags) {
        var root = new JsonObject();
        root.addProperty("format", FORMAT);
        var blocks = new JsonObject();
        flags.blocks().forEach((block, effort) -> blocks.addProperty(block, effort.name().toLowerCase(Locale.ROOT)));
        root.add("blocks", blocks);
        return root + "\n";
    }

    /** Skips invalid block IDs and unknown flags. A newer format or a broken document throws. */
    static EffortFlags decode(String text) {
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) throw new JsonParseException("Expected an object");
        JsonObject root = parsed.getAsJsonObject();
        int format = root.has("format") ? root.get("format").getAsInt() : -1;
        if (format != FORMAT) throw new JsonParseException("Unsupported block flag format " + format);
        var flags = new HashMap<String, Effort>();
        JsonElement blocks = root.get("blocks");
        if (blocks == null || !blocks.isJsonObject()) return EffortFlags.NONE;
        for (var entry : blocks.getAsJsonObject().entrySet()) {
            if (flags.size() >= EffortFlags.MAX_BLOCKS) break;
            Effort effort = effort(entry.getValue());
            if (effort == null || ResourceLocation.tryParse(entry.getKey()) == null) continue;
            flags.put(entry.getKey(), effort);
        }
        return new EffortFlags(flags);
    }

    private static Effort effort(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        return switch (value.getAsString().toLowerCase(Locale.ROOT)) {
            case "avoid" -> Effort.AVOID;
            case "hide" -> Effort.HIDE;
            default -> null;
        };
    }
}
