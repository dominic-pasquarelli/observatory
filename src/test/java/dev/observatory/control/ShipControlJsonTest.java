package dev.observatory.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.api.ShipControls;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ShipControlJsonTest {
    private static final String MANIFEST = """
            {"label":"Bridge computer","ttlSeconds":20,"flight":["flight.vertical","flight.hold"],"controls":[
              {"id":"generator","label":"Generator","group":"Power","type":"toggle","value":true,"confirm":true},
              {"id":"horn","label":"Horn","type":"button","description":null},
              {"id":"lift","label":"Lift","type":"range","min":0,"max":15,"step":1,"unit":"level","value":7},
              {"id":"mode","label":"Mode","type":"select","value":"cruise",
                "options":[{"value":"cruise","label":"Cruise"},{"value":"dock","label":"Dock"}]},
              {"id":"cargo","label":"Cargo winch","group":"Winches","type":"winch","min":0,"max":32,"value":4,
                "motion":"stopped"}
            ]}
            """;

    @Test
    void manifestsDecodeExactlyTheDocumentedFields() {
        var manifest = ShipControlJson.decodeManifest(object(MANIFEST));
        assertEquals(20, manifest.ttlSeconds());
        assertEquals(5, manifest.controls().size());
        assertTrue(manifest.controls().getFirst().confirm());
        assertEquals(ShipControls.DEFAULT_TTL_SECONDS,
                ShipControlJson.decodeManifest(object("{\"label\":\"Bare\"}")).ttlSeconds());

        for (String invalid : new String[]{
                MANIFEST.replace("\"ttlSeconds\":20", "\"ttlSeconds\":20.5"),
                MANIFEST.replace("\"ttlSeconds\":20", "\"ttlSeconds\":\"20\""),
                MANIFEST.replace("\"label\":\"Bridge computer\",", ""),
                MANIFEST.replace("\"label\":\"Bridge computer\"", "\"label\":\"Bridge computer\",\"owner\":\"me\""),
                MANIFEST.replace("\"value\":true", "\"value\":\"true\""),
                MANIFEST.replace("\"value\":true", "\"value\":true,\"min\":0"),
                MANIFEST.replace("\"confirm\":true", "\"confirm\":1"),
                MANIFEST.replace("\"type\":\"button\"", "\"type\":\"lever\""),
                MANIFEST.replace("\"step\":1", "\"step\":\"1\""),
                MANIFEST.replace("{\"value\":\"dock\",\"label\":\"Dock\"}", "{\"value\":\"dock\"}"),
                MANIFEST.replace("\"flight.hold\"", "7"),
                MANIFEST.replace("\"controls\":[", "\"controls\":{\"list\":[").replace("]}\n", "]}}\n"),
        }) {
            assertThrows(IllegalArgumentException.class, () -> ShipControlJson.decodeManifest(object(invalid)), invalid);
        }
    }

    @Test
    void controlsEncodeWithTheirTypeAndRoundTrip() {
        var manifest = ShipControlJson.decodeManifest(object(MANIFEST));
        for (var control : manifest.controls()) {
            var encoded = ShipControlJson.encodeControl(control);
            assertEquals(control.type(), encoded.get("type").getAsString());
            assertEquals(control, ShipControlJson.decodeControl(encoded));
        }
        var button = ShipControlJson.encodeControl(manifest.control("horn").orElseThrow());
        assertFalse(button.has("description"));
        assertFalse(button.has("value"));
    }

    @Test
    void padsReadoutsStatusAndUnavailableReasonsRoundTrip() {
        var manifest = ShipControlJson.decodeManifest(object("""
                {"label":"Pilot","flight":["flight.altitude"],"status":"The pilot has the helm.",
                 "controls":[{"id":"drive","label":"Drive","type":"pad","directions":["forward","reverse","left","right"],
                   "value":"neutral","latch":true}],
                 "readouts":[{"id":"fuel","label":"Fuel","group":"Engines","value":62.5,"unit":"%","tone":"caution"},
                   {"id":"helm","label":"Helm","value":"Cockpit"},{"id":"lift","label":"Lift held","value":true}],
                 "unavailable":{"drive":"The pilot has the helm.","flight.altitude":"On the ground."}}
                """));
        var pad = (ShipControls.Pad) manifest.control("drive").orElseThrow();
        assertEquals(ShipControls.DEFAULT_HOLD_MILLIS, pad.holdMillis());
        assertTrue(pad.latch());
        assertEquals(pad, ShipControlJson.decodeControl(ShipControlJson.encodeControl(pad)));
        assertEquals(3, manifest.readouts().size());
        var fuel = ShipControlJson.encodeReadout(manifest.readouts().getFirst());
        assertEquals(62.5, fuel.get("value").getAsDouble());
        assertEquals("caution", fuel.get("tone").getAsString());
        assertEquals("On the ground.", manifest.unavailableReason("flight.altitude"));

        for (String invalid : new String[]{
                "{\"label\":\"P\",\"controls\":[{\"id\":\"d\",\"label\":\"D\",\"type\":\"pad\",\"directions\":[\"north\"],\"value\":\"neutral\"}]}",
                "{\"label\":\"P\",\"controls\":[{\"id\":\"d\",\"label\":\"D\",\"type\":\"pad\",\"directions\":[\"left\"],\"value\":\"right\"}]}",
                "{\"label\":\"P\",\"controls\":[{\"id\":\"d\",\"label\":\"D\",\"type\":\"pad\",\"directions\":[\"left\"],\"value\":\"neutral\",\"holdMillis\":100}]}",
                "{\"label\":\"P\",\"readouts\":[{\"id\":\"f\",\"label\":\"F\",\"value\":{\"x\":1,\"y\":2,\"z\":3}}]}",
                "{\"label\":\"P\",\"readouts\":[{\"id\":\"f\",\"label\":\"F\",\"value\":1,\"tone\":\"loud\"}]}",
                "{\"label\":\"P\",\"readouts\":[{\"id\":\"f\",\"label\":\"F\",\"value\":1},{\"id\":\"f\",\"label\":\"G\",\"value\":2}]}",
                "{\"label\":\"P\",\"unavailable\":{\"missing\":\"Why\"}}",
                "{\"label\":\"P\",\"status\":\"two\\nlines\"}",
        }) {
            assertThrows(IllegalArgumentException.class, () -> ShipControlJson.decodeManifest(object(invalid)), invalid);
        }
    }

    @Test
    void deliveriesListHoldsAndStatusesCarryReadouts() {
        var ship = UUID.randomUUID();
        var hold = new ShipControls.ActiveHold(UUID.randomUUID(), "drive", "forward", 900);
        var delivery = ShipControlJson.GSON.toJsonTree(new ShipControls.Delivery(ship, 0, 3, java.util.List.of(),
                java.util.List.of(hold))).getAsJsonObject();
        var listed = delivery.getAsJsonArray("holds").get(0).getAsJsonObject();
        assertEquals("forward", listed.get("value").getAsString());
        assertEquals(900, listed.get("remainingMillis").getAsLong());

        var status = ShipControlJson.GSON.toJsonTree(new ShipControls.Status(ship, null, ShipControls.CONNECTED, null,
                java.util.List.of(), java.util.List.of(), java.util.List.of(), 0, java.util.List.of(), true, "Ready",
                java.util.List.of(new ShipControls.Readout("helm", "Helm", null, ShipControls.Value.of("Cockpit"), null,
                        null)), java.util.Map.of("drive", "Busy."))).getAsJsonObject();
        assertEquals("Ready", status.get("status").getAsString());
        assertEquals("Cockpit", status.getAsJsonArray("readouts").get(0).getAsJsonObject().get("value").getAsString());
        assertEquals("Busy.", status.getAsJsonObject("unavailable").get("drive").getAsString());
    }

    @Test
    void commandValuesUseTheirNaturalJsonForm() {
        String requestId = UUID.randomUUID().toString().toUpperCase();
        var command = ShipControlJson.decodeCommand(object("{\"control\":\"flight.approach\",\"action\":\"set\","
                + "\"value\":{\"approach\":\"harbor\",\"gate\":2},\"requestId\":\"" + requestId + "\"}"));
        assertEquals(new ShipControls.ApproachStart("harbor", 2), command.value());
        assertEquals(requestId.toLowerCase(), command.requestId().toString());
        assertEquals(new ShipControls.Point(1, 2, 3),
                ShipControlJson.decodeValue(JsonParser.parseString("{\"z\":3,\"y\":2,\"x\":1}")));
        assertNull(ShipControlJson.decodeValue(JsonParser.parseString("null")));
        assertEquals("{\"x\":1.0,\"y\":2.0,\"z\":3.0}",
                ShipControlJson.encodeValue(new ShipControls.Point(1, 2, 3)).toString());

        for (String value : new String[]{"{\"x\":1,\"y\":2}", "{\"approach\":\"harbor\",\"gate\":1.5}",
                "{\"approach\":\"harbor\",\"gate\":\"1\"}", "[1,2,3]", "\"" + "w".repeat(65) + "\""}) {
            assertThrows(IllegalArgumentException.class, () -> ShipControlJson.decodeValue(JsonParser.parseString(value)),
                    value);
        }
        for (String body : new String[]{
                "{\"control\":\"horn\",\"action\":\"press\"}",
                "{\"control\":\"horn\",\"action\":\"press\",\"requestId\":\"not-a-uuid\"}",
                "{\"control\":\"horn\",\"action\":\"press\",\"requestId\":\"" + UUID.randomUUID() + "\",\"priority\":1}"}) {
            assertThrows(IllegalArgumentException.class, () -> ShipControlJson.decodeCommand(object(body)), body);
        }
    }

    private static JsonObject object(String text) { return JsonParser.parseString(text).getAsJsonObject(); }
}
