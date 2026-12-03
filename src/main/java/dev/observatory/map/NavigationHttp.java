package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.ObservatoryNavigation;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.map.JsonRequests.Failure;
import dev.observatory.navigation.MarkerStore;
import dev.observatory.navigation.NavigationJson;
import dev.observatory.navigation.NavigationLibrary;
import dev.observatory.navigation.ProcedureJson;
import dev.observatory.navigation.RevisionedStore;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** The small, independently polled navigation feed and its scoped editor routes. */
final class NavigationHttp {
    private static final Gson JSON = NavigationJson.GSON;
    private static final String MARKERS = "/api/v1/markers";
    private static final String APPROACHES = "/api/v1/approaches";
    private static final String ZONES = "/api/v1/zones";
    private static final String OBSTRUCTIONS = "/api/v1/obstructions";
    private static final String AIRFIELDS = "/api/v1/airfields";
    private static final String PROCEDURES = "/api/v1/procedures";
    private static final String FIXES = "/api/v1/fixes";
    private static final String MANUAL = "manual";
    private static final String ID = "([A-Za-z0-9][A-Za-z0-9_-]{0,63})";
    private static final Pattern MARKER_PATH = Pattern.compile(MARKERS + "/" + ID);
    private static final Pattern APPROACH_PATH = Pattern.compile(APPROACHES + "/" + ID + "(/guidance|/geometry)?");
    private static final Pattern ZONE_PATH = Pattern.compile(ZONES + "/" + ID);
    private static final Pattern OBSTRUCTION_PATH = Pattern.compile(OBSTRUCTIONS + "/" + ID);
    private static final Pattern AIRFIELD_PATH = Pattern.compile(AIRFIELDS + "/" + ID);
    private static final Pattern PROCEDURE_PATH = Pattern.compile(PROCEDURES + "/" + ID + "(/geometry)?");
    // Only the hazards suffix belongs here. Other airship paths stay with the telemetry routes.
    private static final Pattern HAZARDS_PATH = Pattern.compile(
            "/api/v1/airships/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/hazards");
    private static final int MAX_BODY = 32_768;
    private static final String INVALID_QUERY = "Invalid navigation query";
    private static final Set<String> GUIDANCE_PARAMETERS = Set.of(
            "airshipId", "gate", "bowOffsetDegrees", "offsetX", "offsetY", "offsetZ", "lookaheadSeconds");
    private static final Set<String> HAZARD_PARAMETERS = Set.of("lookaheadSeconds", "offsetX", "offsetY", "offsetZ");
    private static final Set<String> PROCEDURE_PARAMETERS = Set.of("dimension", "airfieldId", "kind");
    private static final Set<String> EXPECTED_REVISION = Set.of("expectedRevision");

    private final ObservatoryNavigation navigation;
    private final NamedTokens publishers;

    NavigationHttp(ObservatoryNavigation navigation, String publisherSettings) throws IOException {
        this.navigation = navigation;
        publishers = NamedTokens.parse(publisherSettings, Set.of(MANUAL),
                "OBSERVATORY_MARKER_PUBLISHERS must be a JSON object mapping distinct source IDs to distinct tokens.");
    }

    void requireSeparateCredentials(String map, String telemetry, String management) throws IOException {
        publishers.requireSeparate("Marker publisher credentials must be separate from map, telemetry, and management credentials.",
                null, map, telemetry, management);
    }

    /** The marker publisher table, so other scoped credentials can be kept distinct from it. */
    NamedTokens publishers() { return publishers; }

