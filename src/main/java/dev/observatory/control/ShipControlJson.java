package dev.observatory.control;

import static dev.observatory.navigation.NavigationJson.number;
import static dev.observatory.navigation.NavigationJson.optionalNumber;
import static dev.observatory.navigation.NavigationJson.optionalString;
import static dev.observatory.navigation.NavigationJson.requireKeys;
import static dev.observatory.navigation.NavigationJson.string;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import dev.observatory.api.ShipControls;
import dev.observatory.api.ShipControls.Acknowledgement;
import dev.observatory.api.ShipControls.ApproachStart;
import dev.observatory.api.ShipControls.Button;
import dev.observatory.api.ShipControls.CommandRequest;
import dev.observatory.api.ShipControls.Control;
import dev.observatory.api.ShipControls.Manifest;
import dev.observatory.api.ShipControls.Option;
import dev.observatory.api.ShipControls.Point;
import dev.observatory.api.ShipControls.Pad;
import dev.observatory.api.ShipControls.Range;
import dev.observatory.api.ShipControls.Readout;
import dev.observatory.api.ShipControls.Select;
import dev.observatory.api.ShipControls.Toggle;
import dev.observatory.api.ShipControls.Value;
import dev.observatory.api.ShipControls.Winch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The JSON form of manifests, commands and acknowledgements. Decoders accept exactly the documented keys, require
 * JSON numbers, strings and booleans without coercion, and treat {@code null} as an absent optional value. Encoded
 * controls carry their {@code type}, and command values use their natural JSON form.
 */
public final class ShipControlJson {
    public static final Gson GSON = new GsonBuilder()
            .registerTypeHierarchyAdapter(Value.class, (JsonSerializer<Value>) (value, type, context) -> encodeValue(value))
            .registerTypeHierarchyAdapter(Control.class,
                    (JsonSerializer<Control>) (control, type, context) -> encodeControl(control))
            .registerTypeAdapter(Readout.class, (JsonSerializer<Readout>) (readout, type, context) -> encodeReadout(readout))
            .create();
    private static final Set<String> MANIFEST_REQUIRED = Set.of("label");
    private static final Set<String> MANIFEST_OPTIONAL = Set.of("ttlSeconds", "flight", "controls", "status", "readouts", "unavailable");
    private static final Set<String> READOUT_REQUIRED = Set.of("id", "label", "value");
    private static final Set<String> READOUT_OPTIONAL = Set.of("group", "unit", "tone");
    private static final Set<String> COMMON_REQUIRED = Set.of("id", "label", "type");
    private static final Set<String> COMMON_OPTIONAL = Set.of("group", "confirm", "description");
    private static final Set<String> COMMAND_REQUIRED = Set.of("control", "action", "requestId");
    private static final Set<String> COMMAND_OPTIONAL = Set.of("value");
    private static final Set<String> ACKNOWLEDGEMENT_REQUIRED = Set.of("status");
    private static final Set<String> ACKNOWLEDGEMENT_OPTIONAL = Set.of("message");
    private static final Set<String> POINT = Set.of("x", "y", "z");
    private static final Set<String> APPROACH = Set.of("approach", "gate");
    private static final Set<String> OPTION = Set.of("value", "label");
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private ShipControlJson() {}

    /** A manifest body. {@code ttlSeconds} defaults to 30, and absent lists are empty. */
    public static Manifest decodeManifest(JsonObject body) {
        requireKeys(body, MANIFEST_REQUIRED, MANIFEST_OPTIONAL);
        Integer ttl = optionalInteger(body, "ttlSeconds");
        var flight = new ArrayList<String>();
        for (JsonElement intent : optionalArray(body, "flight", ShipControls.FLIGHT_INTENTS.size())) {
            if (!intent.isJsonPrimitive() || !intent.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Flight intents must be strings");
            }
            flight.add(intent.getAsString());
        }
        var controls = new ArrayList<Control>();
        for (JsonElement control : optionalArray(body, "controls", ShipControls.MAX_CONTROLS)) {
            controls.add(decodeControl(object(control, "Each control")));
        }
        var readouts = new ArrayList<Readout>();
        for (JsonElement readout : optionalArray(body, "readouts", ShipControls.MAX_READOUTS)) {
            var fields = object(readout, "Each readout");
            requireKeys(fields, READOUT_REQUIRED, READOUT_OPTIONAL);
            Value value = decodeValue(fields.get("value"));
            if (value == null) throw new IllegalArgumentException("Readout value must be a boolean, number or string");
            readouts.add(new Readout(string(fields, "id"), string(fields, "label"), optionalString(fields, "group"), value,
                    optionalString(fields, "unit"), optionalString(fields, "tone")));
        }
        var unavailable = new java.util.LinkedHashMap<String, String>();
        JsonElement reasons = body.get("unavailable");
        if (reasons != null && !reasons.isJsonNull()) {
            var fields = object(reasons, "unavailable");
            if (fields.size() > ShipControls.MAX_CONTROLS + ShipControls.FLIGHT_INTENTS.size()) {
                throw new IllegalArgumentException("unavailable holds too many entries");
            }
            for (String key : fields.keySet()) unavailable.put(key, string(fields, key));
        }
        return new Manifest(string(body, "label"), ttl == null ? ShipControls.DEFAULT_TTL_SECONDS : ttl, flight, controls,
                optionalString(body, "status"), readouts, unavailable);
    }

