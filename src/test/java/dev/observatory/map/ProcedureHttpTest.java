package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcedureHttpTest {
    private static final String MARKERS = "/api/v1/markers/";
    private static final String ZONES = "/api/v1/zones/";
    private static final String AIRFIELDS = "/api/v1/airfields";
    private static final String PROCEDURES = "/api/v1/procedures";
    private static final String APPROACHES = "/api/v1/approaches/";
    private static final String FIXES = "/api/v1/fixes";
    private static final String SCOPE = "?dimension=minecraft%3Aoverworld";
    private static final String PAD = """
            {"name":"Roof pad","category":"landing_pad","dimension":"minecraft:overworld","x":0,"y":64,"z":0,
              "radius":6,"expectedRevision":0}
            """;
    private static final String FIELD = """
            {"name":"Sky harbor","ident":"SKY1","dimension":"minecraft:overworld","landingZoneIds":["pad"],
              "expectedRevision":0}
            """;
    private static final String SID = """
            {"name":"North One departure","kind":"sid","airfieldId":"field","dimension":"minecraft:overworld",
              "zoneId":"pad","expectedRevision":0,"points":[
                {"fixId":"north","minAltitude":80,"maxAltitude":95},
                {"fixId":"east","leg":{"type":"arc","turn":"right","centerX":0,"centerZ":0},"minAltitude":110,
                  "maxSpeed":20}]}
            """;
    private static final String STAR = """
            {"name":"North arrival","kind":"star","airfieldId":"field","dimension":"minecraft:overworld",
              "expectedRevision":0,"points":[{"fixId":"far","maxSpeed":30},
                {"fixId":"north","minAltitude":100,"maxAltitude":100,"leg":null}]}
            """;
    // The entry gate takes its X and Z from the north fix, so the request leaves them out.
    private static final String FINAL = """
            {"name":"Final","dimension":"minecraft:overworld","expectedRevision":0,"landingZoneId":"pad",
              "airfieldId":"field","gates":[
                {"name":"Entry","fixId":"north","y":90,"headingDegrees":90,"horizontalTolerance":4,
                  "verticalTolerance":3,"headingToleranceDegrees":20},
                {"name":"Touchdown","x":40,"y":64,"z":0,"headingDegrees":180,"horizontalTolerance":1,
                  "verticalTolerance":1,"headingToleranceDegrees":8,"maxSpeed":1,
                  "leg":{"type":"arc","turn":"right","centerX":0,"centerZ":0}}]}
            """;

    @TempDir Path world;
    private final String read = MapHttp.newKey();
    private final String manage = MapHttp.newKey();
    private final String telemetry = MapHttp.newKey();
    private final String publisher = MapHttp.newKey();

    @Test
    void onlyTheManagementKeyWritesAndReadKeysSeeTheSameData() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            seed(client, map);
            for (String token : new String[]{null, read, telemetry, publisher}) {
                assertEquals(401, request(client, map, "PUT", AIRFIELDS + "/other", token, FIELD).statusCode());
                assertEquals(401, request(client, map, "PUT", PROCEDURES + "/other", token, STAR).statusCode());
                assertEquals(401, request(client, map, "DELETE", AIRFIELDS + "/field?expectedRevision=1", token, null)
                        .statusCode());
                assertEquals(401, request(client, map, "DELETE", PROCEDURES + "/north-one?expectedRevision=1", token,
                        null).statusCode());
            }
            // A fix is a manual waypoint. Map and telemetry keys cannot touch it, and a publisher only reaches its own.
            for (String token : new String[]{null, read, telemetry}) {
                assertEquals(401, request(client, map, "DELETE", MARKERS + "north", token, null).statusCode());
            }
            assertEquals(404, request(client, map, "DELETE", MARKERS + "north", publisher, null).statusCode());
            assertEquals(403, request(client, map, "DELETE", MARKERS + "north?source=manual", publisher, null)
                    .statusCode());
            for (String path : new String[]{AIRFIELDS + SCOPE, PROCEDURES + SCOPE, FIXES + SCOPE,
                    PROCEDURES + "/north-one", PROCEDURES + "/north-one/geometry", AIRFIELDS + "/field"}) {
                assertEquals(401, request(client, map, "GET", path, null, null).statusCode(), path);
                assertEquals(401, request(client, map, "GET", path, publisher, null).statusCode(), path);
                for (String token : new String[]{read, telemetry, manage}) {
                    assertEquals(200, request(client, map, "GET", path, token, null).statusCode(), path);
                }
            }
            assertEquals(405, request(client, map, "PUT", FIXES, manage, null).statusCode());
            assertEquals(405, request(client, map, "DELETE", PROCEDURES + "/north-one/geometry", manage, null)
                    .statusCode());
            assertEquals(2, json(request(client, map, "GET", PROCEDURES + SCOPE, read, null))
                    .getAsJsonArray("procedures").size(), "Rejected writes changed nothing");
        }
    }

    @Test
    void proceduresResolveFixesChainIntoApproachesAndPublishGeometry() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            var saved = seed(client, map);
            var sid = saved.get(0);
            assertEquals(store.worldId().toString(), sid.get("worldId").getAsString());
            assertEquals("pad", sid.get("zoneId").getAsString());
            assertFalse(sid.has("feeds"), "A SID feeds nothing");
            var north = sid.getAsJsonArray("points").get(0).getAsJsonObject();
            assertEquals("North", north.get("name").getAsString());
            assertEquals(-40, north.get("z").getAsDouble());
            assertEquals(100, north.get("y").getAsDouble());
            assertEquals(95, north.get("nominalAltitude").getAsDouble());
            assertFalse(north.has("leg"));
            assertFalse(north.has("maxSpeed"));

            var approach = saved.get(1);
            var entry = approach.getAsJsonArray("gates").get(0).getAsJsonObject();
            assertEquals("north", entry.get("fixId").getAsString());
            assertEquals(-40, entry.get("z").getAsDouble(), "The gate takes the fix's position");
            assertEquals(90, entry.get("y").getAsDouble(), "The gate keeps its own height");
            assertEquals("field", approach.get("airfieldId").getAsString());

            var star = saved.get(2);
            assertEquals("[{\"id\":\"final\",\"name\":\"Final\"}]", star.getAsJsonArray("feeds").toString());

            var stars = json(request(client, map, "GET", PROCEDURES + SCOPE + "&airfieldId=field&kind=star", read, null));
            assertEquals(1, stars.getAsJsonArray("procedures").size());
            assertEquals("minecraft:overworld", stars.get("dimension").getAsString());
            for (String query : new String[]{"&kind=transition", "&airfieldId=../field", "&zone=pad", ""}) {
                String path = query.isEmpty() ? PROCEDURES : PROCEDURES + SCOPE + query;
                assertEquals(400, request(client, map, "GET", path, read, null).statusCode(), query);
            }
            assertEquals(1, json(request(client, map, "GET", AIRFIELDS + SCOPE, read, null))
                    .getAsJsonArray("airfields").size());

            var geometry = json(request(client, map, "GET", PROCEDURES + "/north-one/geometry?spacing=4", read, null));
            assertEquals("north-one", geometry.get("procedureId").getAsString());
            assertEquals("sid", geometry.get("kind").getAsString());
            assertEquals("field", geometry.get("airfieldId").getAsString());
            assertEquals(6, geometry.getAsJsonObject("zone").get("radius").getAsDouble());
            JsonArray points = geometry.getAsJsonArray("points");
            assertEquals(3, points.size());
            assertEquals("pad", points.get(0).getAsJsonObject().get("zoneId").getAsString());
            assertEquals(64, points.get(0).getAsJsonObject().get("nominalAltitude").getAsDouble());
            assertEquals(40, points.get(1).getAsJsonObject().get("distance").getAsDouble(), 1e-9);
            assertEquals(120, points.get(2).getAsJsonObject().get("nominalAltitude").getAsDouble());
            assertEquals(40 + 20 * Math.PI, geometry.get("length").getAsDouble(), 1e-9);
            var legs = geometry.getAsJsonArray("legs");
            assertEquals(2, legs.get(1).getAsJsonObject().get("gate").getAsInt());
            assertEquals("arc", legs.get(1).getAsJsonObject().get("type").getAsString());
            var path = geometry.getAsJsonArray("path");
            assertEquals(120, path.get(path.size() - 1).getAsJsonObject().get("y").getAsDouble(), 1e-9);
            assertEquals(400, request(client, map, "GET", PROCEDURES + "/north-one/geometry?spacing=65", read, null)
                    .statusCode());
            assertEquals(404, request(client, map, "GET", PROCEDURES + "/none/geometry", read, null).statusCode());
            assertEquals(404, request(client, map, "GET", PROCEDURES + "/none", read, null).statusCode());
            var starGeometry = json(request(client, map, "GET", PROCEDURES + "/north-arrival/geometry", read, null));
            assertFalse(starGeometry.has("zone"));
            assertEquals(1, starGeometry.getAsJsonArray("feeds").size());

            var fixes = json(request(client, map, "GET", FIXES + SCOPE, read, null)).getAsJsonArray("fixes");
            var users = new ArrayList<String>();
            for (var fix : fixes) {
                if (fix.getAsJsonObject().get("id").getAsString().equals("north")) {
                    fix.getAsJsonObject().getAsJsonArray("usedBy").forEach(user -> users.add(
                            user.getAsJsonObject().get("kind").getAsString() + ":" + user.getAsJsonObject().get("id")
                                    .getAsString()));
                }
            }
            assertEquals(List.of("sid:north-one", "star:north-arrival", "approach:final"), users);

            // Moving a fix along the arc keeps every route buildable and changes what the lists publish.
            var list = request(client, map, "GET", PROCEDURES + SCOPE, read, null);
            String etag = list.headers().firstValue("ETag").orElseThrow();
            assertEquals(304, conditional(client, map, PROCEDURES + SCOPE, etag));
            json(request(client, map, "PUT", MARKERS + "east", manage, marker("East", 0, 120, 40)));
            assertEquals(200, conditional(client, map, PROCEDURES + SCOPE, etag));
            var moved = json(request(client, map, "GET", PROCEDURES + "/north-one", read, null));
            assertEquals(40, moved.getAsJsonArray("points").get(1).getAsJsonObject().get("z").getAsDouble());
            assertEquals(sid.get("revision").getAsLong(), moved.get("revision").getAsLong());
        }
    }

    @Test
    void writesThatWouldBreakAReferenceAreRefusedWithTheirReason() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            seed(client, map);
            assertConflict(request(client, map, "DELETE", MARKERS + "north", manage, null),
                    "The SID \"North One departure\" uses this waypoint.");
            assertConflict(request(client, map, "PUT", MARKERS + "north", manage,
                    marker("North", 0, 100, -40).replace("minecraft:overworld", "minecraft:the_nether")),
                    "The SID \"North One departure\" uses this waypoint in its current dimension.");
            assertConflict(request(client, map, "PUT", MARKERS + "north", manage,
                    marker("North", 0, 100, -40).replace("\"x\"", "\"ttlSeconds\":60,\"x\"")),
                    "The SID \"North One departure\" uses this waypoint.");
            assertConflict(request(client, map, "PUT", MARKERS + "north", manage, marker("North", 0, 100, -50)),
                    "Moving this waypoint would break the SID \"North One departure\".");
            assertConflict(request(client, map, "DELETE", ZONES + "pad?expectedRevision=1", manage, null),
                    "An approach uses this landing zone.");
            assertConflict(request(client, map, "DELETE", AIRFIELDS + "/field?expectedRevision=1", manage, null),
                    "The SID \"North One departure\" uses this airfield.");
            assertConflict(request(client, map, "PUT", AIRFIELDS + "/other", manage, FIELD.replace("Sky harbor", "Other")),
                    "The landing zone \"pad\" belongs to the airfield \"Sky harbor\".");
            assertConflict(request(client, map, "PUT", PROCEDURES + "/ghost", manage,
                    STAR.replace("\"far\"", "\"ghost\"")), "The waypoint \"ghost\" does not exist in this dimension.");
            assertConflict(request(client, map, "PUT", PROCEDURES + "/north-one", manage, SID),
                    "Procedure changed. Reload its current revision.");
            // The waypoint list and the routes are as they were.
            var north = json(request(client, map, "GET", PROCEDURES + "/north-one", read, null))
                    .getAsJsonArray("points").get(0).getAsJsonObject();
            assertEquals(-40, north.get("z").getAsDouble());

            // Removing the users in turn frees each record.
            assertEquals(204, request(client, map, "DELETE", PROCEDURES + "/north-one?expectedRevision=1", manage, null)
                    .statusCode());
            assertConflict(request(client, map, "DELETE", MARKERS + "north", manage, null),
                    "The STAR \"North arrival\" uses this waypoint.");
            assertEquals(204, request(client, map, "DELETE", PROCEDURES + "/north-arrival?expectedRevision=2", manage,
                    null).statusCode());
            assertConflict(request(client, map, "DELETE", MARKERS + "north", manage, null),
                    "The approach \"Final\" uses this waypoint.");
            assertEquals(204, request(client, map, "DELETE", APPROACHES + "final?expectedRevision=1", manage, null)
                    .statusCode());
            assertEquals(204, request(client, map, "DELETE", MARKERS + "north", manage, null).statusCode());
            assertEquals(204, request(client, map, "DELETE", AIRFIELDS + "/field?expectedRevision=1", manage, null)
                    .statusCode());
            assertEquals(204, request(client, map, "DELETE", ZONES + "pad?expectedRevision=1", manage, null)
                    .statusCode());
        }
    }

    @Test
    void malformedProceduresAndAirfieldsAreInvalidData() throws Exception {
        try (var store = save(); var map = open(store); var client = HttpClient.newHttpClient()) {
            seed(client, map);
            for (String invalid : new String[]{
                    STAR.replace("{\"fixId\":\"far\",\"maxSpeed\":30},", ""),
                    STAR.replace("\"minAltitude\":100,\"maxAltitude\":100", "\"minAltitude\":120,\"maxAltitude\":100"),
                    STAR.replace("\"maxSpeed\":30", "\"maxSpeed\":\"30\""),
                    STAR.replace("\"maxSpeed\":30", "\"maxSpeed\":1025"),
                    STAR.replace("\"maxSpeed\":30", "\"speed\":30"),
                    STAR.replace("\"kind\":\"star\"", "\"kind\":\"STAR\""),
                    STAR.replace("\"expectedRevision\":0,", "\"zoneId\":\"pad\",\"expectedRevision\":0,"),
                    SID.replace("\"zoneId\":\"pad\",", ""),
                    SID.replace("\"centerX\":0", "\"centerX\":5")}) {
                assertEquals(400, request(client, map, "PUT", PROCEDURES + "/bad", manage, invalid).statusCode(), invalid);
            }
            for (String invalid : new String[]{FIELD.replace("SKY1", "sky1"), FIELD.replace("[\"pad\"]", "[\"pad\",\"pad\"]"),
                    FIELD.replace("[\"pad\"]", "[1]"), FIELD.replace("\"ident\":\"SKY1\",", "\"ident\":\"SKY1\",\"code\":1,")}) {
                assertEquals(400, request(client, map, "PUT", AIRFIELDS + "/bad", manage, invalid).statusCode(), invalid);
            }
            assertEquals(404, request(client, map, "GET", AIRFIELDS + "/bad", read, null).statusCode());
        }
    }

    /** Creates fixes, a zone, an airfield, a SID, an approach and a STAR. Returns the SID, approach and STAR. */
    private List<JsonObject> seed(HttpClient client, MapHttp map) throws Exception {
        json(request(client, map, "PUT", MARKERS + "north", manage, marker("North", 0, 100, -40)));
        json(request(client, map, "PUT", MARKERS + "east", manage, marker("East", 40, 120, 0)));
        json(request(client, map, "PUT", MARKERS + "far", manage, marker("Far", 0, 150, -200)));
        json(request(client, map, "PUT", ZONES + "pad", manage, PAD));
        var field = json(request(client, map, "PUT", AIRFIELDS + "/field", manage, FIELD));
        assertEquals("SKY1", field.get("ident").getAsString());
        assertEquals(1, field.get("revision").getAsLong());
        var sid = json(request(client, map, "PUT", PROCEDURES + "/north-one", manage, SID));
        var approach = json(request(client, map, "PUT", APPROACHES + "final", manage, FINAL));
        var star = json(request(client, map, "PUT", PROCEDURES + "/north-arrival", manage, STAR));
        assertNotEquals(sid.get("revision"), star.get("revision"));
        return List.of(sid, approach, star);
    }

    private static String marker(String label, double x, double y, double z) {
        return "{\"label\":\"" + label + "\",\"category\":\"fix\",\"dimension\":\"minecraft:overworld\",\"x\":" + x
                + ",\"y\":" + y + ",\"z\":" + z + "}";
    }

    private SavedNavigation save() throws java.io.IOException {
        return new SavedNavigation(world, Optional::empty, id -> Optional.empty());
    }

    private MapHttp open(SavedNavigation store) throws java.io.IOException {
        var navigation = new NavigationHttp(store, "{\"radar\":\"" + publisher + "\"}");
        return MapHttp.builder(MapHttp.payloads(() -> null)).telemetry(null, telemetry).key(read)
                .editing(new MapHttp.AirshipEditing(manage, (id, name) -> null)).navigation(navigation).start(0);
    }

    private static void assertConflict(HttpResponse<String> response, String reason) {
        assertEquals(409, response.statusCode(), response.body());
        assertEquals(reason, response.body());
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
