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
    private static final String ZONES = "/api/v1/zones";
    private static final String OBSTRUCTIONS = "/api/v1/obstructions";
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

    private static final String PAD = """
            {"name":"Roof pad","category":"landing_pad","dimension":"minecraft:overworld","x":0,"y":64,"z":0,
              "radius":6,"headingDegrees":180,"maxTouchdownSpeed":null,"expectedRevision":0}
            """;
    private static final String TOWER = """
            {"name":"Mast","dimension":"minecraft:overworld","expectedRevision":0,
              "shape":{"type":"cylinder","x":0,"z":-120,"radius":3,"minY":0,"maxY":200}}
            """;
    // Entry north of the pad, then a quarter turn clockwise at 20 blocks to touchdown east of it.
    private static final String CIRCLING = """
            {"name":"Roof circuit","dimension":"minecraft:overworld","expectedRevision":0,"landingZoneId":"pad","gates":[
                {"name":"Entry","x":0,"y":80,"z":-20,"headingDegrees":90,
                  "horizontalTolerance":3,"verticalTolerance":2,"headingToleranceDegrees":10,"leg":null},
                {"name":"Touchdown","x":20,"y":64,"z":0,"headingDegrees":180,
                  "horizontalTolerance":2,"verticalTolerance":1,"headingToleranceDegrees":5,
                  "leg":{"type":"arc","turn":"right","centerX":0,"centerZ":0}}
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

    @Test
    void zonesAndObstructionsFollowTheApproachRevisionAndScopeRules() throws Exception {
        String zone = ZONES + "/pad";
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            for (String token : new String[]{null, read, telemetry, publisher}) {
                assertEquals(401, request(client, map, "PUT", zone, token, PAD).statusCode());
                assertEquals(401, request(client, map, "PUT", OBSTRUCTIONS + "/tower", token, TOWER).statusCode());
            }
            assertEquals(401, request(client, map, "GET", ZONES + SCOPE, publisher, null).statusCode());
            for (String invalid : new String[]{PAD.replace("\"radius\":6", "\"radius\":\"6\""),
                    PAD.replace("\"radius\":6", "\"radius\":6,\"slope\":1"), PAD.replace(",\"expectedRevision\":0", ""),
                    PAD.replace("\"radius\":6", "\"radius\":1025"), PAD.replace("\"category\":\"landing_pad\",", "")}) {
                assertEquals(400, request(client, map, "PUT", zone, manage, invalid).statusCode(), invalid);
            }

            var saved = json(request(client, map, "PUT", zone, manage, PAD));
            assertEquals(1, saved.get("revision").getAsLong());
            assertEquals(store.worldId().toString(), saved.get("worldId").getAsString());
            assertFalse(saved.has("maxTouchdownSpeed"));
            var conflict = request(client, map, "PUT", zone, manage, PAD);
            assertEquals(409, conflict.statusCode());
            assertEquals("Landing zone changed. Reload its current revision.", conflict.body());

            var list = request(client, map, "GET", ZONES + SCOPE, read, null);
            assertEquals(1, json(list).getAsJsonArray("zones").size());
            String etag = list.headers().firstValue("ETag").orElseThrow();
            assertEquals(304, conditional(client, map, ZONES + SCOPE, etag));
            json(request(client, map, "PUT", zone, manage, PAD.replace("\"expectedRevision\":0", "\"expectedRevision\":1")
                    .replace("\"radius\":6", "\"radius\":7")));
            assertEquals(200, conditional(client, map, ZONES + SCOPE, etag));
            assertEquals(7, json(request(client, map, "GET", zone, telemetry, null)).get("radius").getAsDouble());
            assertEquals(404, request(client, map, "GET", ZONES + "/missing", read, null).statusCode());
            assertEquals(400, request(client, map, "GET", ZONES, read, null).statusCode());

            var tower = json(request(client, map, "PUT", OBSTRUCTIONS + "/tower", manage, TOWER));
            assertEquals(4, tower.get("buffer").getAsDouble());
            assertEquals("cylinder", tower.getAsJsonObject("shape").get("type").getAsString());
            assertEquals(400, request(client, map, "PUT", OBSTRUCTIONS + "/hangar", manage,
                    TOWER.replace("\"type\":\"cylinder\"", "\"type\":\"cone\"")).statusCode());
            var obstructions = request(client, map, "GET", OBSTRUCTIONS + SCOPE, read, null);
            assertEquals("tower", json(obstructions).getAsJsonArray("obstructions").get(0).getAsJsonObject()
                    .get("id").getAsString());
            assertEquals(304, conditional(client, map, OBSTRUCTIONS + SCOPE,
                    obstructions.headers().firstValue("ETag").orElseThrow()));
            assertEquals(400, request(client, map, "DELETE", OBSTRUCTIONS + "/tower", manage, null).statusCode());
            assertEquals(409, request(client, map, "DELETE", OBSTRUCTIONS + "/tower?expectedRevision=2", manage, null)
                    .statusCode());
            assertEquals(204, request(client, map, "DELETE", OBSTRUCTIONS + "/tower?expectedRevision=1", manage, null)
                    .statusCode());
            assertEquals(404, request(client, map, "DELETE", OBSTRUCTIONS + "/tower?expectedRevision=0", manage, null)
                    .statusCode());
        }
    }

    @Test
    void approachesKeepLegsAndCannotLoseTheirLandingZone() throws Exception {
        String route = APPROACHES + "/roof";
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            var missing = request(client, map, "PUT", route, manage, CIRCLING);
            assertEquals(409, missing.statusCode());
            assertEquals("The landing zone does not exist in this dimension.", missing.body());
            json(request(client, map, "PUT", ZONES + "/pad", manage, PAD));
            var saved = json(request(client, map, "PUT", route, manage, CIRCLING));
            assertEquals("pad", saved.get("landingZoneId").getAsString());
            var leg = saved.getAsJsonArray("gates").get(1).getAsJsonObject().getAsJsonObject("leg");
            assertEquals("arc", leg.get("type").getAsString());
            assertEquals("right", leg.get("turn").getAsString());
            assertFalse(saved.getAsJsonArray("gates").get(0).getAsJsonObject().has("leg"));
            assertEquals(400, request(client, map, "PUT", APPROACHES + "/other", manage,
                    CIRCLING.replace("\"landingZoneId\"", "\"landingZone\"")).statusCode());
            assertEquals(400, request(client, map, "PUT", APPROACHES + "/other", manage,
                    CIRCLING.replace("\"centerX\":0", "\"centerX\":5")).statusCode(), "Radii must match");

            var inUse = request(client, map, "DELETE", ZONES + "/pad?expectedRevision=1", manage, null);
            assertEquals(409, inUse.statusCode());
            assertEquals("An approach uses this landing zone.", inUse.body());
            assertEquals(200, request(client, map, "GET", ZONES + "/pad", read, null).statusCode());
            assertEquals(204, request(client, map, "DELETE", route + "?expectedRevision=1", manage, null).statusCode());
            assertEquals(204, request(client, map, "DELETE", ZONES + "/pad?expectedRevision=1", manage, null).statusCode());
        }
    }

    @Test
    void geometryAndHazardsShareTheSavedReferenceAndTelemetry() throws Exception {
        UUID ship = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        // Over the entry gate, flying north at five blocks per second toward the mast.
        var flying = new AirshipTelemetry.State(ship, DIMENSION, "Test ship", new AirshipTelemetry.Vector(0, 70, -20),
                null, 180.0, new AirshipTelemetry.Vector(0, 0, -5), null);
        var telemetrySource = new MapHttp.Telemetry() {
            @Override public HttpPayload capabilities() { return null; }
            @Override public HttpPayload airships() { return null; }
            @Override public HttpPayload airship(UUID id) { return HttpPayload.of("{\"telemetry\":true}".getBytes()); }
            @Override public HttpPayload trajectory(UUID id) { return null; }
            @Override public HttpPayload trajectory(UUID id, long since) { return null; }
        };
        String hazards = "/api/v1/airships/" + ship + "/hazards";
        try (var store = new SavedNavigation(world, () -> Optional.of(new AirshipTelemetry.Snapshot(
                        1, System.currentTimeMillis(), 8, 4, "available", false, List.of(flying))), id -> Optional.empty());
                var map = open(store, telemetrySource); var client = HttpClient.newHttpClient()) {
            json(request(client, map, "PUT", ZONES + "/pad", manage, PAD));
            json(request(client, map, "PUT", APPROACHES + "/roof", manage, CIRCLING));
            json(request(client, map, "PUT", OBSTRUCTIONS + "/mast", manage, TOWER));

            var geometry = request(client, map, "GET", APPROACHES + "/roof/geometry?spacing=2", read, null);
            var reference = json(geometry);
            assertEquals(2, reference.get("spacing").getAsDouble());
            assertEquals(10 * Math.PI, reference.get("length").getAsDouble(), 1e-9);
            assertEquals(17, reference.getAsJsonArray("path").size());
            assertEquals(20, reference.getAsJsonArray("legs").get(0).getAsJsonObject().get("radius").getAsDouble());
            assertEquals(304, conditional(client, map, APPROACHES + "/roof/geometry?spacing=2",
                    geometry.headers().firstValue("ETag").orElseThrow()));
            for (String spacing : new String[]{"0.4", "65", "NaN", "1e400"}) {
                assertEquals(400, request(client, map, "GET", APPROACHES + "/roof/geometry?spacing=" + spacing, read, null)
                        .statusCode(), spacing);
            }
            assertEquals(400, request(client, map, "GET", APPROACHES + "/roof/geometry?gate=1", read, null).statusCode());
            assertEquals(404, request(client, map, "GET", APPROACHES + "/none/geometry", read, null).statusCode());

            var guidance = json(request(client, map, "GET", APPROACHES + "/roof/guidance?airshipId=" + ship
                    + "&gate=1&lookaheadSeconds=30", telemetry, null));
            assertEquals("arc", guidance.get("legType").getAsString());
            assertEquals(30, guidance.get("lookaheadSeconds").getAsDouble());
            assertEquals("mast", guidance.getAsJsonArray("conflicts").get(0).getAsJsonObject()
                    .get("obstructionId").getAsString());
            var zone = guidance.getAsJsonObject("landingZone");
            assertEquals(20, zone.get("horizontalDistance").getAsDouble(), 1e-9);
            assertFalse(zone.get("inside").getAsBoolean());
            assertEquals(400, request(client, map, "GET", APPROACHES + "/roof/guidance?airshipId=" + ship
                    + "&lookaheadSeconds=121", read, null).statusCode());

            // The buffered mast edge is 93 blocks ahead.
            var predicted = json(request(client, map, "GET", hazards + "?lookaheadSeconds=30", read, null));
            assertEquals("ready", predicted.get("status").getAsString());
            var conflict = predicted.getAsJsonArray("conflicts").get(0).getAsJsonObject();
            assertEquals(18.6, conflict.get("secondsToEntry").getAsDouble(), 1e-9);
            assertEquals(-113, conflict.getAsJsonObject("entry").get("z").getAsDouble(), 1e-9);
            assertTrue(json(request(client, map, "GET", hazards, manage, null)).getAsJsonArray("conflicts").isEmpty());
            assertEquals(401, request(client, map, "GET", hazards, null, null).statusCode());
            assertEquals(405, request(client, map, "DELETE", hazards, manage, null).statusCode());
            assertEquals(400, request(client, map, "GET", hazards + "?offsetX=1", read, null).statusCode());
            assertEquals(400, request(client, map, "GET", hazards + "?lookaheadSeconds=0", read, null).statusCode());
            assertEquals("reference_unavailable", json(request(client, map, "GET",
                    hazards + "?offsetX=1&offsetY=0&offsetZ=0", read, null)).get("status").getAsString());
            // Telemetry routes for the same craft are unaffected.
            assertEquals("{\"telemetry\":true}",
                    request(client, map, "GET", "/api/v1/airships/" + ship, telemetry, null).body());
            assertEquals(404, request(client, map, "GET", "/api/v1/airships/" + ship + "/hazard", telemetry, null)
                    .statusCode());
        }
    }

    private SavedNavigation save() throws IOException {
        return new SavedNavigation(world, Optional::empty, id -> Optional.empty());
    }

    private MapHttp open(SavedNavigation store) throws IOException {
        // The telemetry token is set without a telemetry source: navigation reads accept it.
        return open(store, null);
    }

    private MapHttp open(SavedNavigation store, MapHttp.Telemetry source) throws IOException {
        var navigation = new NavigationHttp(store, "{\"radar\":\"" + publisher + "\",\"weather\":\"" + otherPublisher + "\"}");
        return MapHttp.builder(MapHttp.payloads(() -> null)).telemetry(source, telemetry).key(read)
                .editing(new MapHttp.AirshipEditing(manage, (id, name) -> null)).navigation(navigation).start(0);
    }

    private int conditional(HttpClient client, MapHttp map, String path, String etag) throws Exception {
        var request = HttpRequest.newBuilder(uri(map, path))
                .header("If-None-Match", etag).header("Authorization", "Bearer " + read).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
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