    public static JsonObject encodeReadout(Readout readout) {
        var encoded = new JsonObject();
        encoded.addProperty("id", readout.id());
        encoded.addProperty("label", readout.label());
        if (readout.group() != null) encoded.addProperty("group", readout.group());
        encoded.add("value", encodeValue(readout.value()));
        if (readout.unit() != null) encoded.addProperty("unit", readout.unit());
        if (readout.tone() != null) encoded.addProperty("tone", readout.tone());
        return encoded;
    }

    public static Control decodeControl(JsonObject value) {
        String type = string(value, "type");
        String id = string(value, "id");
        String label = string(value, "label");
        String group = optionalString(value, "group");
        Boolean confirm = optionalBoolean(value, "confirm");
        boolean asks = confirm != null && confirm;
        String description = optionalString(value, "description");
        return switch (type) {
            case ShipControls.TOGGLE -> {
                keys(value, Set.of("value"), Set.of());
                yield new Toggle(id, label, group, asks, description, bool(value, "value"));
            }
            case ShipControls.BUTTON -> {
                keys(value, Set.of(), Set.of());
                yield new Button(id, label, group, asks, description);
            }
            case ShipControls.RANGE -> {
                keys(value, Set.of("min", "max", "value"), Set.of("step", "unit"));
                yield new Range(id, label, group, asks, description, number(value, "min"), number(value, "max"),
                        optionalNumber(value, "step"), optionalString(value, "unit"), number(value, "value"));
            }
            case ShipControls.SELECT -> {
                keys(value, Set.of("options", "value"), Set.of());
                var options = new ArrayList<Option>();
                for (JsonElement option : array(value, "options", ShipControls.MAX_OPTIONS)) {
                    var fields = object(option, "Each option");
                    requireKeys(fields, OPTION, Set.of());
                    options.add(new Option(string(fields, "value"), string(fields, "label")));
                }
                yield new Select(id, label, group, asks, description, options, string(value, "value"));
            }
            case ShipControls.WINCH -> {
                keys(value, Set.of("min", "max", "value"), Set.of("unit", "motion"));
                yield new Winch(id, label, group, asks, description, number(value, "min"), number(value, "max"),
                        optionalString(value, "unit"), number(value, "value"), optionalString(value, "motion"));
            }
            case ShipControls.PAD -> {
                keys(value, Set.of("directions", "value"), Set.of("holdMillis", "latch"));
                var directions = new ArrayList<String>();
                for (JsonElement direction : array(value, "directions", ShipControls.PAD_DIRECTIONS.size())) {
                    if (!direction.isJsonPrimitive() || !direction.getAsJsonPrimitive().isString()) {
                        throw new IllegalArgumentException("Pad directions must be strings");
                    }
                    directions.add(direction.getAsString());
                }
                Integer hold = optionalInteger(value, "holdMillis");
                Boolean latch = optionalBoolean(value, "latch");
                yield new Pad(id, label, group, asks, description, directions, string(value, "value"),
                        hold == null ? ShipControls.DEFAULT_HOLD_MILLIS : hold, latch != null && latch);
            }
            default -> throw new IllegalArgumentException(
                    "Control type must be toggle, button, range, select, winch or pad");
        };
    }

    /** A command body. {@code requestId} is a UUID string. */
    public static CommandRequest decodeCommand(JsonObject body) {
        requireKeys(body, COMMAND_REQUIRED, COMMAND_OPTIONAL);
        String requestId = string(body, "requestId");
        if (!UUID_TEXT.matcher(requestId).matches()) throw new IllegalArgumentException("requestId must be a UUID");
        return new CommandRequest(UUID.fromString(requestId), string(body, "control"), string(body, "action"),
                decodeValue(body.get("value")));
    }

    public static Acknowledgement decodeAcknowledgement(JsonObject body) {
        requireKeys(body, ACKNOWLEDGEMENT_REQUIRED, ACKNOWLEDGEMENT_OPTIONAL);
        return new Acknowledgement(string(body, "status"), optionalString(body, "message"));
    }

