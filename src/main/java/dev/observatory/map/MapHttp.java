package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.observatory.map.HttpRoutes.Lane;
import dev.observatory.map.HttpRoutes.Request;
import dev.observatory.map.HttpRoutes.Scope;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A loopback-only HTTP endpoint for immutable snapshots published by the server thread. */
public final class MapHttp implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(MapHttp.class);
    private static final String MAP_PATH = "/api/v1/map";
    private static final String ATLAS_PATH = "/api/v1/atlas";
    private static final String ATLAS_INDEX_PATH = "/api/v1/atlas-index";
    private static final String ATLAS_REGION_PATH = "/api/v1/atlas-region";
    private static final String DETAIL_PATH = "/api/v1/detail";
    private static final String DETAIL_INDEX_PATH = "/api/v1/detail-index";
    private static final String DIAGNOSTICS_PATH = "/api/v1/diagnostics";
    private static final String MATERIALS_PATH = "/api/v1/materials";
    private static final String CAPABILITIES_PATH = "/api/v1/capabilities";
    static final String SEED_HEADER = "X-Observatory-Seed";
    private static final String WEB_UPDATE_PATH = "/api/v1/web-update";
    private static final String SEED_PATH = "/api/v1/seed";
    private static final String AIRSHIPS_PATH = "/api/v1/airships";
    private static final String AIRSHIP_ID_PATH = AIRSHIPS_PATH
            + "/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})";
    private static final Pattern AIRSHIP_PATH = Pattern.compile(AIRSHIP_ID_PATH);
    private static final Pattern TRAJECTORY_PATH = Pattern.compile(AIRSHIP_ID_PATH + "/trajectory");
    private static final Pattern AIRSHIP_NAME_PATH = Pattern.compile(AIRSHIP_ID_PATH + "/name");
    private static final Pattern SINCE_QUERY = Pattern.compile("since=([^&]*)");
    private static final Pattern SEQUENCE = Pattern.compile("0|[1-9][0-9]{0,18}");
    private static final Pattern JSON_TYPE = Pattern.compile("application/json(?:;\\s*charset=utf-8)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RENAME_LENGTH = Pattern.compile("[1-9][0-9]*");
    private static final int MAX_RENAME_BYTES = 1024;
    private static final Pattern TELEMETRY_TOKEN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";
    // Keyed responses may be kept only by the requesting browser and must be revalidated with the key on each use.
    private static final String PRIVATE_REVALIDATE = "private, no-cache";
    // The frontend carries no world data or credentials. Revalidation keeps an updated mod's modules consistent.
    private static final String PUBLIC_REVALIDATE = "no-cache";
    /** A browser bundle generation never changes once published under its content-derived path. */
    private static final String IMMUTABLE = "private, max-age=31536000, immutable";
    private static final Gson JSON_ENCODER = new Gson();
    private static final int BACKLOG = 16;
    // The listener's own threads parse requests and serve inline and live routes.
    private static final int LIVE_WORKERS = 2;
    private static final int LIVE_QUEUE = 64;
    // Builds that read disk or resources queue separately, so a cold page cannot delay a live poll.
    private static final int BUILD_WORKERS = 2;
    private static final int BUILD_QUEUE = 32;
    // The JDK listener writes response headers and body separately. With Nagle's algorithm a body
    // shorter than one segment then waits for the client's delayed ACK of the headers, about 40 ms
    // per response on a kept-alive connection. The JDK reads this once, before its first listener.
    private static final String NO_DELAY = "sun.net.httpserver.nodelay";

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final ThreadPoolExecutor builds;
    private final int port;
    private final String key;
    private final String run = UUID.randomUUID().toString();
    private final byte[] expectedAuthorization;
    private final byte[] telemetryAuthorization;
    private final byte[] managementAuthorization;
    private final Builder sources;
    private final HttpRoutes routes;
    private final NavigationHttp navigation;
    private final ControlHttp controls;
    private final WebMapAssets assets;
    // Hash and compress each browser file once; a bundle update publishes new asset objects.
    private final Map<WebMapAssets.Asset, HttpPayload> assetPayloads = new ConcurrentHashMap<>();

    private MapHttp(HttpServer server, ThreadPoolExecutor workers, ThreadPoolExecutor builds, Builder sources,
            String key) {
        this.server = server;
        this.workers = workers;
        this.builds = builds;
        this.port = server.getAddress().getPort();
        this.sources = sources;
        this.key = key;
        this.expectedAuthorization = utf8("Bearer " + key);
        this.telemetryAuthorization = sources.telemetryToken == null ? null : utf8("Bearer " + sources.telemetryToken);
        this.managementAuthorization = sources.editing == null ? null : utf8("Bearer " + sources.editing.key());
        this.navigation = sources.navigation;
        this.controls = sources.controls;
        this.assets = sources.browserAssets;
        this.routes = routes();
    }

    static String newKey() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    public static MapHttp start(int port, Supplier<byte[]> frames) throws IOException {
        return builder(payloads(frames)).start(port);
    }

    public static MapHttp start(int port, Supplier<byte[]> frames, Telemetry telemetry) throws IOException {
        return builder(payloads(frames)).telemetry(Objects.requireNonNull(telemetry, "telemetry"),
                System.getenv("OBSERVATORY_TELEMETRY_TOKEN")).start(port);
    }

    /** Collects the published sources to serve. Only sources that are supplied get routes. */
    static Builder builder(Supplier<HttpPayload> frames) { return new Builder(frames); }

    /** Adapts a byte source and keeps one payload, with its validator, while the source returns the same array. */
    static Supplier<HttpPayload> payloads(Supplier<byte[]> source) {
        Objects.requireNonNull(source, "source");
        var last = new AtomicReference<HttpPayload>();
        return () -> {
            byte[] bytes = source.get();
            if (bytes == null) return null;
            var previous = last.get();
            if (previous != null && previous.bytes() == bytes) return previous;
            var current = HttpPayload.of(bytes);
            last.set(current);
            return current;
        };
    }

    private static MapHttp start(int port, Builder sources) throws IOException {
        String key = sources.key == null ? newKey() : sources.key;
        String telemetryToken = sources.telemetryToken;
        var editing = sources.editing;
        if (!MapAccess.validKey(key)) throw new IOException("Invalid Observatory map key.");
        if (telemetryToken != null && !TELEMETRY_TOKEN.matcher(telemetryToken).matches()) {
            throw new IOException("OBSERVATORY_TELEMETRY_TOKEN must contain 32 to 128 base64url characters.");
        }
        if (editing != null && (!MapAccess.validKey(editing.key()) || key.equals(editing.key())
                || editing.key().equals(telemetryToken))) {
            throw new IOException("Invalid Observatory management key.");
        }
        if (sources.navigation != null) {
            sources.navigation.requireSeparateCredentials(key, telemetryToken, editing == null ? null : editing.key());
        }
        if (sources.controls != null) {
            sources.controls.requireSeparateCredentials(key, telemetryToken, editing == null ? null : editing.key(),
                    sources.navigation == null ? null : sources.navigation.publishers());
        }
        if (sources.browserAssets == null) sources.browserAssets = WebMapAssets.builtIn();
        var address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        if (System.getProperty(NO_DELAY) == null) System.setProperty(NO_DELAY, "true");
        var server = HttpServer.create(address, BACKLOG);
        var workers = pool(LIVE_WORKERS, LIVE_QUEUE, "Observatory map ");
        var builds = pool(BUILD_WORKERS, BUILD_QUEUE, "Observatory map build ");
        try {
            var http = new MapHttp(server, workers, builds, sources, key);
            server.setExecutor(workers);
            server.createContext("/", http::handle);
            server.start();
            return http;
        } catch (RuntimeException | Error failure) {
            server.stop(0);
            workers.shutdownNow();
            builds.shutdownNow();
            throw failure;
        }
    }

    private static ThreadPoolExecutor pool(int threads, int queue, String name) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queue),
                Thread.ofPlatform().daemon().name(name, 1).factory());
    }

    /** Declares every route this listener serves. A route exists only when its source was supplied. */
    private HttpRoutes routes() {
        var table = HttpRoutes.builder();
        var parts = sources.parts;
        table.get(MAP_PATH, Scope.MAP, Lane.LIVE,
                query -> query == null || parts != null && PartQuery.parse(query) != null, this::serveMap);
        if (sources.atlas != null) {
            table.get(ATLAS_PATH, Scope.MAP, Lane.HEAVY, HttpRoutes.NO_QUERY, this::serveAtlas);
        }
        if (sources.archive != null) {
            table.get(ATLAS_INDEX_PATH, Scope.MAP, Lane.HEAVY, HttpRoutes.ANY_QUERY, this::serveAtlasIndex);
            table.get(ATLAS_REGION_PATH, Scope.MAP, Lane.HEAVY, HttpRoutes.ANY_QUERY, this::serveAtlasRegion);
        }
        var detail = sources.detail;
        if (detail != null) {
            table.get(DETAIL_PATH, Scope.MAP, Lane.HEAVY, HttpRoutes.ANY_QUERY, this::serveDetail);
            table.get(DETAIL_INDEX_PATH, Scope.MAP, Lane.HEAVY, HttpRoutes.ANY_QUERY, this::serveDetailIndex);
        }
        var materials = sources.materials;
        if (materials != null || detail != null) {
            table.get(MATERIALS_PATH, Scope.MAP, Lane.HEAVY,
                    query -> query == null ? materials != null : detail != null, this::serveMaterials);
        }
        if (sources.diagnostics != null) {
            table.get(DIAGNOSTICS_PATH, Scope.MAP, Lane.LIVE, HttpRoutes.ANY_QUERY, this::serveDiagnostics);
        }
        if (sources.telemetry != null) {
            table.get(CAPABILITIES_PATH, Scope.TELEMETRY, Lane.LIVE, HttpRoutes.NO_QUERY, this::serveCapabilities);
            table.get(AIRSHIPS_PATH, Scope.TELEMETRY, Lane.LIVE, HttpRoutes.NO_QUERY, this::serveAirships);
            table.get(AIRSHIP_PATH, Scope.TELEMETRY, Lane.LIVE, HttpRoutes.NO_QUERY, this::serveAirship);
            table.get(TRAJECTORY_PATH, Scope.TELEMETRY, Lane.LIVE,
                    query -> query == null || SINCE_QUERY.matcher(query).matches(), this::serveTrajectory);
        }
        if (sources.editing != null) {
            table.post(AIRSHIP_NAME_PATH, Scope.MANAGE, Lane.HEAVY, HttpRoutes.NO_QUERY, this::serveRename);
        }
        if (sources.seed != null) {
            // Answers come from caches; worldgen work runs on the seed explorer's own threads.
            for (var route : SeedExplorerRoutes.Route.values()) {
                String path = route == SeedExplorerRoutes.Route.SUMMARY ? SEED_PATH
                        : SEED_PATH + "/" + route.name().toLowerCase(java.util.Locale.ROOT);
                table.get(path, Scope.SEED, Lane.LIVE, HttpRoutes.ANY_QUERY,
                        (exchange, request) -> serveSeed(exchange, route, request));
            }
        }
        return table.build();
    }

    public int port() { return port; }

    /** This URL grants live map access. Give it only to the authorized recipient. */
    public String url() { return "http://127.0.0.1:" + port + "/#key=" + key; }

    String managementUrl() { return url() + "&manage=" + sources.editing.key(); }

    /** Activates a staged browser bundle, or rolls back to the previous one, on a build worker. */
    CompletableFuture<WebMapAssets.Status> updateBrowser(boolean rollback) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return assets.update(rollback);
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, builds);
    }

    @Override
    public void close() {
        try {
            server.stop(0);
        } finally {
            workers.shutdownNow();
            builds.shutdownNow();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        boolean deferred = false;
        try {
            var response = exchange.getResponseHeaders();
            // Errors and writes are never stored. Successful reads replace this with a revalidation policy.
            response.set("Cache-Control", "no-store");
            response.set("Content-Security-Policy", POLICY);
            response.set("Cross-Origin-Resource-Policy", "same-origin");
            response.set("Referrer-Policy", "no-referrer");
            response.set("X-Content-Type-Options", "nosniff");

            var target = exchange.getRequestURI();
            var headers = exchange.getRequestHeaders();
            String method = exchange.getRequestMethod();
            String path = Objects.toString(target.getRawPath(), "");
            var match = routes.match(path, target.getRawQuery());
            var route = match == null ? null : match.route();
            // Navigation and ship control routes check their own credentials and accept PUT and DELETE.
            var navRoute = navigation == null ? null : NavigationHttp.Route.match(path);
            var controlRoute = controls == null ? null : ControlHttp.Route.match(path);
            boolean writable = route != null && "POST".equals(route.method());
            boolean post = "POST".equals(method);
            boolean acceptsBody = writable && post || navRoute != null && navRoute.acceptsBody(method)
                    || controlRoute != null && controlRoute.acceptsBody(method);
            // Closing before a response prevents the JDK server from draining an unneeded body.
            if (!acceptsBody && hasRequestBody(headers)) return;
            // Reads keep the connection for the next poll. The JDK server parks idle connections on its
            // selector rather than a worker thread. A request with a body never shares its connection.
            if (hasRequestBody(headers)) response.set("Connection", "close");
            if (target.isAbsolute() || target.getRawAuthority() != null || !isLocalRequest(headers)) {
                if (hasRequestBody(headers)) exchange.sendResponseHeaders(403, -1);
                else sendText(exchange, 403, "Forbidden");
            } else if (navRoute != null || controlRoute != null) {
                response.set("X-Observatory-Run", run);
                JsonRequests.Response json = (body, revalidate) -> {
                    // Reads revalidate like other keyed data; writes and guidance are never stored.
                    if (revalidate) sendPayload(exchange, HttpPayload.of(body));
                    else send(exchange, 200, JSON, body);
                };
                if (navRoute != null) {
                    navigation.serve(exchange, navRoute, expectedAuthorization, telemetryAuthorization,
                            managementAuthorization, json);
                } else {
                    controls.serve(exchange, controlRoute, expectedAuthorization, telemetryAuthorization,
                            managementAuthorization, json);
                }
            } else if (assets.canUpdate() && WEB_UPDATE_PATH.equals(path)) {
                serveWebUpdate(exchange, target.getRawQuery());
            } else if (writable && route.accepts(target.getRawQuery())) {
                if (post) {
                    deferred = dispatch(exchange, match);
                } else {
                    response.set("Allow", "POST");
                    sendText(exchange, 405, "Method not allowed");
                }
            } else if (writable && post) {
                exchange.sendResponseHeaders(404, -1);
            } else if (!"GET".equals(method)) {
                response.set("Allow", "GET");
                sendText(exchange, 405, "Method not allowed");
            } else if (route == null && target.getRawQuery() == null && assets.resource(path) != null) {
                serveAsset(exchange, path, assets.resource(path));
            } else if (route == null || writable || !route.accepts(target.getRawQuery())) {
                sendText(exchange, 404, "Not found");
            } else {
                deferred = dispatch(exchange, match);
            }
        } finally {
            if (!deferred) exchange.close();
        }
    }

    /**
     * Enforces the route's credential scope, then runs its handler on the route's lane. Returns true when a build
     * worker now owns the exchange and will close it.
     */
    private boolean dispatch(HttpExchange exchange, HttpRoutes.Match match) throws IOException {
        var route = match.route();
        if (!authorize(exchange, route.scope())) return false;
        if (route.scope() != Scope.PUBLIC) {
            exchange.getResponseHeaders().set("X-Observatory-Run", run);
            // Which links may open the seed explorer, so a browser asks only when its key qualifies.
            if (sources.seed != null) exchange.getResponseHeaders().set(SEED_HEADER, sources.seedViewers ? "viewers" : "manage");
        }
        if (route.scope() == Scope.SEED) match = new HttpRoutes.Match(route, match.request().asManager(manager(exchange)));
        if (route.lane() != Lane.HEAVY) {
            route.handler().handle(exchange, match.request());
            return false;
        }
        var heavy = match;
        try {
            builds.execute(() -> build(exchange, heavy));
            return true;
        } catch (RejectedExecutionException busy) {
            exchange.getResponseHeaders().set("Retry-After", "1");
            sendText(exchange, 503, "The map is busy preparing other data");
            return false;
        }
    }

    private static void build(HttpExchange exchange, HttpRoutes.Match match) {
        try {
            match.route().handler().handle(exchange, match.request());
        } catch (IOException disconnected) {
            // The client left. Closing the exchange releases its connection.
        } catch (RuntimeException failure) {
            LOGGER.debug("Observatory could not prepare map data for {}", match.request().path(), failure);
            try {
                if (exchange.getResponseCode() == -1) {
                    exchange.getResponseHeaders().remove("Content-Encoding");
                    sendText(exchange, 500, "The map could not prepare this data");
                }
            } catch (IOException ignored) {
                // The connection closes with the exchange.
            }
        } finally {
            exchange.close();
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

    /** Browser files need no key. Generation paths are immutable; entry points revalidate. */
    private void serveAsset(HttpExchange exchange, String path, WebMapAssets.Asset asset) throws IOException {
        if (assetPayloads.size() > 256) assetPayloads.clear();
        var payload = assetPayloads.computeIfAbsent(asset, value -> {
            var body = HttpPayload.of(value.body());
            body.etag();
            body.gzip();
            return body;
        });
        sendRepresentation(exchange, payload, asset.contentType(),
                path.startsWith(WebMapAssets.PREFIX) ? IMMUTABLE : PUBLIC_REVALIDATE);
    }

    private void serveWebUpdate(HttpExchange exchange, String query) throws IOException {
        String method = exchange.getRequestMethod();
        if ("GET".equals(method) && query == null) {
            if (authorize(exchange, Scope.MAP)) sendWebStatus(exchange, assets.status());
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

    private void serveRename(HttpExchange exchange, Request request) throws IOException {
        var id = UUID.fromString(request.parameter(0));
        var headers = exchange.getRequestHeaders();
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
            result = sources.editing.rename().rename(id, name);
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

    private void serveMap(HttpExchange exchange, Request request) throws IOException {
        if (request.query() == null) {
            var frame = sources.frames.get();
            if (frame == null) unavailable(exchange, "Waiting for the first map snapshot");
            else sendPayload(exchange, frame);
            return;
        }
        var part = PartQuery.parse(request.query());
        if (part.dimension() != null && !MapDetail.validDimension(part.dimension())) {
            sendText(exchange, 400, "Invalid map dimension");
            return;
        }
        var published = sources.parts.apply(part);
        if (published == null) {
            unavailable(exchange, "Waiting for the first map snapshot");
            return;
        }
        exchange.getResponseHeaders().set("X-Observatory-Sampled-At", Long.toString(published.sampledAt()));
        sendPayload(exchange, published.payload());
    }

    private void serveMaterials(HttpExchange exchange, Request request) throws IOException {
        if (request.query() == null) {
            var bank = sources.materials.get();
            if (bank == null) unavailable(exchange, "Waiting for the first material snapshot");
            else sendPayload(exchange, bank);
            return;
        }
        var queries = MapDetail.Query.materials(request.query());
        if (queries == null) {
            sendText(exchange, 400, "Invalid saved detail scope");
            return;
        }
        var views = new ArrayList<MapDetail.View>();
        for (var query : queries) {
            var view = sources.detail.views().apply(query);
            if (view == null) {
                unavailable(exchange, "Waiting for saved terrain detail");
                return;
            }
            views.add(view);
        }
        var bank = sources.detail.materials().apply(views);
        if (bank == null) unavailable(exchange, "Waiting for saved terrain detail");
        else sendPayload(exchange, bank);
    }

    private void serveAtlas(HttpExchange exchange, Request request) throws IOException {
        sendSnapshot(exchange, sources.atlas.get(), "Waiting for the explored terrain cache");
    }

    private void serveAtlasIndex(HttpExchange exchange, Request request) throws IOException {
        String dimension = MapDetail.indexDimension(request.query());
        if (dimension == null) {
            sendText(exchange, 400, "Invalid atlas dimension");
            return;
        }
        sendSnapshot(exchange, sources.archive.index().apply(dimension), "Waiting for the explored terrain cache");
    }

    private void serveAtlasRegion(HttpExchange exchange, Request request) throws IOException {
        var query = MapDetail.atlasRegion(request.query());
        if (query == null) {
            sendText(exchange, 400, "Invalid atlas region");
            return;
        }
        sendSnapshot(exchange, sources.archive.regions().apply(query), "Waiting for the explored terrain cache");
    }

    private void sendSnapshot(HttpExchange exchange, MapAtlas.Snapshot snapshot, String waiting) throws IOException {
        if (snapshot == null) unavailable(exchange, waiting);
        else sendPayload(exchange, snapshot.payload());
    }

    private void serveDetail(HttpExchange exchange, Request request) throws IOException {
        var query = MapDetail.Query.parse(request.query());
        if (query == null) {
            sendText(exchange, 400, "Invalid saved detail scope");
            return;
        }
        var view = sources.detail.views().apply(query);
        if (view == null) unavailable(exchange, "Waiting for saved terrain detail");
        else sendPayload(exchange, view.payload());
    }

    private void serveDetailIndex(HttpExchange exchange, Request request) throws IOException {
        String dimension = MapDetail.indexDimension(request.query());
        if (dimension == null) {
            sendText(exchange, 400, "Invalid saved detail dimension");
            return;
        }
        sendSnapshot(exchange, sources.detail.index().apply(dimension), "Waiting for saved terrain detail");
    }

    private void serveDiagnostics(HttpExchange exchange, Request request) throws IOException {
        var query = MapDiagnostics.Query.parse(request.query());
        if (query == null) {
            sendText(exchange, 400, "Invalid diagnostics scope");
            return;
        }
        var frame = sources.diagnostics.apply(query);
        if (frame == null) {
            exchange.getResponseHeaders().set("Retry-After", "1");
            sendText(exchange, 503, "Waiting for diagnostics");
            return;
        }
        sendPayload(exchange, frame);
    }

    private void serveCapabilities(HttpExchange exchange, Request request) throws IOException {
        sendTelemetry(exchange, sources.telemetry.capabilities(), true);
    }

    private void serveAirships(HttpExchange exchange, Request request) throws IOException {
        sendTelemetry(exchange, sources.telemetry.airships(), true);
    }

    private void serveAirship(HttpExchange exchange, Request request) throws IOException {
        sendTelemetry(exchange, sources.telemetry.airship(UUID.fromString(request.parameter(0))), false);
    }

    private void serveTrajectory(HttpExchange exchange, Request request) throws IOException {
        var id = UUID.fromString(request.parameter(0));
        if (request.query() == null) {
            sendTelemetry(exchange, sources.telemetry.trajectory(id), false);
            return;
        }
        var since = SINCE_QUERY.matcher(request.query());
        long sequence;
        try {
            if (!since.matches() || !SEQUENCE.matcher(since.group(1)).matches()) throw new NumberFormatException();
            sequence = Long.parseLong(since.group(1));
        } catch (NumberFormatException invalid) {
            sendText(exchange, 400, "Use since= with a non-negative capture sequence.");
            return;
        }
        sendTelemetry(exchange, sources.telemetry.trajectory(id, sequence), false);
    }

    private static void sendTelemetry(HttpExchange exchange, HttpPayload payload, boolean pending) throws IOException {
        if (payload != null) {
            sendPayload(exchange, payload);
        } else if (pending) {
            exchange.getResponseHeaders().set("Retry-After", "2");
            sendText(exchange, 503, "Waiting for the first telemetry snapshot");
        } else {
            sendText(exchange, 404, "Not found");
        }
    }

    private static void unavailable(HttpExchange exchange, String waiting) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "2");
        sendText(exchange, 503, waiting);
    }

    /** Sends keyed JSON that only the requesting browser may keep, and only after revalidating it. */
    private static void sendPayload(HttpExchange exchange, HttpPayload payload) throws IOException {
        sendRepresentation(exchange, payload, JSON, PRIVATE_REVALIDATE);
    }

    /** Answers a matching validator with 304, or sends the payload in the negotiated encoding. */
    private static void sendRepresentation(HttpExchange exchange, HttpPayload payload, String contentType,
            String cacheControl) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Cache-Control", cacheControl);
        if (notModified(exchange, payload.etag())) return;
        byte[] body = payload.bytes();
        if (body.length >= HttpPayload.MIN_GZIP_BYTES && acceptsGzip(exchange)) {
            byte[] compressed = payload.gzip();
            if (compressed != body) {
                body = compressed;
                headers.set("Content-Encoding", "gzip");
            }
        }
        send(exchange, 200, contentType, body);
    }

    private static boolean notModified(HttpExchange exchange, String etag) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Vary", "Accept-Encoding");
        String tag = acceptsGzip(exchange) && !etag.startsWith("W/") ? "W/" + etag : etag;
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

    private static boolean acceptsGzip(HttpExchange exchange) {
        return HttpPayload.acceptsGzip(exchange.getRequestHeaders().get("Accept-Encoding"));
    }

    private boolean authorize(HttpExchange exchange, Scope scope) throws IOException {
        if (scope == Scope.PUBLIC) return true;
        List<String> credentials = exchange.getRequestHeaders().get("Authorization");
        if (credentials != null && credentials.size() == 1) {
            byte[] actual = utf8(credentials.getFirst());
            boolean allowed = switch (scope) {
                case MANAGE -> MessageDigest.isEqual(managementAuthorization, actual);
                case SEED -> managementAuthorization != null && MessageDigest.isEqual(managementAuthorization, actual)
                        || sources.seedViewers && MessageDigest.isEqual(expectedAuthorization, actual);
                case TELEMETRY -> MessageDigest.isEqual(expectedAuthorization, actual)
                        || telemetryAuthorization != null && MessageDigest.isEqual(telemetryAuthorization, actual);
                default -> MessageDigest.isEqual(expectedAuthorization, actual);
            };
            if (allowed) return true;
        }
        exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
        switch (scope) {
            case MANAGE -> exchange.sendResponseHeaders(401, -1);
            case SEED -> sendText(exchange, 401, sources.seedViewers ? "Map access key required"
                    : "The seed explorer needs the management link");
            case TELEMETRY -> sendText(exchange, 401, "Telemetry access key required");
            default -> sendText(exchange, 401, "Map access key required");
        }
        return false;
    }

    /** Whether the request carries the management key. Only called after authorization. */
    private boolean manager(HttpExchange exchange) {
        List<String> credentials = exchange.getRequestHeaders().get("Authorization");
        return managementAuthorization != null && credentials != null && credentials.size() == 1
                && MessageDigest.isEqual(managementAuthorization, utf8(credentials.getFirst()));
    }

    private void serveSeed(HttpExchange exchange, SeedExplorerRoutes.Route route, Request request) throws IOException {
        var reply = sources.seed.serve(route, request.query(), request.manager());
        if (reply.status() == 200 && reply.payload() != null) {
            sendPayload(exchange, reply.payload());
            return;
        }
        if (reply.retryAfter() > 0) exchange.getResponseHeaders().set("Retry-After", Integer.toString(reply.retryAfter()));
        sendText(exchange, reply.status(), reply.text() == null ? "" : reply.text());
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

    /** Published sources for one listener. Each optional source enables its routes. */
    static final class Builder {
        private final Supplier<HttpPayload> frames;
        private Function<PartQuery, PublishedPart> parts;
        private Supplier<HttpPayload> materials;
        private Supplier<MapAtlas.Snapshot> atlas;
        private SavedAtlas archive;
        private Function<MapDiagnostics.Query, HttpPayload> diagnostics;
        private SavedDetail detail;
        private Telemetry telemetry;
        private String telemetryToken;
        private String key;
        private AirshipEditing editing;
        private NavigationHttp navigation;
        private ControlHttp controls;
        private WebMapAssets browserAssets;
        private SeedExplorerRoutes seed;
        private boolean seedViewers;

        private Builder(Supplier<HttpPayload> frames) { this.frames = Objects.requireNonNull(frames, "frames"); }

        Builder parts(Function<PartQuery, PublishedPart> parts) { this.parts = parts; return this; }
        Builder materials(Supplier<HttpPayload> materials) { this.materials = materials; return this; }
        Builder atlas(Supplier<MapAtlas.Snapshot> atlas) { this.atlas = atlas; return this; }
        Builder archive(SavedAtlas archive) { this.archive = archive; return this; }
        Builder diagnostics(Function<MapDiagnostics.Query, HttpPayload> diagnostics) {
            this.diagnostics = diagnostics;
            return this;
        }
        Builder detail(SavedDetail detail) { this.detail = detail; return this; }

        /** The optional token is a narrower credential for telemetry routes only. */
        Builder telemetry(Telemetry telemetry, String token) {
            this.telemetry = telemetry;
            this.telemetryToken = token;
            return this;
        }

        /** Restores a saved map key. A new random key is issued when none is supplied. */
        Builder key(String key) { this.key = key; return this; }
        Builder editing(AirshipEditing editing) { this.editing = editing; return this; }
        /** Shared pins and approaches. They use the map, telemetry and management credentials. */
        Builder navigation(NavigationHttp navigation) { this.navigation = navigation; return this; }
        /** The ship control relay. Controllers use their own tokens; reads and commands use the listener's keys. */
        Builder controls(ControlHttp controls) { this.controls = controls; return this; }
        /** Browser files, including staged bundle updates. The JAR's built-in files are used when omitted. */
        Builder browserAssets(WebMapAssets assets) { this.browserAssets = assets; return this; }

        /**
         * The seed explorer. The management key can always read it; {@code viewers} also admits the map key. The
         * seed number itself is only ever given to the management key.
         */
        Builder seed(SeedExplorerRoutes seed, boolean viewers) {
            this.seed = seed;
            this.seedViewers = viewers;
            return this;
        }

        MapHttp start(int port) throws IOException { return MapHttp.start(port, this); }

        @Override public String toString() { return "MapHttp.Builder[sources]"; }
    }

    record SavedDetail(Function<MapDetail.Query, MapDetail.View> views, Function<List<MapDetail.View>, HttpPayload> materials,
            Function<String, MapAtlas.Snapshot> index) {}

    enum FramePart { MARKERS, TERRAIN, MODELS }

    /**
     * A {@code part=} request with an optional {@code dimension=} filter, in either order. The part name is matched
     * exactly. The dimension is decoded here and validated after authorization.
     */
    record PartQuery(FramePart part, String dimension) {
        PartQuery(FramePart part) { this(part, null); }

        static PartQuery parse(String raw) {
            if (raw == null || raw.length() > 512) return null;
            FramePart part = null;
            String dimension = null;
            var fields = raw.split("&", -1);
            if (fields.length > 2) return null;
            for (String field : fields) {
                if (field.startsWith("part=") && part == null) {
                    part = switch (field.substring("part=".length())) {
                        case "markers" -> FramePart.MARKERS;
                        case "terrain" -> FramePart.TERRAIN;
                        case "models" -> FramePart.MODELS;
                        default -> null;
                    };
                    if (part == null) return null;
                } else if (field.startsWith("dimension=") && dimension == null) {
                    try {
                        dimension = URLDecoder.decode(field.substring("dimension=".length()), StandardCharsets.UTF_8);
                    } catch (IllegalArgumentException malformed) {
                        dimension = "";
                    }
                } else {
                    return null;
                }
            }
            return part == null ? null : new PartQuery(part, dimension);
        }
    }

    record PublishedPart(long sampledAt, HttpPayload payload) {}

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
        HttpPayload capabilities();
        HttpPayload airships();
        HttpPayload airship(UUID id);
        HttpPayload trajectory(UUID id);

        /** Samples newer than {@code since}, or the whole trail with {@code delta=false} when it cannot continue. */
        HttpPayload trajectory(UUID id, long since);
    }

}
