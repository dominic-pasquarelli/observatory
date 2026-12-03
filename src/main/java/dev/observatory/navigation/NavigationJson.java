package dev.observatory.navigation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializer;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.Obstruction;
import dev.observatory.api.ApproachNavigation.ObstructionDefinition;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ApproachNavigation.Shape;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The JSON form of authored navigation, shared by the save files and the HTTP API. Decoders accept exactly the
 * documented keys, require JSON numbers and strings without coercion, and treat {@code null} as an absent optional
 * value.
 */
public final class NavigationJson {
    /** Encodes navigation records, with each obstruction shape's {@code type} beside its fields. */
    public static final Gson GSON = new GsonBuilder()
            .registerTypeHierarchyAdapter(Shape.class, (JsonSerializer<Shape>) (shape, type, context) -> encodeShape(shape))
            .create();
    private static final Set<String> GATE_REQUIRED = Set.of("name", "x", "y", "z", "headingDegrees",
            "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees");
    private static final Set<String> GATE_OPTIONAL = Set.of("maxSpeed", "leg", "fixId");
    // A request may omit a fix gate's X and Z, because the fix's position replaces them.
    private static final Set<String> FIX_GATE_REQUIRED = Set.of("name", "y", "headingDegrees",
            "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees", "fixId");
    private static final Set<String> FIX_GATE_OPTIONAL = Set.of("x", "z", "maxSpeed", "leg");
    private static final Set<String> STRAIGHT_LEG = Set.of("type");
    private static final Set<String> ARC_LEG = Set.of("type", "turn", "centerX", "centerZ");
    private static final Set<String> ROUTE_REQUIRED = Set.of("name", "dimension", "gates");
    private static final Set<String> ROUTE_OPTIONAL = Set.of("landingZoneId", "airfieldId");
    private static final Set<String> ZONE_REQUIRED = Set.of("name", "category", "dimension", "x", "y", "z", "radius");
    private static final Set<String> ZONE_OPTIONAL = Set.of("headingDegrees", "maxTouchdownSpeed");
    private static final Set<String> OBSTRUCTION_REQUIRED = Set.of("name", "dimension", "shape");
    private static final Set<String> OBSTRUCTION_OPTIONAL = Set.of("buffer");
    private static final Set<String> CYLINDER = Set.of("type", "x", "z", "radius", "minY", "maxY");
    private static final Set<String> BOX = Set.of("type", "minX", "minY", "minZ", "maxX", "maxY", "maxZ");
    private static final Set<String> SAVED = Set.of("id", "revision");

    private NavigationJson() {}

    /** Requires every key in {@code required} and allows only those and {@code optional}. */
    public static void requireKeys(JsonObject value, Set<String> required, Set<String> optional) {
        for (String key : required) {
            if (!value.has(key)) throw new IllegalArgumentException("Missing field " + key);
        }
        for (String key : value.keySet()) {
            if (!required.contains(key) && !optional.contains(key)) throw new IllegalArgumentException("Unknown field " + key);
        }
    }

    /** A saved gate, with its own X and Z even when it names a fix. */
    public static Gate decodeGate(JsonObject value) {
        Objects.requireNonNull(value, "gate");
        requireKeys(value, GATE_REQUIRED, GATE_OPTIONAL);
        return gate(value, number(value, "x"), number(value, "z"));
    }

    /**
     * A gate from a request. A gate that names a fix may omit X and Z or send any numbers. They are set to zero here
     * and replaced by the fix's position when the approach is saved.
     */
    public static Gate decodeRequestGate(JsonObject value) {
        Objects.requireNonNull(value, "gate");
        if (optionalString(value, "fixId") == null) return decodeGate(value);
        requireKeys(value, FIX_GATE_REQUIRED, FIX_GATE_OPTIONAL);
        optionalNumber(value, "x");
        optionalNumber(value, "z");
        return gate(value, 0, 0);
    }

    private static Gate gate(JsonObject value, double x, double z) {
        return new Gate(string(value, "name"), x, number(value, "y"), z, number(value, "headingDegrees"),
                number(value, "horizontalTolerance"), number(value, "verticalTolerance"),
                number(value, "headingToleranceDegrees"), optionalNumber(value, "maxSpeed"), decodeLeg(value.get("leg")),
                optionalString(value, "fixId"));
    }

    /** Null or absent means straight. */
    public static Leg decodeLeg(JsonElement value) {
        if (value == null || value.isJsonNull()) return null;
        JsonObject leg = object(value, "leg");
        String type = string(leg, "type");
        if (Leg.STRAIGHT.equals(type)) {
            requireKeys(leg, STRAIGHT_LEG, Set.of());
            return Leg.straight();
        }
        requireKeys(leg, ARC_LEG, Set.of());
        return new Leg(type, string(leg, "turn"), number(leg, "centerX"), number(leg, "centerZ"));
    }

    /** An approach body's authored fields, without its ID or revision. */
    public record RouteFields(String name, String dimension, java.util.List<Gate> gates, String landingZoneId,
            String airfieldId) {}

    /** An approach request body's fields. Fix gates may omit X and Z. */
    public static RouteFields decodeRouteFields(JsonObject value) { return routeFields(value, true); }

    private static RouteFields routeFields(JsonObject value, boolean request) {
        requireKeys(value, ROUTE_REQUIRED, ROUTE_OPTIONAL);
        JsonElement encoded = value.get("gates");
        if (!encoded.isJsonArray() || encoded.getAsJsonArray().size() > ApproachNavigation.MAX_GATES) {
            throw new IllegalArgumentException("Expected at most " + ApproachNavigation.MAX_GATES + " gates");
        }
        var gates = new ArrayList<Gate>(encoded.getAsJsonArray().size());
        for (JsonElement gate : encoded.getAsJsonArray()) {
            JsonObject fields = object(gate, "gate");
            gates.add(request ? decodeRequestGate(fields) : decodeGate(fields));
        }
        return new RouteFields(string(value, "name"), string(value, "dimension"), gates,
                optionalString(value, "landingZoneId"), optionalString(value, "airfieldId"));
    }

