package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AreaSurveys;
import dev.observatory.api.ShipControls;
import dev.observatory.control.NavigationReferences;
import dev.observatory.control.ShipControlRelay;
import dev.observatory.control.survey.SurveyManager;
import dev.observatory.control.survey.SurveyPlanner;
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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ControlHttpTest {
    private static final UUID SHIP = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    private static final String CONTROLS = "/api/v1/airships/" + SHIP + "/controls";
    private static final String COMMANDS = "/api/v1/airships/" + SHIP + "/commands";
    private static final String MANIFEST = """
            {"label":"Bridge computer","ttlSeconds":30,"flight":["flight.vertical","flight.goto","flight.land"],
             "controls":[
              {"id":"generator","label":"Generator","group":"Power","type":"toggle","value":false},
              {"id":"horn","label":"Horn","type":"button"},
              {"id":"cargo","label":"Cargo winch","group":"Winches","type":"winch","min":0,"max":32,"unit":"blocks",
               "value":4,"motion":"stopped"}
            ]}
            """;
    private static final String PAD = """
            {"name":"Roof pad","category":"landing_pad","dimension":"minecraft:overworld","x":0,"y":64,"z":0,
              "radius":6,"expectedRevision":0}
            """;

    @TempDir Path world;
    private final String read = MapHttp.newKey();
    private final String manage = MapHttp.newKey();
    private final String telemetry = MapHttp.newKey();
    private final String publisher = MapHttp.newKey();
    private final String bridge = MapHttp.newKey();
    private final String autopilot = MapHttp.newKey();
    private final AtomicReference<AirshipTelemetry.Snapshot> frame = new AtomicReference<>();

    @Test
    void scopesSeparateReadersCommandersAndControllers() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            var empty = json(request(client, map, "GET", CONTROLS, read, null));
            assertEquals(1, empty.get("schemaVersion").getAsInt());
            assertEquals("none", empty.get("state").getAsString());
            assertFalse(empty.get("canCommand").getAsBoolean());
            assertEquals(9, empty.getAsJsonArray("intents").size());
            assertTrue(json(request(client, map, "GET", CONTROLS, manage, null)).get("canCommand").getAsBoolean());
            assertFalse(json(request(client, map, "GET", CONTROLS, telemetry, null)).get("canCommand").getAsBoolean());
            for (String token : new String[]{null, bridge, publisher}) {
                assertEquals(401, request(client, map, "GET", CONTROLS, token, null).statusCode());
            }
            var unheld = request(client, map, "POST", COMMANDS, manage, command("horn", "press", null));
            assertEquals(409, unheld.statusCode());
            assertEquals("No controller holds this airship.", unheld.body());

            for (String token : new String[]{null, read, telemetry, manage, publisher}) {
                var refused = request(client, map, "PUT", CONTROLS, token, MANIFEST);
                assertEquals(401, refused.statusCode());
                assertEquals("Controller token required", refused.body());
            }
            var hold = json(request(client, map, "PUT", CONTROLS, bridge, MANIFEST));
            assertTrue(hold.get("acquired").getAsBoolean());
            assertEquals("bridge", hold.get("controller").getAsString());
            var taken = request(client, map, "PUT", CONTROLS, autopilot, MANIFEST);
            assertEquals(409, taken.statusCode());
            assertEquals("Another controller holds this airship.", taken.body());
            assertEquals(409, request(client, map, "DELETE", CONTROLS, autopilot, null).statusCode());

            for (String token : new String[]{null, read, telemetry, publisher, bridge}) {
                var refused = request(client, map, "POST", COMMANDS, token, command("horn", "press", null));
                assertEquals(401, refused.statusCode());
                assertEquals("Management access key required", refused.body());
            }
            var queued = json(request(client, map, "POST", COMMANDS, manage, command("generator", "set", "true")));
            assertEquals("queued", queued.get("status").getAsString());
            String commandId = queued.get("commandId").getAsString();
            String acknowledge = COMMANDS + "/" + commandId;

            for (String token : new String[]{null, read, telemetry, manage}) {
                assertEquals(401, request(client, map, "GET", COMMANDS, token, null).statusCode());
                assertEquals(401, request(client, map, "POST", acknowledge, token, "{\"status\":\"completed\"}").statusCode());
            }
            assertEquals(409, request(client, map, "GET", COMMANDS, autopilot, null).statusCode());
            assertEquals(409, request(client, map, "POST", acknowledge, autopilot, "{\"status\":\"completed\"}").statusCode());
            var delivery = json(request(client, map, "GET", COMMANDS, bridge, null));
            var delivered = delivery.getAsJsonArray("commands").get(0).getAsJsonObject();
            assertEquals(commandId, delivered.get("commandId").getAsString());
            assertTrue(delivered.get("value").getAsBoolean());
            assertEquals(delivered.get("sequence").getAsLong(), delivery.get("cursor").getAsLong());

            var done = json(request(client, map, "POST", acknowledge, bridge,
                    "{\"status\":\"completed\",\"message\":\"Generator on\"}"));
            assertEquals("completed", done.get("status").getAsString());
            var unknown = request(client, map, "POST", COMMANDS + "/" + UUID.randomUUID(), bridge, "{\"status\":\"failed\"}");
            assertEquals(404, unknown.statusCode());
            assertEquals("Command not found.", unknown.body());
            var finished = request(client, map, "POST", acknowledge, bridge, "{\"status\":\"failed\"}");
            assertEquals(409, finished.statusCode());
            assertEquals("The command already has a different status.", finished.body());

            var status = json(request(client, map, "GET", CONTROLS, read, null));
            assertEquals("connected", status.get("state").getAsString());
            assertEquals("Bridge computer", status.getAsJsonObject("controller").get("label").getAsString());
            assertEquals("winch", status.getAsJsonArray("controls").get(2).getAsJsonObject().get("type").getAsString());
            var history = status.getAsJsonArray("history").get(0).getAsJsonObject();
            assertEquals("Generator on", history.get("message").getAsString());
            assertEquals(0, status.get("pendingCount").getAsInt());

            assertEquals(204, request(client, map, "DELETE", CONTROLS, bridge, null).statusCode());
            assertEquals(404, request(client, map, "DELETE", CONTROLS, bridge, null).statusCode());
            assertEquals("disconnected", json(request(client, map, "GET", CONTROLS, read, null)).get("state").getAsString());
            assertEquals(409, request(client, map, "POST", COMMANDS, manage, command("horn", "press", null)).statusCode());
            assertTrue(json(request(client, map, "PUT", CONTROLS, autopilot, MANIFEST)).get("acquired").getAsBoolean());
        }
    }

    @Test
    void fetchRevalidatesAndCommandsAnswerDistinctStatuses() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            json(request(client, map, "PUT", CONTROLS, bridge, MANIFEST));
            var first = request(client, map, "GET", COMMANDS + "?after=0", bridge, null);
            String etag = first.headers().firstValue("ETag").orElseThrow();
            assertEquals(304, conditional(client, map, COMMANDS + "?after=0", bridge, etag));
            json(request(client, map, "POST", COMMANDS, manage, command("horn", "press", null)));
            assertEquals(200, conditional(client, map, COMMANDS + "?after=0", bridge, etag));
            var delivery = request(client, map, "GET", COMMANDS + "?after=0", bridge, null);
            long cursor = json(delivery).get("cursor").getAsLong();
            assertEquals(304, conditional(client, map, COMMANDS + "?after=0", bridge,
                    delivery.headers().firstValue("ETag").orElseThrow()));
            assertNotEquals(etag, delivery.headers().firstValue("ETag").orElseThrow());
            assertEquals(0, json(request(client, map, "GET", COMMANDS + "?after=" + cursor, bridge, null))
                    .getAsJsonArray("commands").size());
            for (String query : new String[]{"?after=-1", "?after=x", "?after=1&after=2", "?since=0", "?after="}) {
                assertEquals(400, request(client, map, "GET", COMMANDS + query, bridge, null).statusCode(), query);
            }

            var invalid = request(client, map, "POST", COMMANDS, manage, command("cargo", "set", "33"));
            assertEquals(400, invalid.statusCode());
            assertTrue(invalid.body().startsWith("Invalid command: Winch length"), invalid.body());
            var undeclared = request(client, map, "POST", COMMANDS, manage, command("anchor", "press", null));
            assertEquals(409, undeclared.statusCode());
            assertEquals("The controller does not declare this control.", undeclared.body());
            var unsupported = request(client, map, "POST", COMMANDS, manage, command("flight.stop", "press", null));
            assertEquals("The controller does not support this flight intent.", unsupported.body());

            String request = command("horn", "press", null);
            var original = json(request(client, map, "POST", COMMANDS, manage, request));
            assertEquals(original, json(request(client, map, "POST", COMMANDS, manage, request)));
            var reused = request(client, map, "POST", COMMANDS, manage, request.replace("\"horn\"", "\"generator\"")
                    .replace("\"press\"", "\"set\"").replace("\"value\":null", "\"value\":true"));
            assertEquals(409, reused.statusCode());
            for (int index = 2; index < ShipControls.MAX_PENDING; index++) {
                json(request(client, map, "POST", COMMANDS, manage, command("horn", "press", null)));
            }
            var full = request(client, map, "POST", COMMANDS, manage, command("horn", "press", null));
            assertEquals(429, full.statusCode());
            assertEquals("1", full.headers().firstValue("Retry-After").orElseThrow());

            var patch = request(client, map, "PATCH", CONTROLS, bridge, null);
            assertEquals(405, patch.statusCode());
            assertEquals("GET, PUT, DELETE", patch.headers().firstValue("Allow").orElseThrow());
            assertEquals(405, request(client, map, "GET", COMMANDS + "/" + UUID.randomUUID(), bridge, null).statusCode());
            assertEquals(400, request(client, map, "GET", CONTROLS + "?verbose=1", read, null).statusCode());
        }
    }

    @Test
    void bodiesAreStrictAndBounded() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            var plain = HttpRequest.newBuilder(uri(map, CONTROLS)).header("Authorization", "Bearer " + bridge)
                    .header("Content-Type", "text/plain").PUT(HttpRequest.BodyPublishers.ofString(MANIFEST)).build();
            assertEquals(415, client.send(plain, HttpResponse.BodyHandlers.discarding()).statusCode());
            var duplicate = request(client, map, "PUT", CONTROLS, bridge, MANIFEST.replace("\"ttlSeconds\":30",
                    "\"ttlSeconds\":30,\"ttlSeconds\":60"));
            assertEquals(400, duplicate.statusCode());
            assertEquals("Malformed manifest", duplicate.body());
            var unknown = request(client, map, "PUT", CONTROLS, bridge, MANIFEST.replace("\"ttlSeconds\":30",
                    "\"ttlSeconds\":30,\"owner\":\"me\""));
            assertEquals(400, unknown.statusCode());
            assertTrue(unknown.body().startsWith("Invalid manifest: "), unknown.body());
            assertEquals(400, request(client, map, "PUT", CONTROLS, bridge, MANIFEST.replace("\"ttlSeconds\":30",
                    "\"ttlSeconds\":121")).statusCode());
            var large = request(client, map, "PUT", CONTROLS, bridge, MANIFEST + " ".repeat(65_536));
            assertEquals(413, large.statusCode());
            assertEquals("Manifest too large", large.body());

            json(request(client, map, "PUT", CONTROLS, bridge, MANIFEST));
            assertEquals(413, request(client, map, "POST", COMMANDS, manage,
                    command("horn", "press", null) + " ".repeat(4_096)).statusCode());
            String commandId = json(request(client, map, "POST", COMMANDS, manage, command("horn", "press", null)))
                    .get("commandId").getAsString();
            assertEquals(413, request(client, map, "POST", COMMANDS + "/" + commandId, bridge,
                    "{\"status\":\"accepted\"}" + " ".repeat(2_048)).statusCode());
            assertEquals(400, request(client, map, "POST", COMMANDS + "/" + commandId, bridge,
                    "{\"status\":\"expired\"}").statusCode());
            assertEquals(400, request(client, map, "POST", COMMANDS, manage,
                    "{\"control\":\"horn\",\"action\":\"press\",\"requestId\":\"" + UUID.randomUUID() + "\",\"value\":[]}")
                    .statusCode());
        }
    }

    @Test
    void controllerCredentialsMustBeDistinct() throws Exception {
        try (var store = save()) {
            var relay = relay(store);
            var duplicated = assertThrows(IOException.class, () -> new ControlHttp(relay,
                    "{\"bridge\":\"" + bridge + "\",\"autopilot\":\"" + bridge + "\"}"));
            assertFalse(duplicated.getMessage().contains(bridge));
            for (String settings : new String[]{"[]", "{\"Bridge\":\"" + bridge + "\"}", "{\"bridge\":\"short\"}",
                    "{\"bridge\":1}", "{\"bridge\":\"" + bridge + "\""}) {
                assertThrows(IOException.class, () -> new ControlHttp(relay, settings), settings);
            }
            for (String reused : new String[]{read, manage, telemetry, publisher}) {
                var navigation = new NavigationHttp(store, "{\"radar\":\"" + publisher + "\"}");
                var controls = new ControlHttp(relay, "{\"bridge\":\"" + reused + "\"}");
                var failure = assertThrows(IOException.class, () -> MapHttp.builder(MapHttp.payloads(() -> null))
                        .telemetry(null, telemetry).key(read).editing(new MapHttp.AirshipEditing(manage, (id, name) -> null))
                        .navigation(navigation).controls(controls).start(0));
                assertFalse(failure.getMessage().contains(reused));
            }
        }
    }

    @Test
    void routesLeaveTelemetryAndHazardsAlone() throws Exception {
        var source = new MapHttp.Telemetry() {
            @Override public HttpPayload capabilities() { return null; }
            @Override public HttpPayload airships() { return null; }
            @Override public HttpPayload airship(UUID id) { return HttpPayload.of("{\"telemetry\":true}".getBytes()); }
            @Override public HttpPayload trajectory(UUID id) { return null; }
            @Override public HttpPayload trajectory(UUID id, long since) { return null; }
        };
        try (var store = save(); var map = open(store, source); var client = HttpClient.newHttpClient()) {
            String airship = "/api/v1/airships/" + SHIP;
            assertEquals("{\"telemetry\":true}", request(client, map, "GET", airship, telemetry, null).body());
            assertTrue(json(request(client, map, "GET", airship + "/hazards", read, null)).has("lookaheadSeconds"));
            assertEquals(404, request(client, map, "GET", CONTROLS + "/extra", read, null).statusCode());
            assertEquals(404, request(client, map, "GET", airship.toUpperCase().replace("/API/V1/AIRSHIPS", "/api/v1/airships")
                    + "/controls", read, null).statusCode());
            assertEquals(404, request(client, map, "GET", "/api/v1/airships/ship/controls", read, null).statusCode());
        }
    }

    @Test
    void flightTargetsResolveInTheCraftsTelemetryDimension() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            json(request(client, map, "PUT", "/api/v1/zones/pad", manage, PAD));
            json(request(client, map, "PUT", CONTROLS, bridge, MANIFEST));
            var unknown = request(client, map, "POST", COMMANDS, manage, command("flight.land", "set", "\"pad\""));
            assertEquals(409, unknown.statusCode());
            assertEquals("The airship's dimension is unknown, so navigation references cannot be checked.", unknown.body());
            json(request(client, map, "POST", COMMANDS, manage, command("flight.goto", "set", "{\"x\":1,\"y\":80,\"z\":2}")));

            frame.set(snapshot("minecraft:overworld"));
            assertEquals("minecraft:overworld",
                    json(request(client, map, "GET", CONTROLS, read, null)).get("dimension").getAsString());
            var landing = json(request(client, map, "POST", COMMANDS, manage, command("flight.land", "set", "\"pad\"")));
            assertEquals("pad", landing.get("value").getAsString());
            var missing = request(client, map, "POST", COMMANDS, manage, command("flight.land", "set", "\"roof\""));
            assertEquals(409, missing.statusCode());
            assertEquals("The landing zone does not exist in the airship's dimension.", missing.body());
            assertEquals(409, request(client, map, "POST", COMMANDS, manage, command("flight.goto", "set", "\"dock\""))
                    .statusCode());

            frame.set(snapshot("minecraft:the_nether"));
            assertEquals(409, request(client, map, "POST", COMMANDS, manage, command("flight.land", "set", "\"pad\""))
                    .statusCode());
        }
    }

    private AirshipTelemetry.Snapshot snapshot(String dimension) {
        var state = new AirshipTelemetry.State(SHIP, dimension, "Test ship", new AirshipTelemetry.Vector(0, 80, 0),
                null, null, null, null);
        return new AirshipTelemetry.Snapshot(1, System.currentTimeMillis(), 1, 4, "available", false, List.of(state));
    }

    @Test
    void surveysAreReadByViewersAndChangedOnlyWithTheManagementKey() throws Exception {
        String survey = "/api/v1/airships/" + SHIP + "/survey";
        String body = "{\"area\":{\"minX\":0,\"minZ\":0,\"maxX\":255,\"maxZ\":255},\"altitude\":150,\"laneSpacing\":64}";
        try (var store = save(); var client = HttpClient.newHttpClient()) {
            var relay = relay(store);
            var surveys = new SurveyManager(relay, new SurveyManager.Sources() {
                @Override public Optional<AirshipTelemetry.Snapshot> telemetry() { return Optional.ofNullable(frame.get()); }

                @Override public SurveyManager.ChunkCoverage coverage() {
                    return new SurveyManager.ChunkCoverage() {
                        @Override public boolean mapped(String dimension, int x, int z) { return false; }

                        @Override public int capacity() { return 16_384; }
                    };
                }
            }, System::currentTimeMillis);
            var controls = new ControlHttp(relay, surveys, "{\"bridge\":\"" + bridge + "\"}");
            try (var map = MapHttp.builder(MapHttp.payloads(() -> null)).telemetry(null, telemetry).key(read)
                    .editing(new MapHttp.AirshipEditing(manage, (id, name) -> null)).controls(controls).start(0)) {
                var idle = json(request(client, map, "GET", survey, read, null));
                assertFalse(idle.has("survey"));
                assertEquals(SurveyPlanner.laneSpacing(8), idle.getAsJsonObject("suggestion").get("laneSpacing").getAsInt());
                for (String token : new String[]{null, read, telemetry, bridge}) {
                    var refused = request(client, map, "PUT", survey, token, body);
                    assertEquals(401, refused.statusCode());
                    assertEquals("Management access key required", refused.body());
                    assertEquals(401, request(client, map, "POST", survey + "/pause", token, null).statusCode());
                }
                assertEquals(401, request(client, map, "GET", survey, bridge, null).statusCode());
                assertEquals(400, request(client, map, "PUT", survey, manage, body.replace("\"maxZ\":255", "\"maxZ\":255.5")).statusCode());
                assertEquals(400, request(client, map, "PUT", survey, manage, body.replace("}", ",\"speed\":4}")).statusCode());
                assertEquals(400, request(client, map, "PUT", survey, manage, body.replace("255", "4095")).statusCode(),
                        "an area over the chunk limit");
                var blind = request(client, map, "PUT", survey, manage, body);
                assertEquals(409, blind.statusCode());
                assertEquals(AreaSurveys.Reason.NO_TELEMETRY.message(), blind.body());

                frame.set(new AirshipTelemetry.Snapshot(1, System.currentTimeMillis(), 1, 4, "available", false,
                        List.of(new AirshipTelemetry.State(SHIP, "minecraft:overworld", "Surveyor",
                                new AirshipTelemetry.Vector(0, 120, 0), null, null, null, null))));
                assertEquals(409, request(client, map, "PUT", survey, manage, body).statusCode(), "no controller yet");
                json(request(client, map, "PUT", CONTROLS, bridge, MANIFEST));
                var started = json(request(client, map, "PUT", survey, manage, body)).getAsJsonObject("survey");
                assertEquals("running", started.get("state").getAsString());
                assertEquals(255, started.getAsJsonObject("area").get("maxX").getAsInt());
                assertEquals("running", json(request(client, map, "GET", survey, telemetry, null))
                        .getAsJsonObject("survey").get("state").getAsString());
                assertEquals("paused", json(request(client, map, "POST", survey + "/pause", manage, null))
                        .getAsJsonObject("survey").get("state").getAsString());
                assertEquals("running", json(request(client, map, "POST", survey + "/resume", manage, null))
                        .getAsJsonObject("survey").get("state").getAsString());
                assertEquals("cancelled", json(request(client, map, "DELETE", survey, manage, null))
                        .getAsJsonObject("survey").get("state").getAsString());
                assertEquals(409, request(client, map, "POST", survey + "/resume", manage, null).statusCode());
                String other = "/api/v1/airships/" + UUID.randomUUID() + "/survey";
                assertEquals(404, request(client, map, "DELETE", other, manage, null).statusCode());
            }
        }
    }

    private SavedNavigation save() throws IOException {
        return new SavedNavigation(world, () -> Optional.ofNullable(frame.get()), id -> Optional.empty());
    }

    private ShipControlRelay relay(SavedNavigation store) {
        return new ShipControlRelay(NavigationReferences.of(() -> Optional.of(store), () -> Optional.ofNullable(frame.get())));
    }

    private MapHttp open(SavedNavigation store) throws IOException { return open(store, null); }

    private MapHttp open(SavedNavigation store, MapHttp.Telemetry source) throws IOException {
        var navigation = new NavigationHttp(store, "{\"radar\":\"" + publisher + "\"}");
        var controls = new ControlHttp(relay(store), "{\"bridge\":\"" + bridge + "\",\"autopilot\":\"" + autopilot + "\"}");
        return MapHttp.builder(MapHttp.payloads(() -> null)).telemetry(source, telemetry).key(read)
                .editing(new MapHttp.AirshipEditing(manage, (id, name) -> null)).navigation(navigation).controls(controls)
                .start(0);
    }

    private static String command(String control, String action, String value) {
        return "{\"control\":\"" + control + "\",\"action\":\"" + action + "\",\"value\":" + value
                + ",\"requestId\":\"" + UUID.randomUUID() + "\"}";
    }

    private static int conditional(HttpClient client, MapHttp map, String path, String token, String etag)
            throws Exception {
        var request = HttpRequest.newBuilder(uri(map, path))
                .header("If-None-Match", etag).header("Authorization", "Bearer " + token).build();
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
