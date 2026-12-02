package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

class HttpPayloadTest {
    @Test
    void rebuiltPayloadsWithTheSameBytesKeepTheirValidator() {
        byte[] first = "{\"tiles\":[1,2,3]}".getBytes(StandardCharsets.UTF_8);
        var original = HttpPayload.of(first);
        var rebuilt = HttpPayload.of(first.clone());
        assertEquals(original.etag(), rebuilt.etag());
        assertTrue(original.etag().matches("\"[0-9a-f]{64}\""));
        assertNotEquals(original.etag(), HttpPayload.of("{\"tiles\":[1,2]}".getBytes(StandardCharsets.UTF_8)).etag());
    }

    @Test
    void compressesLargeBodiesOnceAndLeavesSmallOrIncompressibleBodiesAlone() throws IOException {
        byte[] large = "repeated terrain ".repeat(2000).getBytes(StandardCharsets.UTF_8);
        var payload = HttpPayload.of(large);
        byte[] gzip = payload.gzip();
        assertSame(gzip, payload.gzip());
        assertTrue(gzip.length < large.length / 10);
        try (var decoded = new GZIPInputStream(new ByteArrayInputStream(gzip))) {
            assertArrayEquals(large, decoded.readAllBytes());
        }

        var small = HttpPayload.of("{}".getBytes(StandardCharsets.UTF_8));
        assertSame(small.bytes(), small.gzip());
        byte[] noise = new byte[HttpPayload.MIN_GZIP_BYTES * 2];
        new java.util.Random(7).nextBytes(noise);
        var random = HttpPayload.of(noise);
        assertSame(random.bytes(), random.gzip());
    }

    @Test
    void deferredPayloadsEncodeOnlyOnceAcrossRequests() {
        var encodes = new AtomicInteger();
        var lazy = HttpPayload.lazy(() -> {
            encodes.incrementAndGet();
            return "{}".getBytes(StandardCharsets.UTF_8);
        });
        assertEquals(0, encodes.get());
        assertSame(lazy.get(), lazy.get());
        assertEquals(1, encodes.get());
    }

    @Test
    void negotiatesGzipOnlyWhenTheClientAcceptsIt() {
        assertTrue(HttpPayload.acceptsGzip(List.of("br, gzip")));
        assertTrue(HttpPayload.acceptsGzip(List.of("identity", "GZIP;q=0.5")));
        assertTrue(HttpPayload.acceptsGzip(List.of("*")));
        assertFalse(HttpPayload.acceptsGzip(null));
        assertFalse(HttpPayload.acceptsGzip(List.of("br")));
        assertFalse(HttpPayload.acceptsGzip(List.of("*;q=1, gzip;q=0")));
        assertFalse(HttpPayload.acceptsGzip(List.of("gzip;q=nope")));
        assertFalse(HttpPayload.acceptsGzip(List.of("gzip;level=1")));
    }

    @Test
    void suppliedValidatorsMustBeStrongQuotedTags() {
        assertThrows(IllegalArgumentException.class, () -> HttpPayload.of(new byte[0], "W/\"weak\""));
        assertThrows(IllegalArgumentException.class, () -> HttpPayload.of(new byte[0], "bare"));
        assertEquals("\"fixed\"", HttpPayload.of(new byte[0], "\"fixed\"").etag());
    }
}
