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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** A loopback-only HTTP endpoint for immutable snapshots published by the server thread. */
public final class MapHttp implements AutoCloseable {
    private static final String API_PATH = "/api/v1/map";
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";
    private static final int BACKLOG = 16;
    private static final int WORKERS = 2;
    private static final int QUEUE_CAPACITY = 32;

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final int port;
    private final String key;
    private final byte[] expectedAuthorization;
    private final Supplier<byte[]> frames;
    private final Map<String, Resource> assets;

    private MapHttp(HttpServer server, ThreadPoolExecutor workers, Supplier<byte[]> frames,
            Map<String, Resource> assets) {
        this.server = server;
        this.workers = workers;
        this.port = server.getAddress().getPort();
        this.frames = frames;
        this.assets = assets;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        this.expectedAuthorization = utf8("Bearer " + key);
    }

    public static MapHttp start(int port, Supplier<byte[]> frames) throws IOException {
        Objects.requireNonNull(frames, "frames");
        Map<String, Resource> assets = Map.of(
                "/", readAsset("index.html", "text/html; charset=utf-8"),
                "/app.css", readAsset("app.css", "text/css; charset=utf-8"),
                "/app.js", readAsset("app.js", "text/javascript; charset=utf-8"));
        var address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        var server = HttpServer.create(address, BACKLOG);
        var workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().daemon().name("Observatory map ", 1).factory());
        try {
            var http = new MapHttp(server, workers, frames, assets);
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
            } else if (target.getRawQuery() != null) {
                sendText(exchange, 404, "Not found");
            } else if (API_PATH.equals(target.getRawPath())) {
                serveMap(exchange);
            } else {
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

    private void serveMap(HttpExchange exchange) throws IOException {
        List<String> credentials = exchange.getRequestHeaders().get("Authorization");
        if (credentials == null || credentials.size() != 1
                || !MessageDigest.isEqual(expectedAuthorization, utf8(credentials.getFirst()))) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            sendText(exchange, 401, "Map access key required");
            return;
        }
        byte[] frame = frames.get();
        if (frame == null) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, "Waiting for the first map snapshot");
            return;
        }
        send(exchange, 200, "application/json; charset=utf-8", frame);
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

    private record Resource(String contentType, byte[] body) {}
}
