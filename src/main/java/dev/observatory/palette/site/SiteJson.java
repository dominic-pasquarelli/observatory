package dev.observatory.palette.site;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * Reads and writes site plans and style packs as JSON. Reading is forgiving within a known format:
 * a broken entry is skipped and counts are capped, but a newer format or a broken document throws,
 * so a file this version can't read is never silently replaced.
 */
public final class SiteJson {
    public static final int FORMAT = 1;
    public static final int MAX_PLANS = 32;
    public static final int MAX_PACKS = 64;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private SiteJson() {}

    /**
     * One saved site: the plan, and what stood in its box when it was marked. The layout is worked
     * out from that baseline, so a block broken while building stays in the plan.
     */
    public record Saved(SitePlan plan, @Nullable SiteCapture baseline) {
        public Saved {
            java.util.Objects.requireNonNull(plan, "plan");
            if (baseline != null && !baseline.box().equals(plan.box())) baseline = null;
        }
    }

    /** The sites saved for one world, and which was open. */
    public record Book(List<Saved> sites, int active) {
        public Book {
            sites = List.copyOf(sites.size() > MAX_PLANS ? sites.subList(0, MAX_PLANS) : sites);
            active = sites.isEmpty() ? 0 : Math.clamp(active, 0, sites.size() - 1);
        }

        public static Book empty() { return new Book(List.of(), 0); }

        public @Nullable Saved current() { return sites.isEmpty() ? null : sites.get(active); }
    }

    // Plans

    public static String encodeBook(Book book) {
        var root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("active", book.active());
        var plans = new JsonArray();
        for (Saved site : book.sites()) {
            JsonObject plan = encodePlan(site.plan());
            if (site.baseline() != null) plan.add("baseline", encodeCapture(site.baseline()));
            plans.add(plan);
        }
        root.add("plans", plans);
        return root + "\n";
    }

    public static Book decodeBook(String text) {
        JsonObject root = root(text, "site plan");
        var sites = new ArrayList<Saved>();
        for (JsonElement value : array(root, "plans")) {
            if (sites.size() >= MAX_PLANS || !value.isJsonObject()) continue;
            SitePlan plan = decodePlan(value.getAsJsonObject());
            if (plan == null) continue;
            JsonElement baseline = value.getAsJsonObject().get("baseline");
            sites.add(new Saved(plan, baseline != null && baseline.isJsonObject() ? decodeCapture(plan.box(), baseline.getAsJsonObject()) : null));
        }
        return new Book(sites, integer(root, "active", 0));
    }

    /** A capture as its block IDs and runs of equal positions: pairs of (entry × 4 + flags, run length). */
    static JsonObject encodeCapture(SiteCapture capture) {
        var object = new JsonObject();
        var ids = new JsonArray();
        capture.ids().forEach(ids::add);
        object.add("ids", ids);
        var runs = new JsonArray();
        int volume = capture.box().volume();
        int previous = -1, run = 0;
        for (int i = 0; i < volume; i++) {
            int value = capture.entry(i) * 4 + capture.flags(i);
            if (value == previous) {
                run++;
                continue;
            }
            if (run > 0) {
                runs.add(previous);
                runs.add(run);
            }
            previous = value;
            run = 1;
        }
        if (run > 0) {
            runs.add(previous);
            runs.add(run);
        }
        object.add("runs", runs);
        return object;
    }

