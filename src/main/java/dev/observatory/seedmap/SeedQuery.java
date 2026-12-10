package dev.observatory.seedmap;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validated seed explorer requests. Each route accepts exactly its own fields once, in any order, and every bound is
 * checked here, before any worldgen work is queued. A query that fails returns {@code null}.
 */
public final class SeedQuery {
    private static final int MAX_QUERY = 512;
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,190}");
    private static final Pattern INTEGER = Pattern.compile("-?(?:0|[1-9][0-9]{0,8})");
    /** Fixed slices beyond any build height a datapack can declare. */
    public static final int MIN_SLICE_Y = -2032;
    public static final int MAX_SLICE_Y = 2031;

    private SeedQuery() {}

    /** {@code dimension=…}: the summary and catalogs for one dimension. */
    public record Summary(String dimension) {}

    /** {@code dimension, level, x, z, y}: one biome tile. {@code y} is null for the surface. */
    public record Biomes(String dimension, int level, int x, int z, Integer y) {
        public boolean surface() { return y == null; }
    }

    /** {@code dimension, level, x, z}: predicted structure starts in one tile. */
    public record Structures(String dimension, int level, int x, int z) {}

    /** {@code dimension, x, z}: one slime chunk tile. */
    public record Slime(String dimension, int x, int z) {}

    /** {@code dimension, x, z}: comparison of loaded chunks in one level-zero structure tile. */
    public record Drift(String dimension, int x, int z) {}

    public static Summary summary(String raw) {
        var fields = fields(raw, Set.of("dimension"));
        return fields == null ? null : new Summary(fields.get("dimension"));
    }

    public static Biomes biomes(String raw) {
        var fields = fields(raw, Set.of("dimension", "level", "x", "z", "y"));
        if (fields == null) return null;
        Integer level = integer(fields.get("level"), 0, SeedTiles.MAX_BIOME_LEVEL);
        if (level == null) return null;
        Integer x = tile(fields.get("x"), SeedTiles.biomeTileBlocks(level));
        Integer z = tile(fields.get("z"), SeedTiles.biomeTileBlocks(level));
        if (x == null || z == null) return null;
        String y = fields.get("y");
        Integer slice = null;
        if (!"surface".equals(y)) {
            slice = integer(y, MIN_SLICE_Y, MAX_SLICE_Y);
            if (slice == null) return null;
        }
        return new Biomes(fields.get("dimension"), level, x, z, slice);
    }

    public static Structures structures(String raw) {
        var fields = fields(raw, Set.of("dimension", "level", "x", "z"));
        if (fields == null) return null;
        Integer level = integer(fields.get("level"), 0, SeedTiles.MAX_STRUCTURE_LEVEL);
        if (level == null) return null;
        long side = (long) SeedTiles.structureTileChunks(level) * 16;
        Integer x = tile(fields.get("x"), side);
        Integer z = tile(fields.get("z"), side);
        return x == null || z == null ? null : new Structures(fields.get("dimension"), level, x, z);
    }

    public static Slime slime(String raw) {
        var fields = fields(raw, Set.of("dimension", "x", "z"));
        if (fields == null) return null;
        Integer x = tile(fields.get("x"), SeedTiles.SLIME_CHUNKS * 16L);
        Integer z = tile(fields.get("z"), SeedTiles.SLIME_CHUNKS * 16L);
        return x == null || z == null ? null : new Slime(fields.get("dimension"), x, z);
    }

    public static Drift drift(String raw) {
        var fields = fields(raw, Set.of("dimension", "x", "z"));
        if (fields == null) return null;
        Integer x = tile(fields.get("x"), SeedTiles.DRIFT_CHUNKS * 16L);
        Integer z = tile(fields.get("z"), SeedTiles.DRIFT_CHUNKS * 16L);
        return x == null || z == null ? null : new Drift(fields.get("dimension"), x, z);
    }

    /** Splits {@code raw} into exactly {@code names}, each once and URL-decoded, or returns null. */
    private static Map<String, String> fields(String raw, Set<String> names) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_QUERY) return null;
        var terms = raw.split("&", -1);
        if (terms.length != names.size()) return null;
        var values = new HashMap<String, String>();
        for (String term : terms) {
            int separator = term.indexOf('=');
            if (separator < 1) return null;
            String name = term.substring(0, separator);
            if (!names.contains(name)) return null;
            String value;
            try {
                value = URLDecoder.decode(term.substring(separator + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
            if (values.putIfAbsent(name, value) != null) return null;
        }
        String dimension = values.get("dimension");
        if (dimension == null || !DIMENSION.matcher(dimension).matches()) return null;
        return values;
    }

    private static Integer integer(String value, int minimum, int maximum) {
        if (value == null || !INTEGER.matcher(value).matches()) return null;
        int parsed = Integer.parseInt(value);
        return parsed < minimum || parsed > maximum ? null : parsed;
    }

    private static Integer tile(String value, long sideBlocks) {
        long limit = SeedTiles.WORLD_LIMIT / sideBlocks + 1;
        Integer parsed = integer(value, (int) Math.max(Integer.MIN_VALUE, -limit - 1), (int) Math.min(Integer.MAX_VALUE, limit));
        return parsed == null || !SeedTiles.tileInWorld(sideBlocks, parsed) ? null : parsed;
    }
}
