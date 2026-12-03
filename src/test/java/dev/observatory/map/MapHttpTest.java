package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

class MapHttpTest {
    private static final String API = "/api/v1/map";
    private static final String MATERIALS = "/api/v1/materials";
    private static final String ATLAS = "/api/v1/atlas";
    private static final String DIAGNOSTICS = "/api/v1/diagnostics";
    private static final String FRAME = "{\"schemaVersion\":1,\"dimensions\":[]}";
    private static final String CAPABILITIES = "/api/v1/capabilities";
    private static final String AIRSHIPS = "/api/v1/airships";
    private static final UUID SHIP = UUID.fromString("fa348f2c-0522-41a8-8877-3e4227c79840");
    private static final String DETAIL = AIRSHIPS + "/" + SHIP;
    private static final String TRAJECTORY = DETAIL + "/trajectory";
    private static final String NAME = DETAIL + "/name";

    @Test
    void mapDataRequiresTheSessionKeyInTheAuthorizationHeader() throws Exception {
        var frame = new AtomicReference<byte[]>();
        try (var map = MapHttp.start(0, frame::get); var client = HttpClient.newHttpClient()) {
            String key = key(map);
            assertTrue(key.matches("[A-Za-z0-9_-]{43}"));

            assertEquals(401, get(client, map, API, null).statusCode());
            assertEquals(401, get(client, map, API, key + "x").statusCode());
            assertEquals(404, get(client, map, API + "?key=" + key, null).statusCode());
            assertEquals(404, get(client, map, "/api/v1/%6dap", key).statusCode());
            assertEquals(404, get(client, map, CAPABILITIES, key).statusCode());
            assertEquals(503, get(client, map, API, key).statusCode());

            frame.set(FRAME.getBytes(StandardCharsets.UTF_8));
            var response = get(client, map, API, key);
            assertEquals(200, response.statusCode());
            assertEquals(FRAME, response.body());
            assertEquals("private, no-cache", response.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
            assertFalse(response.headers().firstValue("Access-Control-Allow-Origin").isPresent());
            assertFalse(response.headers().firstValue("Set-Cookie").isPresent());
        }
    }

    @Test
    void mapPartsRevalidateBeforeEncodingAndNegotiateCompression() throws Exception {
        String view = MapHttp.newKey();
        String terrain = API + "?part=terrain";
        byte[] data = utf8("{\"terrain\":\"" + "large cached tile ".repeat(5000) + "\"}");
        var reads = new AtomicInteger();
        var encoded = HttpPayload.lazy(() -> {
            reads.incrementAndGet();
            return data;
        });
        var published = new AtomicReference<>(new MapHttp.PublishedPart(1234, null));
        try (var map = MapHttp.builder(() -> payload(FRAME)).key(view)
                .parts(part -> part.equals(new MapHttp.PartQuery(MapHttp.FramePart.TERRAIN))
                        ? new MapHttp.PublishedPart(published.get().sampledAt(), encoded.get()) : null).start(0);
                var client = HttpClient.newHttpClient()) {
            var query = HttpRequest.newBuilder(uri(map, terrain)).timeout(Duration.ofSeconds(5));
            assertEquals(401, client.send(query.copy().header("If-None-Match", "*").build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(0, reads.get());
            assertEquals(404, get(client, map, terrain + "&part=markers", view).statusCode());
            assertEquals(503, get(client, map, API + "?part=models", view).statusCode());

            query.header("Authorization", "Bearer " + view);
            var gzip = client.send(query.copy().header("Accept-Encoding", "br, gzip").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, gzip.statusCode());
            assertEquals("gzip", gzip.headers().firstValue("Content-Encoding").orElseThrow());
            assertEquals("Accept-Encoding", gzip.headers().firstValue("Vary").orElseThrow());
            assertEquals("1234", gzip.headers().firstValue("X-Observatory-Sampled-At").orElseThrow());
            assertTrue(gzip.body().length < data.length / 10);
            try (var decoded = new GZIPInputStream(new ByteArrayInputStream(gzip.body()))) {
                assertArrayEquals(data, decoded.readAllBytes());
            }
            published.set(new MapHttp.PublishedPart(2234, null));
            var unchanged = client.send(query.copy().header("If-None-Match", gzip.headers().firstValue("ETag").orElseThrow()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(304, unchanged.statusCode());
            assertEquals(0, unchanged.body().length);
            assertEquals("2234", unchanged.headers().firstValue("X-Observatory-Sampled-At").orElseThrow());
            assertEquals(1, reads.get());

            var plain = client.send(query.copy().header("Accept-Encoding", "*;q=1, gzip;q=0").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, plain.statusCode());
            assertFalse(plain.headers().firstValue("Content-Encoding").isPresent());
            assertArrayEquals(data, plain.body());
            assertEquals(FRAME, get(client, map, API, view).body());
        }
    }

    @Test
    void mapPartsAcceptAnOptionalDimensionFilter() throws Exception {
        String view = MapHttp.newKey();
        var requested = new AtomicReference<MapHttp.PartQuery>();
        try (var map = MapHttp.builder(() -> payload(FRAME)).key(view).parts(part -> {
            requested.set(part);
            return new MapHttp.PublishedPart(1, payload("{\"dimension\":\"" + part.dimension() + "\"}"));
        }).start(0); var client = HttpClient.newHttpClient()) {
            String terrain = API + "?part=terrain&dimension=minecraft%3Athe_nether";
            assertEquals(401, get(client, map, terrain, null).statusCode());
            assertEquals(null, requested.get());

            assertEquals("{\"dimension\":\"minecraft:the_nether\"}", get(client, map, terrain, view).body());
            assertEquals(new MapHttp.PartQuery(MapHttp.FramePart.TERRAIN, "minecraft:the_nether"), requested.get());
            assertEquals(200, get(client, map, API + "?dimension=minecraft%3Aoverworld&part=models", view).statusCode());
            assertEquals(new MapHttp.PartQuery(MapHttp.FramePart.MODELS, "minecraft:overworld"), requested.get());
            assertEquals(new MapHttp.PartQuery(MapHttp.FramePart.MARKERS),
                    get(client, map, API + "?part=markers", view).statusCode() == 200 ? requested.get() : null);

            // The query shape is checked before the key, and the dimension value after it.
            for (String unknown : List.of("?dimension=minecraft%3Aoverworld", "?part=terrain&dimension=a&dimension=b",
                    "?part=terrain&radius=4", "?part=%74errain&dimension=minecraft%3Aoverworld", "?part=terrain&")) {
                assertEquals(404, get(client, map, API + unknown, null).statusCode(), unknown);
            }
            requested.set(null);
            for (String invalid : List.of("Overworld", "", "minecraft%3Aover%20world", "%E2%82", "minecraft:" + "a".repeat(260))) {
                assertEquals(400, get(client, map, API + "?part=terrain&dimension=" + invalid, view).statusCode(), invalid);
            }
            assertEquals(null, requested.get());
        }
    }

    @Test
    void restrictsOriginsAndServesOnlyTheNamedStaticAssets() throws Exception {
        try (var map = MapHttp.start(0, () -> null); var client = HttpClient.newHttpClient()) {
            String host = "127.0.0.1:" + map.port();
            assertTrue(rawGet(map.port(), "untrusted.example:" + map.port(), "").startsWith("HTTP/1.1 403"));
            assertTrue(rawGet(map.port(), host, "Origin: http://untrusted.example\r\n").startsWith("HTTP/1.1 403"));
            assertEquals("", rawGet(map.port(), host, "Content-Length: 16\r\n"));
            assertTrue(rawGet(map.port(), "localhost:" + map.port(), "").startsWith("HTTP/1.1 200"));
            assertTrue(rawGet(map.port(), host, "Origin: http://" + host + "\r\n").startsWith("HTTP/1.1 200"));

            var page = get(client, map, "/", null);
            assertEquals(200, page.statusCode());
            assertFalse(page.body().contains(key(map)));
            assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
            assertEquals(200, get(client, map, "/app.css", null).statusCode());
            assertEquals(200, get(client, map, "/app.js", null).statusCode());
            assertEquals(200, get(client, map, "/protocol.js", null).statusCode());
            assertEquals(200, get(client, map, "/feed.js", null).statusCode());
            assertEquals(200, get(client, map, "/camera.js", null).statusCode());
            assertEquals(200, get(client, map, "/overlay.js", null).statusCode());
            assertEquals(200, get(client, map, "/panels.js", null).statusCode());
            assertEquals(200, get(client, map, "/relief.js", null).statusCode());
            assertEquals(200, get(client, map, "/overhead.js", null).statusCode());
            assertEquals(200, get(client, map, "/airship-top.js", null).statusCode());
            assertEquals(404, get(client, map, "/observatory-map/index.html", null).statusCode());

            var post = HttpRequest.newBuilder(uri(map, API)).POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(405, client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void staticAssetsRevalidateWithContentTagsAndArriveCompressed() throws Exception {
        try (var map = MapHttp.start(0, () -> null); var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(uri(map, "/app.js")).timeout(Duration.ofSeconds(3));
            var plain = client.send(request.copy().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, plain.statusCode());
            assertEquals("no-cache", plain.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(plain.headers().firstValue("Content-Type").orElseThrow().startsWith("text/javascript"));
            assertFalse(plain.headers().firstValue("Content-Encoding").isPresent());
            String tag = plain.headers().firstValue("ETag").orElseThrow();
            assertTrue(tag.matches("\"[0-9a-f]{64}\""), tag);

            var gzip = client.send(request.copy().header("Accept-Encoding", "gzip").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals("gzip", gzip.headers().firstValue("Content-Encoding").orElseThrow());
            assertEquals("Accept-Encoding", gzip.headers().firstValue("Vary").orElseThrow());
            assertEquals("W/" + tag, gzip.headers().firstValue("ETag").orElseThrow());
            assertTrue(gzip.body().length < plain.body().length / 2);
            try (var decoded = new GZIPInputStream(new ByteArrayInputStream(gzip.body()))) {
                assertArrayEquals(plain.body(), decoded.readAllBytes());
            }

            var unchanged = client.send(request.copy().header("Accept-Encoding", "gzip")
                    .header("If-None-Match", "W/" + tag).build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(304, unchanged.statusCode());
            assertEquals(0, unchanged.body().length);
            assertEquals("no-cache", unchanged.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals(200, client.send(request.copy().header("If-None-Match", "\"stale\"").build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void keyedReadsArePrivateAndRevalidatedWhileErrorsAreNeverStored() throws Exception {
        String key = MapHttp.newKey();
        try (var map = MapHttp.builder(() -> payload(FRAME)).key(key).start(0); var client = HttpClient.newHttpClient()) {
            var denied = get(client, map, API, null);
            assertEquals(401, denied.statusCode());
            assertEquals("no-store", denied.headers().firstValue("Cache-Control").orElseThrow());
            assertFalse(denied.body().contains(key));
            assertEquals("no-store", get(client, map, "/missing", key).headers().firstValue("Cache-Control").orElseThrow());

            var frame = get(client, map, API, key);
            assertEquals("private, no-cache", frame.headers().firstValue("Cache-Control").orElseThrow());
            String tag = frame.headers().firstValue("ETag").orElseThrow();
            assertEquals(HttpPayload.of(utf8(FRAME)).etag(), tag);
            assertFalse(tag.contains(key));

            var request = HttpRequest.newBuilder(uri(map, API)).timeout(Duration.ofSeconds(3)).header("If-None-Match", tag);
            assertEquals(401, client.send(request.copy().header("Authorization", "Bearer " + key + "x").build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            var unchanged = client.send(request.header("Authorization", "Bearer " + key).build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(304, unchanged.statusCode());
            assertEquals("private, no-cache", unchanged.headers().firstValue("Cache-Control").orElseThrow());
        }
    }

    @Test
    void keepsReadConnectionsOpenWithoutHoldingWorkerThreads() throws Exception {
        String key = MapHttp.newKey();
        try (var map = MapHttp.builder(() -> payload(FRAME)).key(key).start(0)) {
            String host = "Host: 127.0.0.1:" + map.port() + "\r\n";
            var idle = new ArrayList<RawConnection>();
            try {
                // Hold more idle connections than the listener has worker threads.
                for (int i = 0; i < 8; i++) {
                    var connection = new RawConnection(map.port());
                    idle.add(connection);
                    var page = connection.exchange("GET /app.css HTTP/1.1\r\n" + host + "\r\n");
                    assertEquals(200, page.status());
                    assertEquals(null, page.header("Connection"));
                    var frame = connection.exchange("GET /api/v1/map HTTP/1.1\r\n" + host
                            + "Authorization: Bearer " + key + "\r\n\r\n");
                    assertEquals(200, frame.status());
                    assertEquals(FRAME, frame.text());
                    var unchanged = connection.exchange("GET /api/v1/map HTTP/1.1\r\n" + host
                            + "Authorization: Bearer " + key + "\r\nIf-None-Match: " + frame.header("ETag") + "\r\n\r\n");
                    assertEquals(304, unchanged.status());
                }
                try (var client = HttpClient.newHttpClient()) {
                    assertEquals(200, get(client, map, API, key).statusCode());
                }
                for (var connection : idle) {
                    assertEquals(200, connection.exchange("GET / HTTP/1.1\r\n" + host + "\r\n").status());
                }
            } finally {
                for (var connection : idle) connection.close();
            }
        }
    }

    @Test
    void smallResponsesOnAKeptAliveConnectionAreNotHeldForADelayedAcknowledgement() throws Exception {
        // The listener writes headers and body separately. With Nagle's algorithm the body waits for
        // the client's delayed ACK of the headers: at least 40 ms per response on a reused connection.
        String key = MapHttp.newKey();
        String body = "{\"schemaVersion\":1,\"dimensions\":[],\"padding\":\"" + "x".repeat(16_000) + "\"}";
        try (var map = MapHttp.builder(() -> payload(body)).key(key).start(0);
                var connection = new RawConnection(map.port())) {
            String request = "GET /api/v1/map HTTP/1.1\r\nHost: 127.0.0.1:" + map.port() + "\r\nAuthorization: Bearer "
                    + key + "\r\n\r\n";
            assertEquals(200, connection.exchange(request).status());
            var millis = new ArrayList<Double>();
            for (int i = 0; i < 7; i++) {
                long started = System.nanoTime();
                assertEquals(body, connection.exchange(request).text());
                millis.add((System.nanoTime() - started) / 1e6);
            }
            millis.sort(null);
            assertTrue(millis.get(3) < 30, "median kept-alive response took " + millis.get(3) + " ms: " + millis);
        }
    }

    @Test
    void requestsWithABodyNeverShareTheirConnection() throws Exception {
        String manage = MapHttp.newKey();
        var editing = new MapHttp.AirshipEditing(manage, (id, name) -> utf8("{\"id\":\"" + id + "\"}"));
        try (var map = MapHttp.builder(() -> payload(FRAME)).telemetry(new Fixture(), null).editing(editing).start(0)) {
            String host = "Host: 127.0.0.1:" + map.port() + "\r\n";
            String body = "{\"name\":\"Cloud Skipper\"}";
            try (var connection = new RawConnection(map.port())) {
                var renamed = connection.exchange("POST " + NAME + " HTTP/1.1\r\n" + host + "Authorization: Bearer " + manage
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
                assertEquals(200, renamed.status());
                assertEquals("close", renamed.header("Connection"));
                assertEquals("no-store", renamed.header("Cache-Control"));
                assertTrue(connection.closedByServer());
            }
            try (var connection = new RawConnection(map.port())) {
                var denied = connection.exchange("POST " + NAME + " HTTP/1.1\r\n" + host
                        + "Origin: http://untrusted.example\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
                assertEquals(403, denied.status());
                assertTrue(connection.closedByServer());
            }
        }
    }

    @Test
    void closingTheMapReleasesItsListenerAndSessionsUseDifferentKeys() throws Exception {
        int port;
        String previousKey;
        try (var map = MapHttp.start(0, () -> null)) {
            port = map.port();
            previousKey = key(map);
        }
        assertThrows(IOException.class, () -> rawGet(port, "127.0.0.1:" + port, ""));
        try (var map = MapHttp.start(0, () -> null)) {
            assertNotEquals(previousKey, key(map));
        }
    }

    @Test
    void restoringTheMapKeepsCredentialsAndPortButIdentifiesEachRunningListener() throws Exception {
        String key = MapHttp.newKey();
        int port;
        String run;
        try (var client = HttpClient.newHttpClient()) {
            try (var map = MapHttp.builder(() -> null).telemetry(new Fixture(), null).key(key).start(0)) {
                port = map.port();
                assertEquals(key, key(map));
                var denied = get(client, map, API, null);
                assertEquals(401, denied.statusCode());
                assertTrue(denied.headers().firstValue("X-Observatory-Run").isEmpty());
                var waiting = get(client, map, API, key);
                assertEquals(503, waiting.statusCode());
                run = waiting.headers().firstValue("X-Observatory-Run").orElseThrow();
                UUID.fromString(run);
            }
            try (var map = MapHttp.builder(() -> payload(FRAME)).telemetry(new Fixture(), null).key(key).start(port)) {
                assertEquals(key, key(map));
                assertEquals(port, map.port());
                var fresh = get(client, map, API, key);
                assertEquals(200, fresh.statusCode());
                assertNotEquals(run, fresh.headers().firstValue("X-Observatory-Run").orElseThrow());
            }
        }
    }

    @Test
    void telemetryCredentialsHaveTheirOwnScopeWhileMapSessionsCanReadAllRoutes() throws Exception {
        String stableToken = "flow_key-" + "a".repeat(23);
        var data = new Fixture();
        var materials = new AtomicReference<byte[]>();
        try (var map = MapHttp.builder(() -> payload(FRAME)).materials(MapHttp.payloads(materials::get))
                .telemetry(data, stableToken).start(0);
                var client = HttpClient.newHttpClient()) {
            var unauthorized = get(client, map, CAPABILITIES, null);
            assertEquals(401, unauthorized.statusCode());
            assertEquals("Bearer", unauthorized.headers().firstValue("WWW-Authenticate").orElseThrow());
            assertEquals(401, get(client, map, DETAIL, stableToken + "x").statusCode());
            assertEquals(401, get(client, map, API, stableToken).statusCode());
            assertEquals(200, get(client, map, API, key(map)).statusCode());
            assertEquals(401, get(client, map, MATERIALS, null).statusCode());
            assertEquals(401, get(client, map, MATERIALS, stableToken).statusCode());
            assertEquals(404, get(client, map, MATERIALS + "?state=minecraft:stone", key(map)).statusCode());
            assertEquals(503, get(client, map, MATERIALS, key(map)).statusCode());
            String atlas = "{\"schemaVersion\":1,\"materials\":{},\"textures\":[]}";
            materials.set(utf8(atlas));
            var materialResponse = get(client, map, MATERIALS, key(map));
            assertEquals(200, materialResponse.statusCode());
            assertEquals(atlas, materialResponse.body());
            assertEquals("private, no-cache", materialResponse.headers().firstValue("Cache-Control").orElseThrow());
            assertFalse(map.url().contains(stableToken));
            assertFalse(get(client, map, "/", null).body().contains(stableToken));

            for (String key : new String[]{key(map), stableToken}) {
                var capabilities = get(client, map, CAPABILITIES, key);
                assertEquals(200, capabilities.statusCode());
                assertEquals("{\"apiVersion\":1}", capabilities.body());
                assertEquals("private, no-cache", capabilities.headers().firstValue("Cache-Control").orElseThrow());
                assertFalse(capabilities.headers().firstValue("Access-Control-Allow-Origin").isPresent());
                assertEquals(200, get(client, map, AIRSHIPS, key).statusCode());
                assertEquals("{\"airship\":\"" + SHIP + "\"}", get(client, map, DETAIL, key).body());
                assertEquals("{\"samples\":[]}", get(client, map, TRAJECTORY, key).body());
            }
        }
    }

    @Test
    void telemetryRevalidatesAndCompressesLikeMapData() throws Exception {
        String token = "t".repeat(32);
        var data = new Fixture();
        var list = payload("{\"airships\":[" + "{\"name\":\"Cloud Skipper\"},".repeat(600) + "{}]}");
        data.airshipList.set(list);
        try (var map = MapHttp.builder(() -> null).telemetry(data, token).start(0); var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(uri(map, AIRSHIPS)).timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + token);
            var first = client.send(request.copy().header("Accept-Encoding", "gzip").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, first.statusCode());
            assertEquals("gzip", first.headers().firstValue("Content-Encoding").orElseThrow());
            assertEquals("W/" + list.etag(), first.headers().firstValue("ETag").orElseThrow());
            assertTrue(first.headers().firstValue("X-Observatory-Run").isPresent());
            try (var decoded = new GZIPInputStream(new ByteArrayInputStream(first.body()))) {
                assertArrayEquals(list.bytes(), decoded.readAllBytes());
            }

            // A republished capture with the same content keeps its validator for every credential.
            data.airshipList.set(HttpPayload.of(list.bytes().clone()));
            for (String key : List.of(token, key(map))) {
                var unchanged = client.send(HttpRequest.newBuilder(uri(map, AIRSHIPS)).timeout(Duration.ofSeconds(3))
                        .header("Authorization", "Bearer " + key).header("If-None-Match", list.etag()).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(304, unchanged.statusCode());
                assertEquals(0, unchanged.body().length);
            }
            data.airshipList.set(payload("{\"airships\":[]}"));
            assertEquals(200, client.send(request.copy().header("If-None-Match", list.etag()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            var detail = get(client, map, DETAIL, token);
            assertEquals("\"" + HexFormat.of().formatHex(HttpPayload.sha256(detail.body().getBytes(StandardCharsets.UTF_8)))
                    + "\"", detail.headers().firstValue("ETag").orElseThrow());
        }
    }

    @Test
    void telemetryRequiresAnExactLoopbackRouteAndReportsUnavailableData() throws Exception {
        var data = new Fixture();
        data.airshipList.set(null);
        try (var map = MapHttp.builder(() -> null).telemetry(data, null).start(0); var client = HttpClient.newHttpClient()) {
            String key = key(map);
            assertEquals(401, get(client, map, AIRSHIPS, "a".repeat(32)).statusCode());
            var waiting = get(client, map, AIRSHIPS, key);
            assertEquals(503, waiting.statusCode());
            assertEquals("2", waiting.headers().firstValue("Retry-After").orElseThrow());
            String missing = AIRSHIPS + "/00000000-0000-0000-0000-000000000000";
            assertEquals(404, get(client, map, missing, key).statusCode());
            assertEquals(404, get(client, map, missing + "/trajectory", key).statusCode());
            assertEquals(404, get(client, map, AIRSHIPS + "/1-2-3-4-5", key).statusCode());
            assertEquals(404, get(client, map, AIRSHIPS + "/" + SHIP.toString().toUpperCase(Locale.ROOT), key).statusCode());
            assertEquals(404, get(client, map, DETAIL + "/", key).statusCode());
            assertEquals(404, get(client, map, DETAIL + "/%74rajectory", key).statusCode());
            assertEquals(404, get(client, map, TRAJECTORY + "?key=" + key, null).statusCode());

            // since= is the only accepted trajectory query. Its value is validated after authorization.
            assertEquals(401, get(client, map, TRAJECTORY + "?since=12", null).statusCode());
            assertEquals(404, get(client, map, TRAJECTORY + "?since=12&limit=4", key).statusCode());
            assertEquals(404, get(client, map, DETAIL + "?since=12", key).statusCode());
            assertEquals(404, get(client, map, missing + "/trajectory?since=12", key).statusCode());
            for (String invalid : List.of("", "-1", "01", "1.5", "abc", "%31", "99999999999999999999", "9223372036854775808")) {
                assertEquals(400, get(client, map, TRAJECTORY + "?since=" + invalid, key).statusCode(), invalid);
            }
            var delta = get(client, map, TRAJECTORY + "?since=9223372036854775807", key);
            assertEquals(200, delta.statusCode());
            assertEquals("{\"since\":9223372036854775807}", delta.body());
            assertEquals("{\"since\":0}", get(client, map, TRAJECTORY + "?since=0", key).body());

            var wrongOrigin = HttpRequest.newBuilder(uri(map, CAPABILITIES)).header("Authorization", "Bearer " + key)
                    .header("Origin", "https://untrusted.example").build();
            assertEquals(403, client.send(wrongOrigin, HttpResponse.BodyHandlers.discarding()).statusCode());
            var duplicateCredentials = HttpRequest.newBuilder(uri(map, CAPABILITIES))
                    .headers("Authorization", "Bearer " + key, "Authorization", "Bearer " + key).build();
            assertEquals(401, client.send(duplicateCredentials, HttpResponse.BodyHandlers.discarding()).statusCode());

            var post = HttpRequest.newBuilder(uri(map, AIRSHIPS)).header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(405, client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void renamingRequiresThePrivateManagementKeyAndAnExactJsonPost() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        String telemetry = "t".repeat(32);
        String validBody = "{\"name\":\"Cloud Skipper\"}";
        String renamed = "{\"id\":\"" + SHIP + "\",\"name\":\"Cloud Skipper\"}";
        var saved = new AtomicReference<String>();
        var editing = new MapHttp.AirshipEditing(manage, (id, name) -> {
            if (!SHIP.equals(id)) return null;
            saved.set(name);
            return utf8(renamed);
        });
        try (var map = MapHttp.builder(() -> payload(FRAME)).telemetry(new Fixture(), telemetry).key(view).editing(editing)
                .start(0);
                var client = HttpClient.newHttpClient()) {
            assertEquals(map.url() + "&manage=" + manage, map.managementUrl());
            assertFalse(map.url().contains(manage));
            assertFalse(editing.toString().contains(manage));
            assertEquals(401, get(client, map, API, manage).statusCode());
            assertEquals(401, get(client, map, CAPABILITIES, manage).statusCode());
            assertEquals("POST", get(client, map, NAME, manage).headers().firstValue("Allow").orElseThrow());
            for (String key : List.of(view, telemetry, "invalid")) {
                assertEquals(401, rename(client, map, NAME, key, "application/json", validBody).statusCode());
            }
            var wrongOrigin = HttpRequest.newBuilder(uri(map, NAME)).header("Authorization", "Bearer " + manage)
                    .header("Content-Type", "application/json").header("Origin", "https://untrusted.example")
                    .POST(HttpRequest.BodyPublishers.ofString(validBody)).build();
            assertEquals(403, client.send(wrongOrigin, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(404, rename(client, map, NAME + "?name=other", manage, "application/json", validBody).statusCode());
            assertEquals(415, rename(client, map, NAME, manage, "text/plain", validBody).statusCode());
            assertEquals(413, rename(client, map, NAME, manage, "application/json", "x".repeat(1025)).statusCode());
            for (String invalid : List.of("", "{}", "{\"name\":7}", "{\"name\":\"A\",\"name\":\"B\"}",
                    "{name:\"A\"}", validBody + "{}", "{\"name\":\"A\"", "{\"name\":null}")) {
                assertEquals(400, rename(client, map, NAME, manage, "application/json", invalid).statusCode());
            }
            assertEquals(404, rename(client, map, AIRSHIPS + "/00000000-0000-0000-0000-000000000000/name",
                    manage, "application/json", validBody).statusCode());
            assertEquals(null, saved.get());

            var result = rename(client, map, NAME, manage, "application/json; charset=utf-8", validBody);
            assertEquals(200, result.statusCode());
            assertEquals(renamed, result.body());
            assertEquals("Cloud Skipper", saved.get());
            assertEquals(200, rename(client, map, NAME, manage, "application/json", "{\"name\":\"\"}").statusCode());
            assertEquals("", saved.get());
        }
    }

    @Test
    void archiveRequiresMapAuthorizationBeforeReadingOrRevalidating() throws Exception {
        String telemetryToken = "a".repeat(32);
        String tag = "\"" + "f".repeat(64) + "\"";
        var atlas = new AtomicReference<MapAtlas.Snapshot>();
        try (var map = MapHttp.builder(() -> payload(FRAME)).atlas(atlas::get).telemetry(new Fixture(), telemetryToken)
                .start(0);
                var client = HttpClient.newHttpClient()) {
            String key = key(map);
            assertEquals(401, get(client, map, ATLAS, null).statusCode());
            assertEquals(401, get(client, map, ATLAS, telemetryToken).statusCode());
            assertEquals(404, get(client, map, ATLAS + "?tile=0", key).statusCode());
            assertEquals(503, get(client, map, ATLAS, key).statusCode());

            atlas.set(new MapAtlas.Snapshot(utf8(FRAME), tag));
            var first = get(client, map, ATLAS, key);
            assertEquals(200, first.statusCode());
            assertEquals(FRAME, first.body());
            assertEquals(tag, first.headers().firstValue("ETag").orElseThrow());
            assertEquals("private, no-cache", first.headers().firstValue("Cache-Control").orElseThrow());

            var request = HttpRequest.newBuilder(uri(map, ATLAS)).timeout(Duration.ofSeconds(3))
                    .header("If-None-Match", tag);
            assertEquals(401, client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            var unchanged = client.send(request.header("Authorization", "Bearer " + key).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(304, unchanged.statusCode());
            assertEquals("", unchanged.body());
            assertEquals(tag, unchanged.headers().firstValue("ETag").orElseThrow());
        }
    }

    @Test
    void atlasPagingValidatesTheScopeBeforeReadingAndSharesMapAuthorization() throws Exception {
        String view = MapHttp.newKey();
        String telemetry = "t".repeat(32);
        String dimension = "minecraft:overworld";
        String index = "/api/v1/atlas-index?dimension=minecraft%3Aoverworld";
        String region = "/api/v1/atlas-region?dimension=minecraft%3Aoverworld&x=-32&z=64";
        var loaded = new AtomicReference<MapDetail.Query>();
        var tag = "\"atlas-region\"";
        var snapshot = new MapAtlas.Snapshot(utf8(FRAME), tag);
        var atlas = new MapHttp.SavedAtlas(requested -> {
            assertEquals(dimension, requested);
            return snapshot;
        }, query -> {
            loaded.set(query);
            return snapshot;
        });
        try (var map = MapHttp.builder(() -> payload(FRAME)).telemetry(new Fixture(), telemetry).key(view).archive(atlas)
                .start(0);
                var client = HttpClient.newHttpClient()) {
            assertEquals(401, get(client, map, index, telemetry).statusCode());
            assertEquals(401, get(client, map, region, null).statusCode());
            assertEquals(400, get(client, map, index + "&x=0", view).statusCode());
            assertEquals(400, get(client, map, region.replace("-32", "-31"), view).statusCode());
            assertEquals(400, get(client, map, region + "&x=-32", view).statusCode());
            assertEquals(400, get(client, map, region.replace("-32", "-1875040"), view).statusCode());
            assertEquals(null, loaded.get());

            assertEquals(200, get(client, map, index, view).statusCode());
            var result = get(client, map, region, view);
            assertEquals(200, result.statusCode());
            assertEquals(tag, result.headers().firstValue("ETag").orElseThrow());
            assertTrue(result.headers().firstValue("X-Observatory-Run").isPresent());
            assertEquals(new MapDetail.Query(dimension, -32, 64, 32), loaded.get());

            var revalidate = HttpRequest.newBuilder(uri(map, region)).timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + view).header("If-None-Match", tag).build();
            assertEquals(304, client.send(revalidate, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(200, get(client, map, region.replace("-32", "-1875008"), view).statusCode());
            assertEquals(new MapDetail.Query(dimension, -1875008, 64, 32), loaded.get());
        }
    }

    @Test
    void diagnosticsRequireMapAuthorizationAndAnExactBoundedScope() throws Exception {
        String telemetryToken = "a".repeat(32);
        String scope = DIAGNOSTICS + "?dimension=minecraft%3Aoverworld&x=-16&z=12&layers=";
        var latest = new AtomicReference<MapDiagnostics.Query>();
        var diagnostics = new AtomicReference<byte[]>();
        try (var map = MapHttp.builder(() -> payload(FRAME)).diagnostics(query -> {
            latest.set(query);
            var frame = diagnostics.get();
            return frame == null ? null : HttpPayload.of(frame);
        }).telemetry(new Fixture(), telemetryToken).start(0); var client = HttpClient.newHttpClient()) {
            String key = key(map);
            assertEquals(401, get(client, map, DIAGNOSTICS, null).statusCode());
            assertEquals(401, get(client, map, scope + "mobs", telemetryToken).statusCode());
            assertTrue(latest.get() == null);
            for (String invalid : new String[]{DIAGNOSTICS, scope + "other", scope + "mobs&x=24",
                    scope.replace("z=12", "extra=12") + "mobs", scope.replace("z=12", "z=30000000") + "mobs",
                    scope.replace("minecraft%3Aoverworld", "overworld") + "mobs"}) {
                assertEquals(400, get(client, map, invalid, key).statusCode(), invalid);
            }
            assertTrue(latest.get() == null);

            var waiting = get(client, map, scope + "mobs%2Cstructures", key);
            assertEquals(503, waiting.statusCode());
            assertEquals("1", waiting.headers().firstValue("Retry-After").orElseThrow());
            var query = latest.get();
            assertEquals("minecraft:overworld", query.dimension().toString());
            assertEquals(-16, query.x());
            assertEquals(12, query.z());
            assertTrue(query.mobs());
            assertTrue(query.structures());

            String frame = "{\"schemaVersion\":1,\"mobs\":[],\"structures\":[]}";
            diagnostics.set(utf8(frame));
            var response = get(client, map, scope + "structures", key);
            assertEquals(200, response.statusCode());
            assertEquals(frame, response.body());
            assertEquals("private, no-cache", response.headers().firstValue("Cache-Control").orElseThrow());
            assertFalse(latest.get().mobs());
            assertTrue(latest.get().structures());
            assertEquals(404, get(client, map, scope.replace("diagnostics", "%64iagnostics") + "mobs", key).statusCode());
        }
    }

    @Test
    void liveRoutesAnswerWhileSavedDetailBuildsAreBlocked() throws Exception {
        String key = MapHttp.newKey();
        var release = new java.util.concurrent.CountDownLatch(1);
        var entered = new java.util.concurrent.Semaphore(0);
        var detailSource = new MapHttp.SavedDetail(scope -> {
            entered.release();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return new MapDetail.View(scope, List.of(), 0, 0);
        }, views -> payload("{}"), dimension -> null);
        var markers = new MapHttp.PublishedPart(1, payload("{\"markers\":[]}"));
        try (var map = MapHttp.builder(() -> payload(FRAME)).key(key).detail(detailSource)
                .materials(() -> {
                    entered.release();
                    try {
                        release.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return payload("{}");
                })
                .parts(part -> markers).telemetry(new Fixture(), null)
                .diagnostics(query -> payload("{\"mobs\":[]}")).start(0);
                var client = HttpClient.newHttpClient()) {
            var pending = new ArrayList<java.util.concurrent.CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 3; i++) {
                pending.add(client.sendAsync(HttpRequest.newBuilder(uri(map, "/api/v1/detail?dimension=minecraft%3Aoverworld&x="
                        + i + "&z=0")).header("Authorization", "Bearer " + key).build(), HttpResponse.BodyHandlers.ofString()));
            }
            pending.add(client.sendAsync(HttpRequest.newBuilder(uri(map, MATERIALS)).header("Authorization", "Bearer " + key)
                    .build(), HttpResponse.BodyHandlers.ofString()));
            // Every build worker is now waiting on the blocked source.
            assertTrue(entered.tryAcquire(2, 5, java.util.concurrent.TimeUnit.SECONDS));

            long started = System.nanoTime();
            assertEquals(200, get(client, map, API + "?part=markers", key).statusCode());
            assertEquals(200, get(client, map, AIRSHIPS, key).statusCode());
            assertEquals(200, get(client, map, TRAJECTORY, key).statusCode());
            assertEquals(200, get(client, map, API, key).statusCode());
            assertEquals(200, get(client, map, DIAGNOSTICS + "?dimension=minecraft%3Aoverworld&x=0&z=0&layers=mobs", key)
                    .statusCode());
            assertEquals(200, get(client, map, "/app.js", null).statusCode());
            assertTrue(System.nanoTime() - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(2));
            assertTrue(pending.stream().noneMatch(java.util.concurrent.CompletableFuture::isDone));

            release.countDown();
            for (var response : pending) assertEquals(200, response.get(5, java.util.concurrent.TimeUnit.SECONDS).statusCode());
        }
    }

    @Test
    void savedDetailAndScopedMaterialsShareMapPermissionsAndScope() throws Exception {
        String scoped = "?dimension=minecraft%3Aoverworld&x=-8&z=20";
        String detail = "/api/v1/detail";
        String telemetryToken = "a".repeat(32);
        var query = new MapDetail.Query("minecraft:overworld", -8, 20);
        var published = new AtomicReference<MapDetail.View>();
        var accessed = new AtomicReference<MapDetail.Query>();
        var materialViews = new AtomicReference<List<MapDetail.View>>();
        var detailSource = new MapHttp.SavedDetail(scope -> {
            accessed.set(scope);
            return published.get();
        }, views -> {
            materialViews.set(List.copyOf(views));
            return payload("scoped materials");
        }, dimension -> new MapAtlas.Snapshot(
                utf8("{\"schemaVersion\":1,\"dimension\":\"" + dimension + "\",\"tiles\":[[-8,20]]}"), "\"detail-index\""));
        try (var map = MapHttp.builder(() -> payload(FRAME)).materials(() -> payload("live materials"))
                .telemetry(new Fixture(), telemetryToken).key(MapHttp.newKey()).detail(detailSource).start(0);
                var client = HttpClient.newHttpClient()) {
            String key = key(map);
            assertEquals(401, get(client, map, detail + scoped, null).statusCode());
            assertEquals(401, get(client, map, MATERIALS + scoped, telemetryToken).statusCode());
            assertEquals(400, get(client, map, detail + scoped + "&radius=64", key).statusCode());
            assertEquals(400, get(client, map, detail + scoped.replace("x=-8", "x=1875001"), key).statusCode());
            assertTrue(accessed.get() == null);
            assertEquals(503, get(client, map, detail + scoped, key).statusCode());
            assertEquals(query, accessed.get());

            published.set(new MapDetail.View(query, List.of(), 0, 0));
            var first = get(client, map, detail + scoped, key);
            assertEquals(200, first.statusCode());
            assertEquals("{\"schemaVersion\":1,\"dimension\":\"minecraft:overworld\",\"x\":-8,\"z\":20,\"tiles\":[]}", first.body());
            var conditional = HttpRequest.newBuilder(uri(map, detail + scoped)).timeout(Duration.ofSeconds(3))
                    .header("If-None-Match", first.headers().firstValue("ETag").orElseThrow());
            assertEquals(401, client.send(conditional.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(304, client.send(conditional.header("Authorization", "Bearer " + key).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals("scoped materials", get(client, map, MATERIALS + scoped, key).body());
            assertEquals("live materials", get(client, map, MATERIALS, key).body());

            String index = "/api/v1/detail-index?dimension=minecraft%3Aoverworld";
            assertEquals(401, get(client, map, index, telemetryToken).statusCode());
            assertEquals(400, get(client, map, index + "&x=0", key).statusCode());
            assertEquals("{\"schemaVersion\":1,\"dimension\":\"minecraft:overworld\",\"tiles\":[[-8,20]]}", get(client, map, index, key).body());
            var indexCheck = HttpRequest.newBuilder(uri(map, index)).timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + key).header("If-None-Match", "\"detail-index\"").build();
            assertEquals(304, client.send(indexCheck, HttpResponse.BodyHandlers.discarding()).statusCode());

            assertEquals(400, get(client, map, detail + scoped + "&size=8", key).statusCode());
            String aligned = scoped.replace("z=20", "z=16") + "&size=8";
            assertEquals(200, get(client, map, detail + aligned, key).statusCode());
            assertEquals(new MapDetail.Query("minecraft:overworld", -8, 16, 8), accessed.get());
            assertEquals(200, get(client, map, detail + aligned + "&profile=surface", key).statusCode());
            assertEquals(new MapDetail.Query("minecraft:overworld", -8, 16, 8, true), accessed.get());
            assertEquals(400, get(client, map, detail + aligned + "&profile=full", key).statusCode());

            String multiple = MATERIALS + "?dimension=minecraft%3Aoverworld&regions=";
            assertEquals(401, get(client, map, multiple + "-8:16,0:16", telemetryToken).statusCode());
            assertEquals(400, get(client, map, multiple + "-8:20,0:16", key).statusCode());
            assertEquals(400, get(client, map, multiple + "0:0,".repeat(8) + "0:0", key).statusCode());
            assertEquals("scoped materials", get(client, map, multiple + "-8:16,0:16,-8:16", key).body());
            assertEquals(2, materialViews.get().size());
            assertEquals("scoped materials", get(client, map, multiple + "-8:16,0:16&profile=surface", key).body());
            assertEquals(new MapDetail.Query("minecraft:overworld", 0, 16, 8, true), accessed.get());
        }
    }

    @Test
    void startupRejectsMalformedTelemetryConfigurationWithoutEchoingIt() {
        for (String malformed : new String[]{"", "too-short", "a".repeat(129), "secret-" + ".".repeat(28)}) {
            var failure = assertThrows(IOException.class,
                    () -> MapHttp.builder(() -> null).telemetry(new Fixture(), malformed).start(0));
            assertEquals("OBSERVATORY_TELEMETRY_TOKEN must contain 32 to 128 base64url characters.", failure.getMessage());
        }
    }

    private static HttpResponse<String> get(HttpClient client, MapHttp map, String path, String key) throws Exception {
        var request = HttpRequest.newBuilder(uri(map, path)).timeout(Duration.ofSeconds(3));
        if (key != null) request.header("Authorization", "Bearer " + key);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> rename(HttpClient client, MapHttp map, String path, String key,
            String contentType, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri(map, path)).timeout(Duration.ofSeconds(3))
                .header("Authorization", "Bearer " + key).header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(MapHttp map, String path) { return URI.create("http://127.0.0.1:" + map.port() + path); }

    private static String key(MapHttp map) { return URI.create(map.url()).getFragment().substring("key=".length()); }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static HttpPayload payload(String value) { return HttpPayload.of(utf8(value)); }

    private static final class Fixture implements MapHttp.Telemetry {
        final AtomicReference<HttpPayload> airshipList = new AtomicReference<>(payload("{\"airships\":[]}"));

        @Override public HttpPayload capabilities() { return payload("{\"apiVersion\":1}"); }

        @Override public HttpPayload airships() { return airshipList.get(); }

        @Override public HttpPayload airship(UUID id) {
            return SHIP.equals(id) ? payload("{\"airship\":\"" + id + "\"}") : null;
        }

        @Override public HttpPayload trajectory(UUID id, long since) {
            return SHIP.equals(id) ? payload("{\"since\":" + since + "}") : null;
        }

        @Override public HttpPayload trajectory(UUID id) {
            return SHIP.equals(id) ? payload("{\"samples\":[]}") : null;
        }
    }

    /** One HTTP/1.1 connection that sends requests in turn and reads fixed-length responses. */
    private static final class RawConnection implements AutoCloseable {
        private final Socket socket = new Socket();
        private final java.io.InputStream input;

        RawConnection(int port) throws IOException {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            socket.setSoTimeout(3000);
            input = new java.io.BufferedInputStream(socket.getInputStream());
        }

        RawResponse exchange(String request) throws IOException {
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            var head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                int next = input.read();
                if (next < 0) throw new IOException("Connection closed after: " + head);
                head.append((char) next);
            }
            var lines = head.toString().split("\r\n");
            int status = Integer.parseInt(lines[0].split(" ")[1]);
            var headers = new java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) headers.put(lines[i].substring(0, colon).strip(), lines[i].substring(colon + 1).strip());
            }
            int length = Integer.parseInt(headers.getOrDefault("Content-Length", "0"));
            byte[] body = input.readNBytes(length);
            if (body.length != length) throw new IOException("Truncated response body");
            return new RawResponse(status, headers, body);
        }

        boolean closedByServer() throws IOException { return input.read() < 0; }

        @Override public void close() throws IOException { socket.close(); }
    }

    private record RawResponse(int status, java.util.Map<String, String> headers, byte[] body) {
        String header(String name) { return headers.get(name); }
        String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    private static String rawGet(int port, String host, String extraHeaders) throws IOException {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            socket.setSoTimeout(3000);
            String request = "GET / HTTP/1.1\r\nHost: " + host + "\r\n" + extraHeaders + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
