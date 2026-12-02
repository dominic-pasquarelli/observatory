package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.api.AirshipTelemetry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NavigationHttpTest {
    private static final String MARKERS = "/api/v1/markers";
    private static final String APPROACHES = "/api/v1/approaches";
    private static final String DIMENSION = "minecraft:overworld";
    private static final String SCOPE = "?dimension=minecraft%3Aoverworld";
    private static final String DOCK = """
            {"label":"North dock","dimension":"minecraft:overworld","category":"dock","x":1,"y":65,"z":3}
            """;
    private static final String ROUTE = """
            {"name":"North approach","dimension":"minecraft:overworld","expectedRevision":0,"gates":[
                {"name":"Entry","x":0,"y":100,"z":12,"headingDegrees":0,
                  "horizontalTolerance":3,"verticalTolerance":2,"headingToleranceDegrees":10},
                {"name":"Dock","x":0,"y":64,"z":0,"headingDegrees":0,
                  "horizontalTolerance":2,"verticalTolerance":1,"headingToleranceDegrees":5,"maxSpeed":1}
            ]}
            """;

    @TempDir Path world;
    private final String read = MapHttp.newKey();
    private final String manage = MapHttp.newKey();
    private final String telemetry = MapHttp.newKey();
    private final String publisher = MapHttp.newKey();
    private final String otherPublisher = MapHttp.newKey();

    @Test
    void publishersUseSeparateNamespaceAndReadKeysCannotWrite() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            assertEquals(401, request(client, map, "GET", MARKERS + SCOPE, null, null).statusCode());
            assertEquals(401, request(client, map, "GET", MARKERS + SCOPE, publisher, null).statusCode());
            assertEquals(401, request(client, map, "PUT", MARKERS + "/dock", read, DOCK).statusCode());
            assertEquals(401, request(client, map, "PUT", MARKERS + "/dock", telemetry, DOCK).statusCode());

            assertEquals("manual", json(request(client, map, "PUT", MARKERS + "/dock", manage, DOCK)).get("source").getAsString());
            assertEquals("radar", json(request(client, map, "PUT", MARKERS + "/dock", publisher, DOCK)).get("source").getAsString());
            assertEquals(404, request(client, map, "DELETE", MARKERS + "/dock", otherPublisher, null).statusCode());
            assertEquals(403, request(client, map, "DELETE", MARKERS + "/dock?source=manual", publisher, null).statusCode());
            assertEquals(400, request(client, map, "PUT", MARKERS + "/dock", publisher,
                    DOCK.replace("\"x\":1", "\"source\":\"manual\",\"x\":1")).statusCode());
            assertEquals(400, request(client, map, "PUT", MARKERS + "/dock", manage,
                    DOCK.replace("\"x\":1", "\"x\":1,\"x\":2")).statusCode());
            assertEquals(400, request(client, map, "GET", MARKERS + SCOPE + "&dimension=minecraft:the_nether", read, null).statusCode());
            assertEquals(413, request(client, map, "PUT", MARKERS + "/dock", manage, " ".repeat(32_769)).statusCode());

            var list = request(client, map, "GET", MARKERS + SCOPE, telemetry, null);
            var payload = json(list);
            assertEquals(store.worldId().toString(), payload.get("worldId").getAsString());
            assertEquals(2, payload.getAsJsonArray("markers").size());
            String etag = list.headers().firstValue("ETag").orElseThrow();
            var conditional = HttpRequest.newBuilder(uri(map, MARKERS + SCOPE))
                    .header("If-None-Match", etag).header("Authorization", "Bearer " + read).build();
            assertEquals(304, client.send(conditional, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(204, request(client, map, "DELETE", MARKERS + "/dock?source=radar", manage, null).statusCode());
            assertEquals(1, json(request(client, map, "GET", MARKERS + SCOPE, read, null)).getAsJsonArray("markers").size());
        }
        try (var restored = save()) {
            assertEquals("manual", restored.markerSnapshot(DIMENSION).markers().getFirst().source());
        }
    }

    @Test
    void revisionsAndGuidanceFollowSaveAndListenerLifetimes() throws Exception {
        UUID ship = UUID.randomUUID();
        String route = APPROACHES + "/north";
        String guidance = route + "/guidance?airshipId=" + ship + "&gate=1";
        var atDock = new AirshipTelemetry.State(ship, DIMENSION, "Test ship",
                new AirshipTelemetry.Vector(0, 64, 0), new AirshipTelemetry.Orientation(0, 1, 0, 0), 180.0,
                new AirshipTelemetry.Vector(0, 0, 0), null);
        String previousRun;
        UUID worldId;
        try (var store = new SavedNavigation(world, () -> Optional.of(new AirshipTelemetry.Snapshot(
                        1, System.currentTimeMillis(), 8, 4, "available", false, List.of(atDock))), id -> Optional.empty());
                var map = open(store); var client = HttpClient.newHttpClient()) {
            worldId = store.worldId();
            assertEquals(401, request(client, map, "PUT", route, publisher, ROUTE).statusCode());
            var saved = json(request(client, map, "PUT", route, manage, ROUTE));
            assertEquals(1, saved.get("revision").getAsLong());
            assertEquals(409, request(client, map, "PUT", route, manage, ROUTE).statusCode());
            assertEquals(400, request(client, map, "DELETE", route, manage, null).statusCode());
            var observed = request(client, map, "GET", guidance, telemetry, null);
            previousRun = observed.headers().firstValue("X-Observatory-Run").orElseThrow();
            var reading = json(observed);
            assertEquals("ready", reading.get("status").getAsString());
            assertEquals(worldId.toString(), reading.get("worldId").getAsString());
            assertEquals(1, reading.get("revision").getAsLong());
            assertTrue(reading.get("withinGate").getAsBoolean());
            assertEquals(0.0, reading.get("noseHeadingDegrees").getAsDouble());
            assertFalse(reading.has("groundTrackDegrees"));
            assertEquals(400, request(client, map, "GET", guidance + "&offsetX=1", read, null).statusCode());
            assertEquals(404, request(client, map, "GET", APPROACHES + "/draft?airshipId=" + ship, read, null).statusCode());
        }

        try (var restored = save(); var map = open(restored); var client = HttpClient.newHttpClient()) {
            var response = request(client, map, "GET", route, read, null);
            assertNotEquals(previousRun, response.headers().firstValue("X-Observatory-Run").orElseThrow());
            assertEquals(worldId.toString(), json(response).get("worldId").getAsString());
            assertEquals(1, json(response).get("revision").getAsLong());
            assertEquals(409, request(client, map, "DELETE", route + "?expectedRevision=2", manage, null).statusCode());
            assertEquals(204, request(client, map, "DELETE", route + "?expectedRevision=1", manage, null).statusCode());
            assertEquals(2, json(request(client, map, "PUT", route, manage, ROUTE)).get("revision").getAsLong());
        }
    }

    @Test
    void rejectsAmbiguousPublisherCredentialsWithoutEchoingThem() throws Exception {
        try (var store = save()) {
            assertThrows(IOException.class, () -> new NavigationHttp(store,
                    "{\"first\":\"" + publisher + "\",\"second\":\"" + publisher + "\"}"));
            var configured = new NavigationHttp(store, "{\"first\":\"" + telemetry + "\"}");
            var failure = assertThrows(IOException.class, () -> configured.requireSeparateCredentials(read, telemetry, manage));
            assertFalse(failure.getMessage().contains(telemetry));
        }
    }

    private SavedNavigation save() throws IOException {
        return new SavedNavigation(world, Optional::empty, id -> Optional.empty());
    }

    private MapHttp open(SavedNavigation store) throws IOException {
        var navigation = new NavigationHttp(store, "{\"radar\":\"" + publisher + "\",\"weather\":\"" + otherPublisher + "\"}");
        // The telemetry token is set without a telemetry source: navigation reads accept it.
        return MapHttp.builder(MapHttp.payloads(() -> null)).telemetry(null, telemetry).key(read)
                .editing(new MapHttp.AirshipEditing(manage, (id, name) -> null)).navigation(navigation).start(0);
    }

    private static HttpResponse<String> request(HttpClient client, MapHttp map, String method, String path,
            String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri(map, path)).timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(MapHttp map, String path) { return URI.create("http://127.0.0.1:" + map.port() + path); }

    private static JsonObject json(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
