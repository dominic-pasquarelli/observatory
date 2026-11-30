package dev.observatory.map;

import com.sun.net.httpserver.Headers;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/** Reuses HTTP encodings by immutable payload identity within a fixed memory budget. */
final class MapEncoding {
    static final int MIN_GZIP_BYTES = 8192;
    private static final long MAX_CACHED_BYTES = 24L * 1024 * 1024;
    private static final int MAX_ENTRIES = 64;

    private final LinkedHashMap<byte[], Representation> cache = new LinkedHashMap<>(32, .75f, true);
    private long cachedBytes;

    static boolean acceptsGzip(Headers headers) {
        var values = headers.get("Accept-Encoding");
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

    String etag(byte[] bytes) {
        synchronized (cache) {
            var previous = cache.get(bytes);
            if (previous != null && previous.etag != null) return previous.etag;
        }
        String etag;
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            etag = '"' + HexFormat.of().formatHex(sha.digest(bytes)) + '"';
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
        synchronized (cache) {
            entry(bytes).etag = etag;
            trim();
        }
        return etag;
    }

    byte[] gzip(byte[] bytes) throws IOException {
        synchronized (cache) {
            var previous = cache.get(bytes);
            if (previous != null && previous.gzip != null) return previous.gzip;
        }
        var buffer = new ByteArrayOutputStream();
        try (var output = new GZIPOutputStream(buffer, 8192) {
            { def.setLevel(Deflater.BEST_SPEED); }
        }) {
            output.write(bytes);
        }
        byte[] encoded = buffer.size() < bytes.length ? buffer.toByteArray() : bytes;
        synchronized (cache) {
            var entry = entry(bytes);
            if (entry.gzip != null) return entry.gzip;
            entry.gzip = encoded;
            if (encoded != bytes) cachedBytes += encoded.length;
            trim();
        }
        return encoded;
    }

    private Representation entry(byte[] bytes) {
        return cache.computeIfAbsent(bytes, ignored -> {
            cachedBytes += bytes.length;
            return new Representation();
        });
    }

    private void trim() {
        while (cachedBytes > MAX_CACHED_BYTES || cache.size() > MAX_ENTRIES) {
            var oldest = cache.pollFirstEntry();
            byte[] plain = oldest.getKey();
            byte[] gzip = oldest.getValue().gzip;
            cachedBytes -= plain.length;
            if (gzip != null && gzip != plain) cachedBytes -= gzip.length;
        }
    }

    private static final class Representation {
        private String etag;
        private byte[] gzip;
    }
}
