package dev.observatory.map;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** A loopback-only HTTP endpoint for immutable snapshots published by the server thread. */
public final class MapHttp implements AutoCloseable {
    private static final String MAP_PATH = "/api/v1/map";
    private static final String ATLAS_PATH = "/api/v1/atlas";
    private static final String DETAIL_PATH = "/api/v1/detail";
    private static final String DETAIL_INDEX_PATH = "/api/v1/detail-index";
    private static final String DIAGNOSTICS_PATH = "/api/v1/diagnostics";
    private static final String MATERIALS_PATH = "/api/v1/materials";
    private static final String CAPABILITIES_PATH = "/api/v1/capabilities";
    private static final String AIRSHIPS_PATH = "/api/v1/airships";
    private static final Pattern AIRSHIP_PATH = Pattern.compile(AIRSHIPS_PATH
            + "/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(/trajectory)?");
    private static final Pattern TELEMETRY_TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";
    private static final int BACKLOG = 16;
    private static final int WORKERS = 2;
    private static final int QUEUE_CAPACITY = 32;

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final int port;
    private final String key;
    private final String run = UUID.randomUUID().toString();
    private final byte[] expectedAuthorization;
    private final byte[] telemetryAuthorization;
    private final Supplier<byte[]> frames;
    private final Supplier<byte[]> materials;
    private final Supplier<MapAtlas.Snapshot> atlas;
    private final Function<MapDiagnostics.Query, byte[]> diagnostics;
    private final SavedDetail detail;
    private final Telemetry telemetry;
    private final Map<String, Resource> assets;

    private MapHttp(HttpServer server, ThreadPoolExecutor workers, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Map<String, Resource> assets, Telemetry telemetry, String telemetryToken, String key, SavedDetail detail) {
        this.server = server;
        this.workers = workers;
        this.port = server.getAddress().getPort();
        this.frames = frames;
        this.materials = materials;
        this.atlas = atlas;
        this.diagnostics = diagnostics;
        this.detail = detail;
        this.assets = assets;
        this.telemetry = telemetry;
        this.telemetryAuthorization = telemetryToken == null ? null : utf8("Bearer " + telemetryToken);
        this.key = key;
        this.expectedAuthorization = utf8("Bearer " + key);
    }

    static String newKey() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    public static MapHttp start(int port, Supplier<byte[]> frames) throws IOException {
        return start(port, frames, null, null, null, null);
    }

