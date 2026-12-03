package dev.observatory.map;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Bearer tokens for named integrations, configured on the Minecraft host as a JSON object from lowercase IDs to
 * distinct random 32–128 character Base64URL tokens. Marker publishers and ship controllers each use one table.
 * Parsing failures never echo the configuration, because it holds secrets.
 */
final class NamedTokens {
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final int MAX_SETTINGS = 8192;
    private static final int MAX_ENTRIES = 24;
    private static final NamedTokens NONE = new NamedTokens(Map.of());

    private final Map<String, byte[]> bearers;

    private NamedTokens(Map<String, byte[]> bearers) { this.bearers = bearers; }

    /**
     * Parses a table. A blank setting configures none. {@code reserved} IDs belong to other credentials. A malformed
     * table, an invalid or reserved ID, an invalid token, or a token used twice fails with {@code invalid}.
     */
    static NamedTokens parse(String settings, Set<String> reserved, String invalid) throws IOException {
        if (settings == null || settings.isBlank()) return NONE;
        try {
            if (settings.length() > MAX_SETTINGS) throw new IllegalArgumentException();
            var entries = JsonRequests.readObject(settings);
            if (entries.size() > MAX_ENTRIES) throw new IllegalArgumentException();
            Map<String, byte[]> parsed = new HashMap<>();
            for (var entry : entries.entrySet()) {
                String name = entry.getKey();
                var value = entry.getValue();
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
                String token = value.getAsString();
                byte[] bearer = JsonRequests.bearer(token);
                if (reserved.contains(name) || !ID.matcher(name).matches() || !TOKEN.matcher(token).matches()
                        || matchesAny(parsed, bearer)) throw new IllegalArgumentException();
                parsed.put(name, bearer);
            }
            return new NamedTokens(Map.copyOf(parsed));
        } catch (IOException | IllegalArgumentException | IllegalStateException malformed) {
            throw new IOException(invalid);
        }
    }

    /** The ID whose token was presented, or null. */
    String identify(byte[] presented) {
        if (presented == null) return null;
        for (var entry : bearers.entrySet()) {
            if (JsonRequests.matches(entry.getValue(), presented)) return entry.getKey();
        }
        return null;
    }

    /**
     * Fails with {@code reused} when any of {@code tokens}, or any token in {@code other}, is also one of these.
     * Null tokens and tables are skipped.
     */
    void requireSeparate(String reused, NamedTokens other, String... tokens) throws IOException {
        for (String token : tokens) {
            if (token != null && matchesAny(bearers, JsonRequests.bearer(token))) throw new IOException(reused);
        }
        if (other != null) {
            for (byte[] bearer : other.bearers.values()) {
                if (matchesAny(bearers, bearer)) throw new IOException(reused);
            }
        }
    }

    private static boolean matchesAny(Map<String, byte[]> bearers, byte[] actual) {
        return bearers.values().stream().anyMatch(expected -> JsonRequests.matches(expected, actual));
    }

    @Override public String toString() { return "NamedTokens[" + bearers.size() + " configured]"; }
}
