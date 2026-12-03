package dev.observatory.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Request parsing and bearer checks shared by the scoped JSON routes that {@link MapHttp} hands over ahead of its
 * route table. Queries accept only named parameters, once each. Bodies need a JSON content type and a fixed length
 * within the route's limit, and must hold one object without duplicate keys.
 */
final class JsonRequests {
    private static final Pattern JSON_TYPE = Pattern.compile("application/json(?:;\\s*charset=utf-8)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern LENGTH = Pattern.compile("[1-9][0-9]*");
    private static final int MAX_QUERY = 1024;
    private static final int MAX_DEPTH = 6;
    private static final int MAX_NUMBER = 64;

    private JsonRequests() {}

    /** Sends a JSON body. Revalidated reads carry an ETag and answer a matching validator with 304. */
    @FunctionalInterface
    interface Response { void send(byte[] json, boolean revalidate) throws IOException; }

    /** A request the route answers with this status and plain-text reason. */
    static final class Failure extends RuntimeException {
        final int status;

        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** Decoded parameters. Unknown, repeated, empty, or overlong parameters fail with 400 and {@code invalid}. */
    static Map<String, String> query(HttpExchange exchange, Set<String> allowed, String invalid) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) return Map.of();
        if (raw.isEmpty() || raw.length() > MAX_QUERY) throw new Failure(400, invalid);
        Map<String, String> values = new HashMap<>();
        for (String segment : raw.split("&", -1)) {
            int split = segment.indexOf('=');
            if (split < 1 || split == segment.length() - 1) throw new Failure(400, invalid);
            String key = segment.substring(0, split);
            if (!allowed.contains(key) || values.containsKey(key)) throw new Failure(400, invalid);
            try {
                values.put(key, URLDecoder.decode(segment.substring(split + 1), StandardCharsets.UTF_8));
            } catch (IllegalArgumentException malformed) {
                throw new Failure(400, invalid);
            }
        }
        return values;
    }

    /**
     * Reads one JSON object of at most {@code maxBytes}. {@code noun} names the payload in the 413 and 400 reasons,
     * for example "Navigation payload too large".
     */
    static JsonObject body(HttpExchange exchange, int maxBytes, String noun) throws IOException {
        var headers = exchange.getRequestHeaders();
        List<String> types = headers.get("Content-Type");
        if (types == null || types.size() != 1 || !JSON_TYPE.matcher(types.getFirst()).matches()) {
            throw new Failure(415, "Expected JSON");
        }
        List<String> lengths = headers.get("Content-Length");
        if (headers.containsKey("Transfer-Encoding") || lengths == null || lengths.size() != 1
                || !LENGTH.matcher(lengths.getFirst()).matches()) throw new Failure(400, "Expected Content-Length");
        String declared = lengths.getFirst();
        if (declared.length() > 7 || Integer.parseInt(declared) > maxBytes) throw new Failure(413, noun + " too large");
        int length = Integer.parseInt(declared);
        byte[] body = exchange.getRequestBody().readNBytes(length);
        if (body.length != length) throw new Failure(400, "Incomplete " + lowercase(noun));
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            return readObject(text);
        } catch (IOException | IllegalStateException | IllegalArgumentException invalid) {
            throw new Failure(400, "Malformed " + lowercase(noun));
        }
    }

    /** Parses exactly one JSON object, rejecting duplicate keys, deep nesting and overlong numbers. */
    static JsonObject readObject(String text) throws IOException {
        try (var reader = new JsonReader(new StringReader(text))) {
            var value = readValue(reader, 0);
            if (!value.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Expected one JSON object");
            return value.getAsJsonObject();
        }
    }

    private static JsonElement readValue(JsonReader reader, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("JSON nesting limit");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                var object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (object.has(key)) throw new IOException("Duplicate JSON key");
                    object.add(key, readValue(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                var array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) array.add(readValue(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> {
                String number = reader.nextString();
                if (number.length() > MAX_NUMBER) throw new IOException("JSON number limit");
                yield new JsonPrimitive(new BigDecimal(number));
            }
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw new IOException("Unexpected JSON token");
        };
    }

    /** The single presented {@code Authorization} header, or null. */
    static byte[] presented(HttpExchange exchange) {
        var credentials = exchange.getRequestHeaders().get("Authorization");
        return credentials != null && credentials.size() == 1
                ? credentials.getFirst().getBytes(StandardCharsets.UTF_8) : null;
    }

    /** Compares in constant time. A missing side never matches. */
    static boolean matches(byte[] expected, byte[] actual) {
        return expected != null && actual != null && MessageDigest.isEqual(expected, actual);
    }

    static byte[] bearer(String token) { return ("Bearer " + token).getBytes(StandardCharsets.UTF_8); }

    /** Answers 401 without a body. */
    static void unauthorized(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
        exchange.sendResponseHeaders(401, -1);
    }

    /** Answers 401 with a plain-text reason naming the credential the route needs. */
    static void unauthorized(HttpExchange exchange, String reason) throws IOException {
        exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
        MapHttp.sendText(exchange, 401, reason);
    }

    private static String lowercase(String noun) {
        return noun.isEmpty() ? noun : Character.toLowerCase(noun.charAt(0)) + noun.substring(1);
    }
}