    /** Null when the capture is broken or doesn't fill the box exactly. */
    static @Nullable SiteCapture decodeCapture(SiteBox box, JsonObject object) {
        try {
            var ids = new ArrayList<String>();
            for (JsonElement value : array(object, "ids")) {
                String id = value.getAsString();
                if (!ID.matcher(id).matches() || ids.size() >= 4096) return null;
                ids.add(id);
            }
            JsonArray runs = array(object, "runs");
            int volume = box.volume();
            int[] cells = new int[volume];
            byte[] flags = new byte[volume];
            int at = 0;
            for (int r = 0; r + 1 < runs.size(); r += 2) {
                int value = runs.get(r).getAsInt(), run = runs.get(r + 1).getAsInt();
                int entry = value >> 2;
                if (value < 0 || run <= 0 || run > volume - at || entry >= ids.size()) return null;
                java.util.Arrays.fill(cells, at, at + run, entry);
                java.util.Arrays.fill(flags, at, at + run, (byte) (value & 3));
                at += run;
            }
            return at == volume ? new SiteCapture(box, ids, cells, flags) : null;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    static JsonObject encodePlan(SitePlan plan) {
        var object = new JsonObject();
        object.addProperty("name", plan.name());
        object.addProperty("frame", plan.frame());
        var box = new JsonArray();
        SiteBox b = plan.box();
        for (int value : new int[] {b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()}) box.add(value);
        object.add("box", box);
        var keep = new JsonArray();
        plan.keep().forEach(keep::add);
        object.add("keep", keep);
        object.addProperty("plane", plan.plane().name().toLowerCase(Locale.ROOT));
        object.addProperty("blend", plan.blend());
        object.addProperty("ramp", plan.ramp().name().toLowerCase(Locale.ROOT));
        object.addProperty("seed", plan.seed());
        object.add("guide", encodeGuide(plan.guide()));
        var paint = new JsonArray();
        for (var entry : plan.paint().entrySet()) {
            var cell = new JsonArray();
            long key = entry.getKey();
            cell.add(SiteBox.unpackX(key));
            cell.add(SiteBox.unpackY(key));
            cell.add(SiteBox.unpackZ(key));
            cell.add(paintCode(entry.getValue()));
            paint.add(cell);
        }
        object.add("paint", paint);
        return object;
    }

    static @Nullable SitePlan decodePlan(JsonObject object) {
        JsonArray boxValues = array(object, "box");
        if (boxValues.size() != 6) return null;
        int[] b = new int[6];
        for (int i = 0; i < 6; i++) {
            JsonElement value = boxValues.get(i);
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
            b[i] = value.getAsInt();
        }
        SiteBox box;
        try {
            box = new SiteBox(b[0], b[1], b[2], b[3], b[4], b[5]);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        String frame = string(object, "frame");
        if (frame == null || frame.isBlank() || frame.length() > 128) return null;
        var keep = new LinkedHashSet<String>();
        for (JsonElement value : array(object, "keep")) {
            String id = value.isJsonPrimitive() ? value.getAsString() : null;
            if (id != null && ID.matcher(id).matches()) keep.add(id);
        }
        JsonElement guideValue = object.get("guide");
        StyleGuide guide = guideValue != null && guideValue.isJsonObject() ? decodeGuide(guideValue.getAsJsonObject()) : null;
        if (guide == null) guide = StyleGuide.empty("Style");
        var paint = new HashMap<Long, Paint>();
        for (JsonElement value : array(object, "paint")) {
            if (paint.size() >= SitePlan.MAX_PAINT || !value.isJsonArray() || value.getAsJsonArray().size() != 4) continue;
            JsonArray cell = value.getAsJsonArray();
            try {
                int x = cell.get(0).getAsInt(), y = cell.get(1).getAsInt(), z = cell.get(2).getAsInt();
                Paint decoded = paintFrom(cell.get(3).getAsString());
                if (decoded != null && box.contains(x, y, z)) paint.put(SiteBox.pack(x, y, z), decoded);
            } catch (RuntimeException skipped) {
                // One malformed cell must not lose the plan.
            }
        }
        return new SitePlan(string(object, "name"), frame, box, keep, paint, guide,
                enumValue(Plane.class, string(object, "plane"), Plane.AUTO), integer(object, "blend", 100),
                enumValue(Ramp.class, string(object, "ramp"), Ramp.EVEN), longValue(object, "seed"));
    }

    static String paintCode(Paint paint) {
        return switch (paint.kind()) {
            case KEEP -> "keep";
            case LEAVE -> "leave";
            case STYLE -> paint.role() == null ? "style" : "style:" + paint.role().name().toLowerCase(Locale.ROOT);
            case BLOCK -> "block:" + paint.block().block() + ColorMath.hex(paint.block().rgb());
        };
    }

    static @Nullable Paint paintFrom(String code) {
        if (code.equals("keep")) return Paint.KEEP;
        if (code.equals("leave")) return Paint.LEAVE;
        if (code.equals("style")) return Paint.AUTO;
        if (code.startsWith("style:")) {
            Role role = enumValue(Role.class, code.substring(6), null);
            return role == null ? null : Paint.role(role);
        }
        if (code.startsWith("block:")) {
            int hash = code.lastIndexOf('#');
            if (hash < 0) return null;
            String id = code.substring(6, hash);
            var color = ColorMath.parseHex(code.substring(hash));
            return ID.matcher(id).matches() && color.isPresent() ? Paint.block(new Entry(id, color.getAsInt())) : null;
        }
        return null;
    }

    // Style packs

    public static String encodePacks(List<StyleGuide> packs) {
        var root = new JsonObject();
        root.addProperty("format", FORMAT);
        var array = new JsonArray();
        for (StyleGuide guide : packs) array.add(encodeGuide(guide));
        root.add("packs", array);
        return root + "\n";
    }

    public static List<StyleGuide> decodePacks(String text) {
        JsonObject root = root(text, "style pack");
        var packs = new ArrayList<StyleGuide>();
        for (JsonElement value : array(root, "packs")) {
            if (packs.size() >= MAX_PACKS || !value.isJsonObject()) continue;
            StyleGuide guide = decodeGuide(value.getAsJsonObject());
            if (guide != null) packs.add(guide);
        }
        return List.copyOf(packs);
    }

    static JsonObject encodeGuide(StyleGuide guide) {
        var object = new JsonObject();
        object.addProperty("name", guide.name());
        object.addProperty("trim", guide.trim());
        object.addProperty("ring", guide.ring());
        object.addProperty("preset", guide.preset().name().toLowerCase(Locale.ROOT));
        object.addProperty("scale", guide.scale());
        object.addProperty("swap", guide.swap());
        var materials = new JsonObject();
        for (var entry : guide.materials().entrySet()) {
            materials.add(entry.getKey().name().toLowerCase(Locale.ROOT), encodeMaterial(entry.getValue()));
        }
        object.add("materials", materials);
        return object;
    }

    static @Nullable StyleGuide decodeGuide(JsonObject object) {
        var materials = new EnumMap<Role, Material>(Role.class);
        JsonElement value = object.get("materials");
        if (value != null && value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) {
                Role role = enumValue(Role.class, entry.getKey(), null);
                if (role == null || !entry.getValue().isJsonObject()) continue;
                Material material = decodeMaterial(entry.getValue().getAsJsonObject());
                if (material != null) materials.put(role, material);
            }
        }
        return new StyleGuide(string(object, "name"), materials, integer(object, "trim", 1), integer(object, "ring", 1),
                enumValue(Preset.class, string(object, "preset"), Preset.NONE), integer(object, "scale", 1),
                object.has("swap") && object.get("swap").isJsonPrimitive() && object.get("swap").getAsBoolean());
    }

    static JsonObject encodeMaterial(Material material) {
        var object = new JsonObject();
        switch (material) {
            case Material.Single single -> {
                object.addProperty("kind", "single");
                object.add("block", block(single.block(), -1));
            }
            case Material.Mix mix -> {
                object.addProperty("kind", "mix");
                var blocks = new JsonArray();
                for (int i = 0; i < mix.entries().size(); i++) blocks.add(block(mix.entries().get(i), mix.shares().get(i)));
                object.add("blocks", blocks);
                object.addProperty("style", mix.style().name().toLowerCase(Locale.ROOT));
                object.addProperty("seed", mix.seed());
                object.addProperty("fade", mix.fade());
            }
            case Material.Gradient gradient -> {
                object.addProperty("kind", "gradient");
                var blocks = new JsonArray();
                for (Entry step : gradient.steps()) blocks.add(block(step, -1));
                object.add("blocks", blocks);
                object.addProperty("style", gradient.style().name().toLowerCase(Locale.ROOT));
                object.addProperty("seed", gradient.seed());
                object.addProperty("axis", gradient.axis().name().toLowerCase(Locale.ROOT));
                object.addProperty("reversed", gradient.reversed());
            }
        }
        return object;
    }

    static @Nullable Material decodeMaterial(JsonObject object) {
        String kind = string(object, "kind");
        if (kind == null) return null;
        try {
            switch (kind) {
                case "single" -> {
                    JsonElement value = object.get("block");
                    Entry entry = value != null && value.isJsonObject() ? entry(value.getAsJsonObject()) : null;
                    return entry == null ? null : new Material.Single(entry);
                }
                case "mix" -> {
                    var entries = new ArrayList<Entry>();
                    var shares = new ArrayList<Integer>();
                    for (JsonElement value : array(object, "blocks")) {
                        if (!value.isJsonObject() || entries.size() >= 12) continue;
                        Entry entry = entry(value.getAsJsonObject());
                        int share = integer(value.getAsJsonObject(), "share", 1);
                        if (entry != null && share > 0 && share <= 100) {
                            entries.add(entry);
                            shares.add(share);
                        }
                    }
                    if (entries.isEmpty()) return null;
                    double fade = object.has("fade") ? Math.clamp(object.get("fade").getAsDouble(), 0, 1) : 0.5;
                    return new Material.Mix(entries, shares, enumValue(Style.class, string(object, "style"), Style.PATCHES),
                            longValue(object, "seed"), fade);
                }
                case "gradient" -> {
                    var steps = new ArrayList<Entry>();
                    for (JsonElement value : array(object, "blocks")) {
                        if (!value.isJsonObject() || steps.size() >= 32) continue;
                        Entry entry = entry(value.getAsJsonObject());
                        if (entry != null) steps.add(entry);
                    }
                    if (steps.isEmpty()) return null;
                    return new Material.Gradient(steps, enumValue(Style.class, string(object, "style"), Style.BANDS),
                            longValue(object, "seed"), enumValue(SiteBox.Axis.class, string(object, "axis"), SiteBox.Axis.X),
                            object.has("reversed") && object.get("reversed").getAsBoolean());
                }
                default -> {
                    return null;
                }
            }
        } catch (IllegalArgumentException | IllegalStateException | ClassCastException | UnsupportedOperationException invalid) {
            return null;
        }
    }

    private static JsonObject block(Entry entry, int share) {
        var object = new JsonObject();
        object.addProperty("id", entry.block());
        object.addProperty("color", ColorMath.hex(entry.rgb()));
        if (share >= 0) object.addProperty("share", share);
        return object;
    }

    private static @Nullable Entry entry(JsonObject object) {
        String id = string(object, "id");
        var color = ColorMath.parseHex(string(object, "color"));
        return id != null && ID.matcher(id).matches() && color.isPresent() ? new Entry(id, color.getAsInt()) : null;
    }

    // Helpers

    private static JsonObject root(String text, String what) {
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) throw new JsonParseException("Expected an object");
        JsonObject root = parsed.getAsJsonObject();
        int format = integer(root, "format", -1);
        if (format != FORMAT) throw new JsonParseException("Unsupported " + what + " format " + format);
        return root;
    }

    private static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static @Nullable String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        double number = value.getAsDouble();
        return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE ? (int) number : fallback;
    }

    private static long longValue(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsLong() : 0;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, @Nullable String name, E fallback) {
        if (name == null) return fallback;
        try {
            return Enum.valueOf(type, name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return fallback;
        }
    }

    /** Copies a map into a mutable one, for callers that edit plans. */
    static <K, V> Map<K, V> mutable(Map<K, V> map) { return new HashMap<>(map); }
}