    void serve(HttpExchange exchange, Route route, byte[] map, byte[] telemetry, byte[] manage,
            JsonRequests.Response json) throws IOException {
        String method = exchange.getRequestMethod();
        if (!route.kind().allows(method)) {
            exchange.getResponseHeaders().set("Allow", route.kind().allow);
            exchange.sendResponseHeaders(405, -1);
            return;
        }
        byte[] actual = JsonRequests.presented(exchange);
        boolean management = JsonRequests.matches(manage, actual);
        boolean read = management || JsonRequests.matches(map, actual) || JsonRequests.matches(telemetry, actual);
        if ("GET".equals(method)) {
            if (!read) {
                JsonRequests.unauthorized(exchange);
                return;
            }
            try {
                var value = read(route, JsonRequests.query(exchange, route.kind().parameters, INVALID_QUERY));
                json.send(encode(value), route.kind().revalidate);
            } catch (Failure failure) {
                MapHttp.sendText(exchange, failure.status, failure.getMessage());
            } catch (NavigationLibrary.Unresolved unresolved) {
                // Only a damaged or hand-edited save reaches this. The revision lets an editor replace or delete it.
                MapHttp.sendText(exchange, 409, "Procedure " + unresolved.id() + " at revision " + unresolved.revision()
                        + " names a waypoint or landing zone that is missing.");
            } catch (IllegalArgumentException invalid) {
                MapHttp.sendText(exchange, 400, "Invalid navigation request");
            }
        } else {
            String source = management ? MANUAL : route.kind() == Kind.MARKER ? publishers.identify(actual) : null;
            if (source == null) {
                JsonRequests.unauthorized(exchange);
                return;
            }
            mutate(exchange, route, method, source, management, json);
        }
    }

