package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * The seed routes' access policy: the management key always opens them, the map key only when the
 * server shares the seed explorer with view-only links, and the service learns which of the two asked
 * (the seed number is for the manager only). A server with the seed explorer off has no seed routes.
 */
class SeedHttpTest {
    private static final String SEED = "/api/v1/seed?dimension=minecraft:overworld";

    @Test
    void theManagementKeyOpensTheSeedRoutesAndTheMapKeyDoesNotUnlessShared() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        var routes = new Recorder(SeedExplorerRoutes.Reply.json(HttpPayload.of(utf8("{\"schemaVersion\":1}"))));
        try (var map = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, false).start(0);
                var client = HttpClient.newHttpClient()) {
            var managed = get(client, map, SEED, manage);
            assertEquals(200, managed.statusCode());
            assertEquals(List.of("SUMMARY dimension=minecraft:overworld true"), routes.calls);

            var viewer = get(client, map, "/api/v1/seed/biomes?dimension=minecraft:overworld&level=0&x=0&z=0&y=surface", view);
            assertEquals(401, viewer.statusCode());
            assertEquals("The seed explorer needs the management link", viewer.body());
            assertEquals(401, get(client, map, SEED, null).statusCode());
            assertEquals(401, get(client, map, SEED, "not-a-key").statusCode());
            // Refused requests never reach the service.
            assertEquals(1, routes.calls.size());
        }
    }

    @Test
    void aSharedSeedExplorerAcceptsTheMapKeyButTellsTheServiceItIsNotTheManager() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        var routes = new Recorder(SeedExplorerRoutes.Reply.json(HttpPayload.of(utf8("{}"))));
        try (var map = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, true).start(0);
                var client = HttpClient.newHttpClient()) {
            assertEquals(200, get(client, map, "/api/v1/seed/slime?dimension=minecraft:overworld&x=-1&z=2", view).statusCode());
            assertEquals(200, get(client, map, "/api/v1/seed/drift?dimension=minecraft:overworld&x=0&z=0", manage).statusCode());
            assertEquals(List.of("SLIME dimension=minecraft:overworld&x=-1&z=2 false", "DRIFT dimension=minecraft:overworld&x=0&z=0 true"),
                    routes.calls);
            var refused = get(client, map, SEED, null);
            assertEquals(401, refused.statusCode());
            assertEquals("Map access key required", refused.body());
        }
    }

    @Test
    void preparingAnswersAcceptedWithARetryAndKeepsTheResponseUncached() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        var routes = new Recorder(SeedExplorerRoutes.Reply.preparing());
        try (var map = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, false).start(0);
                var client = HttpClient.newHttpClient()) {
            var response = get(client, map, "/api/v1/seed/structures?dimension=minecraft:overworld&level=0&x=0&z=0", manage);
            assertEquals(202, response.statusCode());
            assertEquals("1", response.headers().firstValue("Retry-After").orElse(""));
            assertTrue(response.headers().firstValue("X-Observatory-Run").isPresent());
        }
    }

    @Test
    void withTheSeedExplorerOffThereAreNoSeedRoutes() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        try (var map = MapHttp.builder(() -> null).key(view).editing(editing(manage)).start(0);
                var client = HttpClient.newHttpClient()) {
            var response = get(client, map, SEED, manage);
            assertEquals(404, response.statusCode());
            assertFalse(response.body().contains("seed"));
        }
    }

    @Test
    void mapResponsesTellTheBrowserWhichLinksMayOpenTheSeedExplorer() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        var routes = new Recorder(SeedExplorerRoutes.Reply.json(HttpPayload.of(utf8("{}"))));
        try (var managed = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, false).start(0);
                var shared = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, true).start(0);
                var off = MapHttp.builder(() -> null).key(view).editing(editing(manage)).start(0);
                var client = HttpClient.newHttpClient()) {
            assertEquals("manage", seedHeader(get(client, managed, "/api/v1/map", view)));
            assertEquals("viewers", seedHeader(get(client, shared, "/api/v1/map", view)));
            assertEquals("", seedHeader(get(client, off, "/api/v1/map", manage)));
            // Nothing is said to a request the map refuses.
            assertEquals("", seedHeader(get(client, managed, "/api/v1/map", null)));
            assertTrue(routes.calls.isEmpty());
        }
    }

    @Test
    void writesToTheSeedRoutesAreRefused() throws Exception {
        String view = MapHttp.newKey();
        String manage = MapHttp.newKey();
        var routes = new Recorder(SeedExplorerRoutes.Reply.json(HttpPayload.of(utf8("{}"))));
        try (var map = MapHttp.builder(() -> null).key(view).editing(editing(manage)).seed(routes, true).start(0);
                var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + map.port() + SEED))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + manage)
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            try {
                int status = client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
                assertTrue(status == 405 || status == 404 || status == 403, "status " + status);
            } catch (IOException closed) {
                // The listener closes a connection that sends a body to a read-only route.
            }
            assertTrue(routes.calls.isEmpty());
        }
    }

    private static MapHttp.AirshipEditing editing(String manage) {
        return new MapHttp.AirshipEditing(manage, (id, name) -> utf8("{}"));
    }

    private static HttpResponse<String> get(HttpClient client, MapHttp map, String path, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + map.port() + path)).timeout(Duration.ofSeconds(5));
        if (key != null) request.header("Authorization", "Bearer " + key);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String seedHeader(HttpResponse<String> response) {
        return response.headers().firstValue(MapHttp.SEED_HEADER).orElse("");
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static final class Recorder implements SeedExplorerRoutes {
        final List<String> calls = new CopyOnWriteArrayList<>();
        private final Reply reply;

        Recorder(Reply reply) {
            this.reply = reply;
        }

        @Override
        public Reply serve(Route route, String query, boolean manager) {
            calls.add(route + " " + query + " " + manager);
            return reply;
        }
    }
}