    /**
     * A boolean, number or string, {@code {x, y, z}}, or {@code {approach, gate}}. Absent and {@code null} mean no
     * value. The command's control decides which form is valid.
     */
    public static Value decodeValue(JsonElement value) {
        if (value == null || value.isJsonNull()) return null;
        if (value.isJsonPrimitive()) {
            var primitive = value.getAsJsonPrimitive();
            if (primitive.isBoolean()) return new ShipControls.Flag(primitive.getAsBoolean());
            if (primitive.isNumber()) return new ShipControls.Amount(primitive.getAsDouble());
            return new ShipControls.Text(primitive.getAsString());
        }
        if (value.isJsonObject()) {
            var fields = value.getAsJsonObject();
            if (fields.keySet().equals(POINT)) return new Point(number(fields, "x"), number(fields, "y"), number(fields, "z"));
            if (fields.keySet().equals(APPROACH)) return new ApproachStart(string(fields, "approach"), integer(fields, "gate"));
        }
        throw new IllegalArgumentException("Command value must be a boolean, number, string, {x, y, z} or {approach, gate}");
    }

    public static JsonElement encodeValue(Value value) {
        return switch (value) {
            case ShipControls.Flag flag -> new JsonPrimitive(flag.value());
            case ShipControls.Amount amount -> new JsonPrimitive(amount.value());
            case ShipControls.Text text -> new JsonPrimitive(text.value());
            case Point point -> {
                var encoded = new JsonObject();
                encoded.addProperty("x", point.x());
                encoded.addProperty("y", point.y());
                encoded.addProperty("z", point.z());
                yield encoded;
            }
            case ApproachStart start -> {
                var encoded = new JsonObject();
                encoded.addProperty("approach", start.approach());
                encoded.addProperty("gate", start.gate());
                yield encoded;
            }
        };
    }

    /** A control with its type after its ID. Absent optional fields are omitted. */
    public static JsonObject encodeControl(Control control) {
        var encoded = new JsonObject();
        encoded.addProperty("id", control.id());
        encoded.addProperty("type", control.type());
        encoded.addProperty("label", control.label());
        if (control.group() != null) encoded.addProperty("group", control.group());
        encoded.addProperty("confirm", control.confirm());
        if (control.description() != null) encoded.addProperty("description", control.description());
        switch (control) {
            case Toggle toggle -> encoded.addProperty("value", toggle.value());
            case Button ignored -> { }
            case Range range -> {
                encoded.addProperty("min", range.min());
                encoded.addProperty("max", range.max());
                if (range.step() != null) encoded.addProperty("step", range.step());
                if (range.unit() != null) encoded.addProperty("unit", range.unit());
                encoded.addProperty("value", range.value());
            }
            case Select select -> {
                var options = new JsonArray();
                for (var option : select.options()) {
                    var entry = new JsonObject();
                    entry.addProperty("value", option.value());
                    entry.addProperty("label", option.label());
                    options.add(entry);
                }
                encoded.add("options", options);
                encoded.addProperty("value", select.value());
            }
            case Winch winch -> {
                encoded.addProperty("min", winch.min());
                encoded.addProperty("max", winch.max());
                if (winch.unit() != null) encoded.addProperty("unit", winch.unit());
                encoded.addProperty("value", winch.value());
                if (winch.motion() != null) encoded.addProperty("motion", winch.motion());
            }
            case Pad pad -> {
                var directions = new JsonArray();
                pad.directions().forEach(directions::add);
                encoded.add("directions", directions);
                encoded.addProperty("value", pad.value());
                encoded.addProperty("holdMillis", pad.holdMillis());
                encoded.addProperty("latch", pad.latch());
            }
        }
        return encoded;
    }

    /** Checks a control's keys: the common ones plus its type's own. */
    private static void keys(JsonObject value, Set<String> required, Set<String> optional) {
        var allRequired = new java.util.HashSet<>(COMMON_REQUIRED);
        allRequired.addAll(required);
        var allOptional = new java.util.HashSet<>(COMMON_OPTIONAL);
        allOptional.addAll(optional);
        requireKeys(value, allRequired, allOptional);
    }

    private static JsonObject object(JsonElement value, String field) {
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException(field + " must be an object");
        return value.getAsJsonObject();
    }

    private static List<JsonElement> array(JsonObject document, String field, int limit) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonArray()) throw new IllegalArgumentException(field + " must be an array");
        var elements = value.getAsJsonArray().asList();
        if (elements.size() > limit) throw new IllegalArgumentException(field + " holds at most " + limit + " entries");
        return elements;
    }

    private static List<JsonElement> optionalArray(JsonObject document, String field, int limit) {
        JsonElement value = document.get(field);
        return value == null || value.isJsonNull() ? List.of() : array(document, field, limit);
    }

    private static boolean bool(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(field + " must be true or false");
        }
        return value.getAsBoolean();
    }

    private static Boolean optionalBoolean(JsonObject document, String field) {
        JsonElement value = document.get(field);
        return value == null || value.isJsonNull() ? null : bool(document, field);
    }

    /** A JSON number with no fractional part, within int range. */
    public static int integer(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a whole number");
        }
        try {
            return new BigDecimal(value.getAsString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException fractional) {
            throw new IllegalArgumentException(field + " must be a whole number");
        }
    }

    public static Integer optionalInteger(JsonObject document, String field) {
        JsonElement value = document.get(field);
        return value == null || value.isJsonNull() ? null : integer(document, field);
    }
}
