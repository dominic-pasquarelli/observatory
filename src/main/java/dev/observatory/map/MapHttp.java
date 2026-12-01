package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** A loopback-only HTTP endpoint for immutable snapshots published by the server thread. */
public final class MapHttp implements AutoCloseable {
    private static final String MAP_PATH = "/api/v1/map";
    private static final String ATLAS_PATH = "/api/v1/atlas";
    private static final String ATLAS_INDEX_PATH = "/api/v1/atlas-index";
    private static final String ATLAS_REGION_PATH = "/api/v1/atlas-region";
    private static final String DETAIL_PATH = "/api/v1/detail";
    private static final String DETAIL_INDEX_PATH = "/api/v1/detail-index";
    private static final String DIAGNOSTICS_PATH = "/api/v1/diagnostics";
    private static final String MATERIALS_PATH = "/api/v1/materials";
    private static final String CAPABILITIES_PATH = "/api/v1/capabilities";
    private static final String WEB_UPDATE_PATH = "/api/v1/web-update";
    private static final String AIRSHIPS_PATH = "/api/v1/airships";
    private static final String AIRSHIP_ID_PATH = AIRSHIPS_PATH
            + "/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})";
    private static final Pattern AIRSHIP_PATH = Pattern.compile(AIRSHIP_ID_PATH + "(/trajectory)?");
    private static final Pattern AIRSHIP_NAME_PATH = Pattern.compile(AIRSHIP_ID_PATH + "/name");
    private static final Pattern JSON_TYPE = Pattern.compile("application/json(?:;\\s*charset=utf-8)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RENAME_LENGTH = Pattern.compile("[1-9][0-9]*");
    private static final int MAX_RENAME_BYTES = 1024;
    private static final Pattern TELEMETRY_TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";
    private static final int BACKLOG = 16;
    private static final int WORKERS = 2;
    private static final int QUEUE_CAPACITY = 32;
    private static final Gson JSON_ENCODER = new Gson();

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final int port;
    private final String key;
    private final String run = UUID.randomUUID().toString();
    private final byte[] expectedAuthorization;
    private final byte[] telemetryAuthorization;
    private final byte[] managementAuthorization;
    private final AirshipEditing editing;
    private final Supplier<byte[]> frames;
    private final Function<FramePart, PublishedPart> parts;
    private final Supplier<byte[]> materials;
    private final Supplier<MapAtlas.Snapshot> atlas;
    private final SavedAtlas archive;
    private final Function<MapDiagnostics.Query, byte[]> diagnostics;
    private final SavedDetail detail;
    private final Telemetry telemetry;
    private final NavigationHttp navigation;
    private final WebMapAssets assets;
    private final MapEncoding encoding = new MapEncoding();

    private MapHttp(HttpServer server, ThreadPoolExecutor workers, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            WebMapAssets assets, Telemetry telemetry, String telemetryToken, String key, SavedDetail detail,
            AirshipEditing editing, SavedAtlas archive, Function<FramePart, PublishedPart> parts,
            NavigationHttp navigation) {
        this.server = server;
        this.workers = workers;
        this.port = server.getAddress().getPort();
        this.frames = frames;
        this.parts = parts;
        this.materials = materials;
        this.atlas = atlas;
        this.archive = archive;
        this.diagnostics = diagnostics;
        this.detail = detail;
        this.assets = assets;
        this.telemetry = telemetry;
        this.navigation = navigation;
        this.telemetryAuthorization = telemetryToken == null ? null : utf8("Bearer " + telemetryToken);
        this.editing = editing;
        this.managementAuthorization = editing == null ? null : utf8("Bearer " + editing.key());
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
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, detail, null);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail, AirshipEditing editing) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, detail, editing, null);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail, AirshipEditing editing,
            SavedAtlas archive) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, detail, editing, archive, null);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail, AirshipEditing editing,
            SavedAtlas archive, Function<FramePart, PublishedPart> parts) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, detail, editing,
                archive, parts, null);
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail, AirshipEditing editing,
            SavedAtlas archive, Function<FramePart, PublishedPart> parts, NavigationHttp navigation) throws IOException {
        return start(port, frames, materials, atlas, diagnostics, telemetry, telemetryToken, key, detail, editing,
                archive, parts, navigation, WebMapAssets.builtIn());
    }

    static MapHttp start(int port, Supplier<byte[]> frames, Supplier<byte[]> materials,
            Supplier<MapAtlas.Snapshot> atlas, Function<MapDiagnostics.Query, byte[]> diagnostics,
            Telemetry telemetry, String telemetryToken, String key, SavedDetail detail, AirshipEditing editing,
            SavedAtlas archive, Function<FramePart, PublishedPart> parts, NavigationHttp navigation,
            WebMapAssets assets) throws IOException {
        Objects.requireNonNull(frames, "frames");
        if (!MapAccess.validKey(key)) throw new IOException("Invalid Observatory map key.");
        if (telemetryToken != null && !TELEMETRY_TOKEN.matcher(telemetryToken).matches()) {
            throw new IOException("OBSERVATORY_TELEMETRY_TOKEN must contain 32 to 128 base64url characters.");
        }
        if (editing != null && (!MapAccess.validKey(editing.key()) || key.equals(editing.key())
                || editing.key().equals(telemetryToken))) {
            throw new IOException("Invalid Observatory management key.");
        }
        if (navigation != null) navigation.requireSeparateCredentials(key, telemetryToken, editing == null ? null : editing.key());
        var address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        var server = HttpServer.create(address, BACKLOG);
        var workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().daemon().name("Observatory map ", 1).factory());
        try {
            var http = new MapHttp(server, workers, frames, materials, atlas, diagnostics, assets, telemetry,
                    telemetryToken, key, detail, editing, archive, parts, navigation);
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

    String managementUrl() { return url() + "&manage=" + editing.key(); }

    CompletableFuture<WebMapAssets.Status> updateBrowser(boolean rollback) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return assets.update(rollback);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, workers);
    }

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
            var nameRoute = AIRSHIP_NAME_PATH.matcher(Objects.toString(target.getRawPath(), ""));
            var navRoute = navigation == null ? null : NavigationHttp.Route.match(target.getRawPath());
            boolean rename = editing != null && nameRoute.matches();
            boolean post = "POST".equals(exchange.getRequestMethod());
            // Closing before a response prevents the JDK server from draining an unneeded body.
            boolean writeBody = rename && post || navRoute != null && navRoute.acceptsBody(exchange.getRequestMethod());
            if (!writeBody && hasRequestBody(headers)) return;
            if (target.isAbsolute() || target.getRawAuthority() != null || !isLocalRequest(headers)) {
                if (hasRequestBody(headers)) exchange.sendResponseHeaders(403, -1);
                else sendText(exchange, 403, "Forbidden");
            } else if (navRoute != null) {
                response.set("X-Observatory-Run", run);
                navigation.serve(exchange, navRoute, expectedAuthorization, telemetryAuthorization,
                        managementAuthorization, (body, revalidate) -> {
                            if (!revalidate || !notModified(exchange, encoding.etag(body))) sendJson(exchange, body);
                        });
            } else if (rename && target.getRawQuery() == null) {
                if (post) {
                    serveRename(exchange, UUID.fromString(nameRoute.group(1)));
                } else {
                    response.set("Allow", "POST");
                    sendText(exchange, 405, "Method not allowed");
                }
            } else if (rename && post) {
                exchange.sendResponseHeaders(404, -1);
            } else if (assets.canUpdate() && WEB_UPDATE_PATH.equals(target.getRawPath())) {
                serveWebUpdate(exchange, target.getRawQuery());
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                response.set("Allow", "GET");
                sendText(exchange, 405, "Method not allowed");
            } else if (diagnostics != null && DIAGNOSTICS_PATH.equals(target.getRawPath())) {
                serveDiagnostics(exchange, target.getRawQuery());
            } else if (archive != null && ATLAS_INDEX_PATH.equals(target.getRawPath())) {
                serveAtlasIndex(exchange, target.getRawQuery());
            } else if (archive != null && ATLAS_REGION_PATH.equals(target.getRawPath())) {
                serveAtlasRegion(exchange, target.getRawQuery());
            } else if (detail != null && DETAIL_PATH.equals(target.getRawPath())) {
                serveDetail(exchange, target.getRawQuery());
            } else if (detail != null && DETAIL_INDEX_PATH.equals(target.getRawPath())) {
                serveDetailIndex(exchange, target.getRawQuery());
            } else if (detail != null && MATERIALS_PATH.equals(target.getRawPath()) && target.getRawQuery() != null) {
                serveScopedMaterials(exchange, target.getRawQuery());
            } else if (parts != null && MAP_PATH.equals(target.getRawPath()) && target.getRawQuery() != null) {
                servePart(exchange, target.getRawQuery());
            } else if (target.getRawQuery() != null) {
                sendText(exchange, 404, "Not found");
            } else if (MAP_PATH.equals(target.getRawPath())) {
                serveMapData(exchange, frames, "Waiting for the first map snapshot", false);
            } else if (atlas != null && ATLAS_PATH.equals(target.getRawPath())) {
                serveAtlas(exchange);
            } else if (materials != null && MATERIALS_PATH.equals(target.getRawPath())) {
                serveMapData(exchange, materials, "Waiting for the first material snapshot", true);
            } else if (!serveTelemetry(exchange, target.getRawPath())) {
                var asset = assets.resource(target.getRawPath());
                if (asset == null) sendText(exchange, 404, "Not found");
                else {
                    if (target.getRawPath().startsWith(WebMapAssets.PREFIX)) {
                        response.set("Cache-Control", "private, max-age=31536000, immutable");
                    }
                    send(exchange, 200, asset.contentType(), asset.body());
                }
            }
        }
    }

    private void serveWebUpdate(HttpExchange exchange, String query) throws IOException {
        String method = exchange.getRequestMethod();
        if ("GET".equals(method) && query == null) {
            if (authorize(exchange, false)) sendWebStatus(exchange, assets.status());
            return;
        }
        if (!"POST".equals(method)) {
            if ("GET".equals(method)) sendText(exchange, 404, "Not found");
            else {
                exchange.getResponseHeaders().set("Allow", "GET, POST");
                sendText(exchange, 405, "Method not allowed");
            }
            return;
        }
        List<String> credentials = exchange.getRequestHeaders().get("Authorization");
        if (managementAuthorization == null || credentials == null || credentials.size() != 1
                || !MessageDigest.isEqual(managementAuthorization, utf8(credentials.getFirst()))) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            sendText(exchange, 401, "Management access key required");
            return;
        }
        boolean rollback = "action=rollback".equals(query);
        if (query != null && !rollback) {
            sendText(exchange, 404, "Not found");
            return;
        }
        WebMapAssets.Status updated;
        try {
            updated = assets.update(rollback);
        } catch (WebMapAssets.UpdateFailure rejected) {
            sendText(exchange, rejected.status(), rejected.getMessage());
            return;
        } catch (IOException failure) {
            sendText(exchange, 500, "The browser bundle could not be installed. Check the staged file and directory permissions.");
            return;
        }
        sendWebStatus(exchange, updated);
    }

    private void sendWebStatus(HttpExchange exchange, WebMapAssets.Status status) throws IOException {
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        send(exchange, 200, JSON, utf8(JSON_ENCODER.toJson(status)));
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

    private void serveRename(HttpExchange exchange, UUID id) throws IOException {
        var headers = exchange.getRequestHeaders();
        List<String> credentials = headers.get("Authorization");
        if (credentials == null || credentials.size() != 1
                || !MessageDigest.isEqual(managementAuthorization, utf8(credentials.getFirst()))) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            exchange.sendResponseHeaders(401, -1);
            return;
        }
        List<String> types = headers.get("Content-Type");
        if (types == null || types.size() != 1 || !JSON_TYPE.matcher(types.getFirst()).matches()) {
            exchange.sendResponseHeaders(415, -1);
            return;
        }
        List<String> lengths = headers.get("Content-Length");
        if (headers.containsKey("Transfer-Encoding") || lengths == null || lengths.size() != 1
                || !RENAME_LENGTH.matcher(lengths.getFirst()).matches()) {
            exchange.sendResponseHeaders(400, -1);
            return;
        }
        String declared = lengths.getFirst();
        if (declared.length() > 4 || Integer.parseInt(declared) > MAX_RENAME_BYTES) {
            exchange.sendResponseHeaders(413, -1);
            return;
        }
        String name;
        try {
            name = readRename(exchange, Integer.parseInt(declared));
        } catch (IOException | IllegalStateException malformed) {
            sendText(exchange, 400, "Send a JSON object with one string field named name.");
            return;
        }
        byte[] result;
        try {
            result = editing.rename().rename(id, name);
        } catch (IllegalArgumentException invalid) {
            sendText(exchange, 400, "Use up to 48 characters on a single line.");
            return;
        } catch (IllegalStateException | IOException unavailable) {
            sendText(exchange, 503, "The airship name could not be saved.");
            return;
        }
        if (result == null) sendText(exchange, 404, "Airship not found");
        else send(exchange, 200, JSON, result);
    }

    private static String readRename(HttpExchange exchange, int length) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(length);
        if (body.length != length) throw new IOException("Incomplete rename body");
        String decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        try (var reader = new JsonReader(new StringReader(decoded))) {
            reader.beginObject();
            if (!"name".equals(reader.nextName()) || reader.peek() != JsonToken.STRING) {
                throw new IOException("Missing name");
            }
            String name = reader.nextString();
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Unexpected rename data");
            return name;
        }
    }

    private void serveMapData(HttpExchange exchange, Supplier<byte[]> source, String waiting, boolean revalidate) throws IOException {
        if (!authorize(exchange, false)) return;
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        byte[] frame = source.get();
        if (frame == null) {
            unavailable(exchange, waiting);
            return;
        }
        if (!revalidate || !notModified(exchange, encoding.etag(frame))) sendJson(exchange, frame);
    }

    private void servePart(HttpExchange exchange, String rawQuery) throws IOException {
        var part = switch (rawQuery) {
            case "part=markers" -> FramePart.MARKERS;
            case "part=terrain" -> FramePart.TERRAIN;
            case "part=models" -> FramePart.MODELS;
            default -> null;
        };
        if (part == null) {
            sendText(exchange, 404, "Not found");
            return;
        }
        if (!authorize(exchange, false)) return;
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        var payload = parts.apply(part);
        if (payload == null) {
            unavailable(exchange, "Waiting for the first map snapshot");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Sampled-At", Long.toString(payload.sampledAt()));
        if (!notModified(exchange, payload.etag())) sendJson(exchange, payload.body().get());
    }

    private void serveAtlas(HttpExchange exchange) throws IOException {
        if (!authorize(exchange, false)) return;
        sendSnapshot(exchange, atlas.get(), "Waiting for the explored terrain cache");
    }

    private void serveAtlasIndex(HttpExchange exchange, String rawQuery) throws IOException {
        if (!authorize(exchange, false)) return;
        String dimension = MapDetail.indexDimension(rawQuery);
        if (dimension == null) {
            sendText(exchange, 400, "Invalid atlas dimension");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        sendSnapshot(exchange, archive.index().apply(dimension), "Waiting for the explored terrain cache");
    }

    private void serveAtlasRegion(HttpExchange exchange, String rawQuery) throws IOException {
        if (!authorize(exchange, false)) return;
        var query = MapDetail.atlasRegion(rawQuery);
        if (query == null) {
            sendText(exchange, 400, "Invalid atlas region");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        sendSnapshot(exchange, archive.regions().apply(query), "Waiting for the explored terrain cache");
    }

    private void sendSnapshot(HttpExchange exchange, MapAtlas.Snapshot snapshot, String waiting) throws IOException {
        if (snapshot == null) {
            unavailable(exchange, waiting);
        } else if (!notModified(exchange, snapshot.etag())) sendJson(exchange, snapshot.responseBytes());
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
            unavailable(exchange, "Waiting for saved terrain detail");
        } else if (!notModified(exchange, view.etag())) sendJson(exchange, view.json());
    }

    private void serveDetailIndex(HttpExchange exchange, String queryString) throws IOException {
        if (!authorize(exchange, false)) return;
        String dimension = MapDetail.indexDimension(queryString);
        if (dimension == null) {
            sendText(exchange, 400, "Invalid saved detail dimension");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Run", run);
        sendSnapshot(exchange, detail.index().apply(dimension), "Waiting for saved terrain detail");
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
                unavailable(exchange, "Waiting for saved terrain detail");
                return;
            }
            views.add(view);
        }
        byte[] bytes = detail.materials().apply(views);
        if (bytes == null) {
            unavailable(exchange, "Waiting for saved terrain detail");
        } else if (!notModified(exchange, encoding.etag(bytes))) sendJson(exchange, bytes);
    }

    private static void unavailable(HttpExchange exchange, String waiting) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "2");
        sendText(exchange, 503, waiting);
    }

    private static boolean notModified(HttpExchange exchange, String etag) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Vary", "Accept-Encoding");
        String tag = MapEncoding.acceptsGzip(exchange.getRequestHeaders()) && !etag.startsWith("W/") ? "W/" + etag : etag;
        headers.set("ETag", tag);
        var validators = exchange.getRequestHeaders().get("If-None-Match");
        if (validators == null) return false;
        for (String value : validators) for (String validator : value.split(",")) {
            String candidate = validator.strip();
            if (candidate.equals("*") || weakTag(candidate).equals(weakTag(etag))) {
                exchange.sendResponseHeaders(304, -1);
                return true;
            }
        }
        return false;
    }

    private static String weakTag(String etag) {
        return etag.startsWith("W/") ? etag.substring(2) : etag;
    }

    private void sendJson(HttpExchange exchange, byte[] body) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Vary", "Accept-Encoding");
        if (body.length >= MapEncoding.MIN_GZIP_BYTES && MapEncoding.acceptsGzip(exchange.getRequestHeaders())) {
            byte[] compressed = encoding.gzip(body);
            if (compressed != body) {
                body = compressed;
                headers.set("Content-Encoding", "gzip");
            }
        }
        send(exchange, 200, JSON, body);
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
        sendJson(exchange, frame);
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

    static void sendText(HttpExchange exchange, int status, String body) throws IOException {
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
            Function<String, MapAtlas.Snapshot> index) {}

    enum FramePart { MARKERS, TERRAIN, MODELS }

    record PublishedPart(long sampledAt, String etag, Supplier<byte[]> body) {}

    record SavedAtlas(Function<String, MapAtlas.Snapshot> index,
            Function<MapDetail.Query, MapAtlas.Snapshot> regions) {}

    record AirshipEditing(String key, AirshipRename rename) {
        @Override public String toString() { return "AirshipEditing[configured]"; }
    }

    @FunctionalInterface
    interface AirshipRename {
        byte[] rename(UUID id, String name) throws IOException;
    }

    /** Supplies immutable, ready-to-serve JSON snapshots to HTTP workers. */
    public interface Telemetry {
        byte[] capabilities();
        byte[] airships();
        byte[] airship(UUID id);
        byte[] trajectory(UUID id);
    }

}