    /** A saved approach. A fix gate keeps the position it had when last saved. */
    public static Route decodeRoute(JsonObject saved) {
        var fields = withoutIdentity(saved);
        var route = routeFields(fields, false);
        return new Route(string(saved, "id"), route.name(), route.dimension(), integer(saved, "revision"),
                route.gates(), route.landingZoneId(), route.airfieldId());
    }

    public static LandingZoneDefinition decodeZoneDefinition(JsonObject value) {
        requireKeys(value, ZONE_REQUIRED, ZONE_OPTIONAL);
        return new LandingZoneDefinition(string(value, "name"), string(value, "category"), string(value, "dimension"),
                number(value, "x"), number(value, "y"), number(value, "z"), number(value, "radius"),
                optionalNumber(value, "headingDegrees"), optionalNumber(value, "maxTouchdownSpeed"));
    }

    public static LandingZone decodeZone(JsonObject saved) {
        return LandingZone.of(string(saved, "id"), integer(saved, "revision"), decodeZoneDefinition(withoutIdentity(saved)));
    }

    public static ObstructionDefinition decodeObstructionDefinition(JsonObject value) {
        requireKeys(value, OBSTRUCTION_REQUIRED, OBSTRUCTION_OPTIONAL);
        return new ObstructionDefinition(string(value, "name"), string(value, "dimension"),
                optionalNumber(value, "buffer"), decodeShape(value.get("shape")));
    }

    public static Obstruction decodeObstruction(JsonObject saved) {
        return Obstruction.of(string(saved, "id"), integer(saved, "revision"),
                decodeObstructionDefinition(withoutIdentity(saved)));
    }

    public static Shape decodeShape(JsonElement value) {
        JsonObject shape = object(value, "shape");
        String type = string(shape, "type");
        if (Cylinder.TYPE.equals(type)) {
            requireKeys(shape, CYLINDER, Set.of());
            return new Cylinder(number(shape, "x"), number(shape, "z"), number(shape, "radius"),
                    number(shape, "minY"), number(shape, "maxY"));
        }
        if (Box.TYPE.equals(type)) {
            requireKeys(shape, BOX, Set.of());
            return new Box(number(shape, "minX"), number(shape, "minY"), number(shape, "minZ"),
                    number(shape, "maxX"), number(shape, "maxY"), number(shape, "maxZ"));
        }
        throw new IllegalArgumentException("Shape type must be cylinder or box");
    }

    public static JsonObject encodeShape(Shape shape) {
        var encoded = new JsonObject();
        encoded.addProperty("type", shape.type());
        switch (shape) {
            case Cylinder cylinder -> {
                encoded.addProperty("x", cylinder.x());
                encoded.addProperty("z", cylinder.z());
                encoded.addProperty("radius", cylinder.radius());
                encoded.addProperty("minY", cylinder.minY());
                encoded.addProperty("maxY", cylinder.maxY());
            }
            case Box box -> {
                encoded.addProperty("minX", box.minX());
                encoded.addProperty("minY", box.minY());
                encoded.addProperty("minZ", box.minZ());
                encoded.addProperty("maxX", box.maxX());
                encoded.addProperty("maxY", box.maxY());
                encoded.addProperty("maxZ", box.maxZ());
            }
        }
        return encoded;
    }

    /** A JSON integer from 0 up to the largest exactly representable revision. */
    public static long revision(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Expected revision number");
        }
        String text = value.getAsString();
        if (!text.matches("0|[1-9][0-9]{0,18}")) throw new IllegalArgumentException("Expected revision");
        long revision = Long.parseLong(text);
        if (revision > ApproachNavigation.MAX_REVISION) throw new IllegalArgumentException("Expected revision");
        return revision;
    }

    static JsonObject withoutIdentity(JsonObject saved) {
        var fields = new JsonObject();
        for (var entry : saved.entrySet()) {
            if (!SAVED.contains(entry.getKey())) fields.add(entry.getKey(), entry.getValue());
        }
        var missing = new HashSet<>(SAVED);
        missing.removeAll(saved.keySet());
        if (!missing.isEmpty()) throw new IllegalArgumentException("Saved navigation needs an ID and revision");
        return fields;
    }

    static JsonObject object(JsonElement value, String field) {
        if (value == null || !value.isJsonObject()) throw new IllegalArgumentException(field + " must be an object");
        return value.getAsJsonObject();
    }

    /** A JSON string field. Other types fail. */
    public static String string(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return value.getAsString();
    }

    /** A JSON string field, or null when it is absent or null. */
    public static String optionalString(JsonObject document, String field) {
        JsonElement value = document.get(field);
        return value == null || value.isJsonNull() ? null : string(document, field);
    }

    /** A JSON number field. Strings and other types fail. */
    public static double number(JsonObject document, String field) {
        return numericField(document, field).getAsDouble();
    }

    /** A JSON number field, or null when it is absent or null. */
    public static Double optionalNumber(JsonObject document, String field) {
        JsonElement value = document.get(field);
        return value == null || value.isJsonNull() ? null : number(document, field);
    }

    static long integer(JsonObject document, String field) {
        return numericField(document, field).getAsBigDecimal().longValueExact();
    }

    private static JsonElement numericField(JsonObject document, String field) {
        JsonElement value = document.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return value;
    }
}