    private Object read(Route route, Map<String, String> query) {
        return switch (route.kind()) {
            case MARKERS -> {
                String dimension = MapMarkers.requireDimension(query.get("dimension"));
                var snapshot = navigation.markerSnapshot(dimension);
                yield new Markers(snapshot.schemaVersion(), navigation.worldId(), dimension, snapshot.markers());
            }
            case APPROACHES -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Approaches(ApproachNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.approaches(dimension));
            }
            case APPROACH -> stamped(navigation.approach(route.id()).orElseThrow(NavigationHttp::missing));
            case GUIDANCE -> stamped(navigation.guide(route.id(), gate(query), airship(query), bow(query), offset(query),
                    lookahead(query)).orElseThrow(NavigationHttp::missing));
            case GEOMETRY -> stamped(navigation.geometry(route.id(), spacing(query)).orElseThrow(NavigationHttp::missing));
            case DRAFT -> stamped(navigation.draft(airship(query), bow(query))
                    .orElseThrow(() -> new Failure(404, "No continuous flight track is available for this ship")));
            case ZONES -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Zones(ApproachNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.zones(dimension));
            }
            case ZONE -> stamped(navigation.zone(route.id())
                    .orElseThrow(() -> new Failure(404, "Landing zone not found")));
            case OBSTRUCTIONS -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Obstructions(ApproachNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.obstructions(dimension));
            }
            case OBSTRUCTION -> stamped(navigation.obstruction(route.id())
                    .orElseThrow(() -> new Failure(404, "Obstruction not found")));
            case HAZARDS -> stamped(navigation.hazards(uuid(route.id()), lookahead(query), offset(query)));
            case AIRFIELDS -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Airfields(ProcedureNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.airfields(dimension));
            }
            case AIRFIELD -> stamped(navigation.airfield(route.id())
                    .orElseThrow(() -> new Failure(404, "Airfield not found")));
            case PROCEDURES -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Procedures(ProcedureNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.procedures(dimension, query.get("airfieldId"), query.get("kind")));
            }
            case PROCEDURE -> stamped(navigation.procedure(route.id())
                    .orElseThrow(NavigationHttp::missingProcedure));
            case PROCEDURE_GEOMETRY -> stamped(navigation.procedureGeometry(route.id(), spacing(query))
                    .orElseThrow(NavigationHttp::missingProcedure));
            case FIXES -> {
                String dimension = ApproachNavigation.requireDimension(query.get("dimension"));
                yield new Fixes(ProcedureNavigation.SCHEMA_VERSION, navigation.worldId(), dimension,
                        navigation.fixes(dimension));
            }
            case MARKER -> throw new IllegalStateException("Marker write route");
        };
    }

    private void mutate(HttpExchange exchange, Route route, String method, String source, boolean management,
            JsonRequests.Response json) throws IOException {
        Object result;
        try {
            var parameters = JsonRequests.query(exchange,
                    "DELETE".equals(method) ? route.kind().deleteParameters : Set.of(), INVALID_QUERY);
            if ("DELETE".equals(method)) {
                String requestedSource = parameters.get("source");
                if (requestedSource != null && !management) throw new Failure(403, "Management key required");
                boolean deleted = switch (route.kind()) {
                    case MARKER -> navigation.deleteMarker(requestedSource == null ? source : requestedSource, route.id());
                    case APPROACH -> navigation.deleteApproach(route.id(), expectedRevision(parameters));
                    case ZONE -> navigation.deleteZone(route.id(), expectedRevision(parameters));
                    case OBSTRUCTION -> navigation.deleteObstruction(route.id(), expectedRevision(parameters));
                    case AIRFIELD -> navigation.deleteAirfield(route.id(), expectedRevision(parameters));
                    case PROCEDURE -> navigation.deleteProcedure(route.id(), expectedRevision(parameters));
                    default -> throw new IllegalStateException("Read-only navigation route");
                };
                exchange.sendResponseHeaders(deleted ? 204 : 404, -1);
                return;
            }
            var body = JsonRequests.body(exchange, MAX_BODY, "Navigation payload");
            result = stamped(switch (route.kind()) {
                case MARKER -> navigation.putMarker(source, route.id(), MarkerStore.parseDraft(body));
                case APPROACH -> putApproach(route.id(), body);
                case ZONE -> navigation.putZone(route.id(),
                        NavigationJson.decodeZoneDefinition(fields(body)), bodyRevision(body));
                case OBSTRUCTION -> navigation.putObstruction(route.id(),
                        NavigationJson.decodeObstructionDefinition(fields(body)), bodyRevision(body));
                case AIRFIELD -> navigation.putAirfield(route.id(),
                        ProcedureJson.decodeAirfieldDefinition(fields(body)), bodyRevision(body));
                case PROCEDURE -> navigation.putProcedure(route.id(),
                        ProcedureJson.decodeProcedureDefinition(fields(body)), bodyRevision(body));
                default -> throw new IllegalStateException("Read-only navigation route");
            });
        } catch (Failure failure) {
            exchange.sendResponseHeaders(failure.status, -1);
            return;
        } catch (RevisionedStore.RevisionConflict conflict) {
            MapHttp.sendText(exchange, 409, capitalized(conflict.noun()) + " changed. Reload its current revision.");
            return;
        } catch (NavigationLibrary.ReferenceConflict conflict) {
            MapHttp.sendText(exchange, 409, conflict.getMessage() + ".");
            return;
        } catch (IllegalArgumentException malformed) {
            MapHttp.sendText(exchange, 400, "Invalid navigation data");
            return;
        } catch (IllegalStateException | IOException unavailable) {
            MapHttp.sendText(exchange, 503, "Navigation data could not be saved");
            return;
        }
        json.send(encode(result), false);
    }

    private ApproachNavigation.Route putApproach(String id, JsonObject body) throws IOException {
        long expected = bodyRevision(body);
        var route = NavigationJson.decodeRouteFields(fields(body));
        return navigation.putApproach(id, route.name(), route.dimension(), route.gates(), route.landingZoneId(),
                route.airfieldId(), expected);
    }

    /** Every write body carries an {@code expectedRevision}. */
    private static long bodyRevision(JsonObject body) {
        return NavigationJson.revision(body.get("expectedRevision"));
    }

    /** The body's authored fields, which the decoders check against their exact key sets. */
    private static JsonObject fields(JsonObject body) {
        var fields = body.deepCopy();
        fields.remove("expectedRevision");
        return fields;
    }

    private static String capitalized(String noun) {
        return Character.toUpperCase(noun.charAt(0)) + noun.substring(1);
    }

    private JsonObject stamped(Object value) {
        var entity = JSON.toJsonTree(value).getAsJsonObject();
        entity.addProperty("schemaVersion", 1);
        entity.addProperty("worldId", navigation.worldId().toString());
        return entity;
    }

    private static UUID airship(Map<String, String> query) {
        return uuid(query.getOrDefault("airshipId", ""));
    }

    private static int gate(Map<String, String> query) {
        return Integer.parseInt(query.getOrDefault("gate", "0"));
    }

    private static double bow(Map<String, String> query) {
        return decimal(query.getOrDefault("bowOffsetDegrees", "0"));
    }

    private static double lookahead(Map<String, String> query) {
        String raw = query.get("lookaheadSeconds");
        return ApproachNavigation.requireLookahead(raw == null ? ApproachNavigation.DEFAULT_LOOKAHEAD_SECONDS : decimal(raw));
    }

    private static double spacing(Map<String, String> query) {
        String raw = query.get("spacing");
        double spacing = raw == null ? ApproachNavigation.DEFAULT_PATH_SPACING : decimal(raw);
        if (!(spacing >= ApproachNavigation.MIN_PATH_SPACING && spacing <= ApproachNavigation.MAX_PATH_SPACING)) {
            throw new IllegalArgumentException("Path spacing must be between 0.5 and 64 blocks");
        }
        return spacing;
    }

    private static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IllegalArgumentException("Invalid airship UUID");
        return id;
    }

    private static AirshipTelemetry.Vector offset(Map<String, String> query) {
        if (!(query.containsKey("offsetX") || query.containsKey("offsetY") || query.containsKey("offsetZ"))) return null;
        return new AirshipTelemetry.Vector(decimal(query.get("offsetX")), decimal(query.get("offsetY")), decimal(query.get("offsetZ")));
    }

    private static double decimal(String raw) {
        if (raw == null || raw.length() > 32) throw new IllegalArgumentException("Expected decimal");
        return new BigDecimal(raw).doubleValue();
    }

    private static long expectedRevision(Map<String, String> query) {
        String value = query.get("expectedRevision");
        if (value == null || !value.matches("0|[1-9][0-9]{0,18}")) throw new IllegalArgumentException("Expected revision");
        return Long.parseLong(value);
    }

    private static byte[] encode(Object value) { return JSON.toJson(value).getBytes(StandardCharsets.UTF_8); }

    private static Failure missing() { return new Failure(404, "Approach not found"); }

    private static Failure missingProcedure() { return new Failure(404, "Procedure not found"); }

    private enum Kind {
        MARKERS("GET", Set.of("dimension"), Set.of(), true),
        MARKER("PUT, DELETE", Set.of(), Set.of("source"), false),
        APPROACHES("GET", Set.of("dimension"), Set.of(), true),
        APPROACH("GET, PUT, DELETE", Set.of(), EXPECTED_REVISION, false),
        GUIDANCE("GET", GUIDANCE_PARAMETERS, Set.of(), false),
        // A geometry depends only on the approach revision, so it revalidates like the lists.
        GEOMETRY("GET", Set.of("spacing"), Set.of(), true),
        DRAFT("GET", Set.of("airshipId", "bowOffsetDegrees"), Set.of(), false),
        ZONES("GET", Set.of("dimension"), Set.of(), true),
        ZONE("GET, PUT, DELETE", Set.of(), EXPECTED_REVISION, false),
        OBSTRUCTIONS("GET", Set.of("dimension"), Set.of(), true),
        OBSTRUCTION("GET, PUT, DELETE", Set.of(), EXPECTED_REVISION, false),
        HAZARDS("GET", HAZARD_PARAMETERS, Set.of(), false),
        AIRFIELDS("GET", Set.of("dimension"), Set.of(), true),
        AIRFIELD("GET, PUT, DELETE", Set.of(), EXPECTED_REVISION, false),
        // Procedure reads resolve the current fixes, and their content-derived ETags change when a fix moves.
        PROCEDURES("GET", PROCEDURE_PARAMETERS, Set.of(), true),
        PROCEDURE("GET, PUT, DELETE", Set.of(), EXPECTED_REVISION, false),
        PROCEDURE_GEOMETRY("GET", Set.of("spacing"), Set.of(), true),
        FIXES("GET", Set.of("dimension"), Set.of(), true);

        final String allow;
        final Set<String> methods;
        final Set<String> parameters;
        final Set<String> deleteParameters;
        final boolean revalidate;

        Kind(String allow, Set<String> parameters, Set<String> deleteParameters, boolean revalidate) {
            this.allow = allow;
            methods = Set.of(allow.split(", "));
            this.parameters = parameters;
            this.deleteParameters = deleteParameters;
            this.revalidate = revalidate;
        }

        boolean allows(String method) { return methods.contains(method); }
    }

    record Route(Kind kind, String id) {
        static Route match(String path) {
            if (path == null) return null;
            if (MARKERS.equals(path)) return new Route(Kind.MARKERS, null);
            if (APPROACHES.equals(path)) return new Route(Kind.APPROACHES, null);
            if (ZONES.equals(path)) return new Route(Kind.ZONES, null);
            if (OBSTRUCTIONS.equals(path)) return new Route(Kind.OBSTRUCTIONS, null);
            if (AIRFIELDS.equals(path)) return new Route(Kind.AIRFIELDS, null);
            if (PROCEDURES.equals(path)) return new Route(Kind.PROCEDURES, null);
            if (FIXES.equals(path)) return new Route(Kind.FIXES, null);
            if ((APPROACHES + "/draft").equals(path)) return new Route(Kind.DRAFT, null);
            var airfield = AIRFIELD_PATH.matcher(path);
            if (airfield.matches()) return new Route(Kind.AIRFIELD, airfield.group(1));
            var procedure = PROCEDURE_PATH.matcher(path);
            if (procedure.matches()) {
                return new Route(procedure.group(2) == null ? Kind.PROCEDURE : Kind.PROCEDURE_GEOMETRY, procedure.group(1));
            }
            var marker = MARKER_PATH.matcher(path);
            if (marker.matches()) return new Route(Kind.MARKER, marker.group(1));
            var zone = ZONE_PATH.matcher(path);
            if (zone.matches()) return new Route(Kind.ZONE, zone.group(1));
            var obstruction = OBSTRUCTION_PATH.matcher(path);
            if (obstruction.matches()) return new Route(Kind.OBSTRUCTION, obstruction.group(1));
            var hazards = HAZARDS_PATH.matcher(path);
            if (hazards.matches()) return new Route(Kind.HAZARDS, hazards.group(1));
            var approach = APPROACH_PATH.matcher(path);
            if (!approach.matches() || "draft".equals(approach.group(1))) return null;
            Kind kind = approach.group(2) == null ? Kind.APPROACH
                    : approach.group(2).equals("/guidance") ? Kind.GUIDANCE : Kind.GEOMETRY;
            return new Route(kind, approach.group(1));
        }

        boolean acceptsBody(String method) { return "PUT".equals(method) && kind.allows(method); }
    }

    private record Markers(int schemaVersion, UUID worldId, String dimension, List<MapMarkers.Marker> markers) {}
    private record Approaches(int schemaVersion, UUID worldId, String dimension, List<ApproachNavigation.Route> approaches) {}
    private record Zones(int schemaVersion, UUID worldId, String dimension, List<ApproachNavigation.LandingZone> zones) {}
    private record Obstructions(int schemaVersion, UUID worldId, String dimension,
            List<ApproachNavigation.Obstruction> obstructions) {}
    private record Airfields(int schemaVersion, UUID worldId, String dimension,
            List<ProcedureNavigation.Airfield> airfields) {}
    private record Procedures(int schemaVersion, UUID worldId, String dimension,
            List<ProcedureNavigation.Procedure> procedures) {}
    private record Fixes(int schemaVersion, UUID worldId, String dimension, List<ProcedureNavigation.FixUsage> fixes) {}
}
