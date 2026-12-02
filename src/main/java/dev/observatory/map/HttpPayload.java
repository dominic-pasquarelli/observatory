package dev.observatory.map;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * An immutable HTTP response body with a content-derived validator and a lazily cached gzip form.
 *
 * <p>Every map and telemetry route serves one of these, so conditional requests and compression behave the same
 * everywhere. Identical bytes always produce the same {@link #etag()}, including after a cache rebuilds the payload.
 * Callers must treat {@link #bytes()} and {@link #gzip()} as read-only.
 */
public final class HttpPayload {
    static final int MIN_GZIP_BYTES = 8192;

    private final byte[] bytes;
    private volatile String etag;
    private volatile byte[] gzip;

    private HttpPayload(byte[] bytes, String etag) {
        this.bytes = Objects.requireNonNull(bytes, "bytes");
        this.etag = etag;
    }

    /** Takes ownership of the array. The caller must not change it afterwards. */
    public static HttpPayload of(byte[] bytes) { return new HttpPayload(bytes, null); }

    /** Uses a caller-supplied strong validator, for fixtures and payloads restored with a known tag. */
    static HttpPayload of(byte[] bytes, String etag) {
        if (etag == null || etag.length() < 2 || etag.charAt(0) != '"' || etag.charAt(etag.length() - 1) != '"') {
            throw new IllegalArgumentException("A strong entity tag must be quoted");
        }
        return new HttpPayload(bytes, etag);
    }

    /** Defers encoding until the first request and then reuses the same payload. */
    static Supplier<HttpPayload> lazy(Supplier<byte[]> encoder) { return new Deferred(encoder); }

    byte[] bytes() { return bytes; }

    int size() { return bytes.length; }

    /** A quoted SHA-256 of the identity bytes, computed once. */
    String etag() {
        String result = etag;
        if (result == null) {
            result = '"' + HexFormat.of().formatHex(sha256(bytes)) + '"';
            etag = result;
        }
        return result;
    }

    /** The gzip form, or the identity bytes when compression would not make the response smaller. */
    byte[] gzip() {
        byte[] result = gzip;
        if (result == null) {
            result = bytes.length < MIN_GZIP_BYTES ? bytes : compress(bytes);
            gzip = result;
        }
        return result;
    }

    /** Weighs {@code gzip} and wildcard codings from Accept-Encoding header values, including {@code q=0}. */
    static boolean acceptsGzip(List<String> values) {
        if (values == null) return false;
        double gzip = -1, wildcard = -1;
        for (String value : values) for (String entry : value.split(",")) {
            int separator = entry.indexOf(';');
            String coding = (separator < 0 ? entry : entry.substring(0, separator)).strip();
            if (!coding.equals("*") && !coding.equalsIgnoreCase("gzip")) continue;
            double quality = 1;
            if (separator >= 0) {
                String parameter = entry.substring(separator + 1).strip();
                if (!parameter.regionMatches(true, 0, "q=", 0, 2)) quality = 0;
                else try {
                    quality = Double.parseDouble(parameter.substring(2));
                } catch (NumberFormatException invalid) {
                    quality = 0;
                }
                if (!(quality >= 0 && quality <= 1)) quality = 0;
            }
            if (coding.equals("*")) wildcard = Math.max(wildcard, quality);
            else gzip = Math.max(gzip, quality);
        }
        return (gzip < 0 ? wildcard : gzip) > 0;
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime lacks SHA-256", impossible);
        }
    }

    private static byte[] compress(byte[] bytes) {
        var buffer = new ByteArrayOutputStream(Math.max(64, bytes.length / 4));
        try (var output = new GZIPOutputStream(buffer, 8192) {
            { def.setLevel(Deflater.BEST_SPEED); }
        }) {
            output.write(bytes);
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return buffer.size() < bytes.length ? buffer.toByteArray() : bytes;
    }

    private static final class Deferred implements Supplier<HttpPayload> {
        private Supplier<byte[]> encoder;
        private volatile HttpPayload payload;

        private Deferred(Supplier<byte[]> encoder) { this.encoder = Objects.requireNonNull(encoder, "encoder"); }

        @Override
        public HttpPayload get() {
            var result = payload;
            if (result != null) return result;
            synchronized (this) {
                if (payload == null) {
                    payload = of(encoder.get());
                    encoder = null;
                }
                return payload;
            }
        }
    }
}