    public static MapHttp start(int port, Supplier<byte[]> frames, Telemetry telemetry) throws IOException {
        return start(port, frames, null, telemetry);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials, Telemetry telemetry) throws IOException {
        return start(port, frames, materials, null, telemetry);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Telemetry telemetry) throws IOException {
        Objects.requireNonNull(telemetry, "telemetry");
        return start(port, frames, materials, atlas, telemetry, System.getenv("OBSERVATORY_TELEMETRY_TOKEN"));
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Telemetry telemetry, String telemetryToken) throws IOException {
        return start(port, frames, null, telemetry, telemetryToken);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials, Telemetry telemetry,
            String telemetryToken) throws IOException {
        return start(port, frames, materials, null, telemetry, telemetryToken);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Telemetry telemetry, String telemetryToken) throws IOException {
        return start(port, frames, materials, atlas, null, telemetry, telemetryToken);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, newKey());
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, null);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail) throws IOException {
        Objects.requireNonNull(frames, "frames");
        if (!MapAccess.validKey(key)) throw new IOException("Invalid Observatory map key.");
        if (telemetryToken != null && !TELEMETRY_TOKEN.matcher(telemetryToken).matches()) {
            throw new IOException("OBSERVATORY_TELEMETRY_TOKEN must contain 32 to 128 base64url characters.");
        }
        Map<String, Resource> assets = Map.of(
                "/", readAsset("index.html", "text/html; charset=utf-8"),
                "/app.css", readAsset("app.css", "text/css; charset=utf-8"),
                "/app.js", readAsset("app.js", "text/javascript; charset=utf-8"),
                "/relief.js", readAsset("relief.js", "text/javascript; charset=utf-8"));
        var address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        var server = HttpServer.create(address, BACKLOG);
        var workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().daemon().name("Observatory map ", 1).factory());
        try {
            var http = new MapHttp(server, workers, frames, materials, atlas, diagnostics, assets, telemetry, telemetryToken, key, detail);
            server.setExecutor(workers);
            server.createContext("/", http::handle);
            server.start();
            return http;
        } catch (RuntimeException | Error failure) {
            server.stop(0);
            workers.shutdownNow();
            throw failure;
        }
    }

    public int port() { return port; }

    /** This URL grants live map access. Give it only to the authorized recipient. */
    public String url() { return "http://127.0.0.1:" + port + "/#key=" + key; }

    @Override
    public void close() {
        try {
            server.stop(0);
        } finally {
            workers.shutdownNow();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var response = exchange.getResponseHeaders();
            response.set("Cache-Control", "no-store");
            response.set("Connection", "close");
            response.set("Content-Security-Policy", POLICY);
            response.set("Cross-Origin-Resource-Policy", "same-origin");
            response.set("Referrer-Policy", "no-referrer");
            response.set("X-Content-Type-Options", "nosniff");

            var target = exchange.getRequestURI();
            var headers = exchange.getRequestHeaders();
            // Closing before a response prevents the JDK server from draining an unneeded body.
            if (hasRequestBody(headers)) return;
            if (target.isAbsolute() || target.getRawAuthority() != null || !isLocalRequest(headers)) {
                sendText(exchange, 403, "Forbidden");
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                response.set("Allow", "GET");
                sendText(exchange, 405, "Method not allowed");
            } else if (diagnostics != null && DIAGNOSTICS_PATH.equals(target.getRawPath())) {
                serveDiagnostics(exchange, target.getRawQuery());
            } else if (detail != null && DETAIL_PATH.equals(target.getRawPath())) {
                serveDetail(exchange, target.getRawQuery());
            } else if (detail != null && DETAIL_INDEX_PATH.equals(target.getRawPath())) {
                serveDetailIndex(exchange, target.getRawQuery());
            } else if (detail != null && MATERIALS_PATH.equals(target.getRawPath()) && target.getRawQuery() != null) {
                serveScopedMaterials(exchange, target.getRawQuery());
            } else if (target.getRawQuery() != null) {
                sendText(exchange, 404, "Not found");
            } else if (MAP_PATH.equals(target.getRawPath())) {
                serveMapData(exchange, frames, "Waiting for the first map snapshot");
            } else if (atlas != null && ATLAS_PATH.equals(target.getRawPath())) {
                serveAtlas(exchange);
            } else if (materials != null && MATERIALS_PATH.equals(target.getRawPath())) {
                serveMapData(exchange, materials, "Waiting for the first material snapshot");
            } else if (!serveTelemetry(exchange, target.getRawPath())) {
                var asset = assets.get(target.getRawPath());
                if (asset == null) sendText(exchange, 404, "Not found");
                else send(exchange, 200, asset.contentType(), asset.body());
            }
        }
    }

    private boolean isLocalRequest(Headers headers) {
        List<String> hosts = headers.get("Host");
        if (hosts == null || hosts.size() != 1) return false;
        String host = hosts.getFirst();
        if (!host.equals("127.0.0.1:" + port) && !host.equalsIgnoreCase("localhost:" + port)) return false;
        List<String> origins = headers.get("Origin");
        return origins == null || (origins.size() == 1 && origins.getFirst().equalsIgnoreCase("http://" + host));
    }

    private static boolean hasRequestBody(Headers headers) {
        List<String> lengths = headers.get("Content-Length");
        return headers.containsKey("Transfer-Encoding") || (lengths != null && !lengths.equals(List.of("0")));
    }

    private void serveMapData(HttpExchange exchange, Supplier<byte[]> source, String waiting) throws IOException {
        if (!authorize(exchange, false)) return;
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        byte[] frame = source.get();
        if (frame == null) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, waiting);
            return;
        }
        send(exchange, 200, JSON, frame);
    }

    private void serveAtlas(HttpExchange exchange) throws IOException {
        if (!authorize(exchange, false)) return;
        var snapshot = atlas.get();
        if (snapshot == null) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, "Waiting for the explored terrain cache");
            return;
        }
        exchange.getResponseHeaders().set("ETag", snapshot.etag());
        if (snapshot.etag().equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1);
        } else {
            send(exchange, 200, JSON, snapshot.json());
        }
    }

    private void serveDetail(HttpExchange exchange, String queryString) throws IOException {
        if (!authorize(exchange, false)) return;
        var query = MapDetail.Query.parse(queryString);
        if (query == null) {
            sendText(exchange, 400, "Invalid saved detail scope");
            return;
        }
        var view = detail.views().apply(query);
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        if (view == null) {
            sendDetail(exchange, null);
            return;
        }
        String etag = view.etag();
        exchange.getResponseHeaders().set("ETag", etag);
        if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1);
        } else {
            send(exchange, 200, JSON, view.json());
        }
    }

    private void serveDetailIndex(HttpExchange exchange, String queryString) throws IOException {
        if (!authorize(exchange, false)) return;
        String dimension = MapDetail.indexDimension(queryString);
        if (dimension == null) {
            sendText(exchange, 400, "Invalid saved detail dimension");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        sendDetail(exchange, detail.index().apply(dimension));
    }

    private void serveScopedMaterials(HttpExchange exchange, String queryString) throws IOException {
        if (!authorize(exchange, false)) return;
        var queries = MapDetail.Query.materials(queryString);
        if (queries == null) {
            sendText(exchange, 400, "Invalid saved detail scope");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        var views = new ArrayList<MapDetail.View>();
        for (var query : queries) {
            var view = detail.views().apply(query);
            if (view == null) {
                sendDetail(exchange, null);
                return;
            }
            views.add(view);
        }
        sendDetail(exchange, detail.materials().apply(views));
    }

    private static void sendDetail(HttpExchange exchange, byte[] payload) throws IOException {
        if (payload == null) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, "Waiting for saved terrain detail");
        } else {
            send(exchange, 200, JSON, payload);
        }
    }

    private void serveDiagnostics(HttpExchange exchange, String queryString) throws IOException {
        if (!authorize(exchange, false)) return;
        var query = MapDiagnostics.Query.parse(queryString);
        if (query == null) {
            sendText(exchange, 400, "Invalid diagnostics scope");
            return;
        }
        byte[] frame = diagnostics.apply(query);
        if (frame == null) {
            exchange.getResponseHeaders().set("Retry-After", "1");
            sendText(exchange, 503, "Waiting for diagnostics");
            return;
        }
        send(exchange, 200, JSON, frame);
    }

    private boolean serveTelemetry(HttpExchange exchange, String path) throws IOException {
        if (telemetry == null) return false;
        boolean capabilities = CAPABILITIES_PATH.equals(path);
        boolean list = AIRSHIPS_PATH.equals(path);
        var ship = AIRSHIP_PATH.matcher(path);
        if (!capabilities && !list && !ship.matches()) return false;
        if (!authorize(exchange, true)) return true;

        byte[] payload;
        if (capabilities) {
            payload = telemetry.capabilities();
        } else if (list) {
            payload = telemetry.airships();
        } else {
            UUID id = UUID.fromString(ship.group(1));
            payload = ship.group(2) == null ? telemetry.airship(id) : telemetry.trajectory(id);
        }
        if (payload != null) {
            send(exchange, 200, JSON, payload);
        } else if (capabilities || list) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, "Waiting for the first telemetry snapshot");
        } else {
            sendText(exchange, 404, "Not found");
        }
        return true;
    }

    private boolean authorize(HttpExchange exchange, boolean allowTelemetryToken) throws IOException {
        List<String> credentials = exchange.getRequestHeaders().get("Authorization");
        if (credentials != null && credentials.size() == 1) {
            byte[] actual = utf8(credentials.getFirst());
            if (MessageDigest.isEqual(expectedAuthorization, actual)
                    || allowTelemetryToken && telemetryAuthorization != null
                            && MessageDigest.isEqual(telemetryAuthorization, actual)) return true;
        }
        exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
        sendText(exchange, 401, allowTelemetryToken ? "Telemetry access key required" : "Map access key required");
        return false;
    }

    private static Resource readAsset(String name, String contentType) throws IOException {
        try (var resource = MapHttp.class.getResourceAsStream("/observatory-map/" + name)) {
            if (resource == null) throw new IOException("Missing map asset: " + name);
            return new Resource(contentType, resource.readAllBytes());
        }
    }

    private static void sendText(HttpExchange exchange, int status, String body) throws IOException {
        send(exchange, status, TEXT, utf8(body));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    record SavedDetail(Function<MapDetail.Query, MapDetail.View> views, Function<List<MapDetail.View>, byte[]> materials,
            Function<String, byte[]> index) {}

    /** Supplies immutable, ready-to-serve JSON snapshots to HTTP workers. */
    public interface Telemetry {
        byte[] capabilities();
        byte[] airships();
        byte[] airship(UUID id);
        byte[] trajectory(UUID id);
    }

    private record Resource(String contentType, byte[] body) {}
}
