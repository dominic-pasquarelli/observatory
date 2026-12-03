package dev.observatory.map;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.observatory.api.ShipControls;
import dev.observatory.control.ShipControlJson;
import dev.observatory.control.ShipControlRelay;
import dev.observatory.map.JsonRequests.Failure;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The ship control relay's routes under {@code /api/v1/airships/{id}}. Controllers publish manifests and fetch and
 * acknowledge their commands with their own tokens. The management key sends commands. The map, telemetry and
 * management keys read a craft's controls. Every request is a short in-memory update, so it runs on the listener's
 * live threads and never waits for a controller.
 */
final class ControlHttp {
    private static final String UUID_TEXT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    // Only the controls and commands suffixes belong here. Other airship paths stay with their own routes.
    private static final Pattern PATH = Pattern.compile(
            "/api/v1/airships/(" + UUID_TEXT + ")/(controls|commands)(?:/(" + UUID_TEXT + "))?");
    private static final Pattern SEQUENCE = Pattern.compile("0|[1-9][0-9]{0,17}");
    private static final int MAX_MANIFEST = 65_536;
    private static final int MAX_COMMAND = 4_096;
    private static final int MAX_ACKNOWLEDGEMENT = 2_048;
    private static final String INVALID_QUERY = "Invalid control query";
    private static final String READ_KEY = "Map, telemetry or management access key required";
    private static final String MANAGEMENT_KEY = "Management access key required";
    private static final String CONTROLLER_TOKEN = "Controller token required";

    private final ShipControlRelay relay;
    private final NamedTokens controllers;

    ControlHttp(ShipControlRelay relay, String controllerSettings) throws IOException {
        this.relay = relay;
        controllers = NamedTokens.parse(controllerSettings, Set.of(),
                "OBSERVATORY_CONTROLLERS must be a JSON object mapping distinct controller IDs to distinct tokens.");
    }

    /** Controller tokens must differ from every other credential the listener accepts. */
    void requireSeparateCredentials(String map, String telemetry, String management, NamedTokens publishers)
            throws IOException {
        controllers.requireSeparate("Controller credentials must be separate from map, telemetry, management, "
                + "and marker publisher credentials.", publishers, map, telemetry, management);
    }

    void serve(HttpExchange exchange, Route route, byte[] map, byte[] telemetry, byte[] manage,
            JsonRequests.Response json) throws IOException {
        String method = exchange.getRequestMethod();
        if (!route.kind().allows(method)) {
            exchange.getResponseHeaders().set("Allow", route.kind().allow);
            MapHttp.sendText(exchange, 405, "Method not allowed");
            return;
        }
        byte[] presented = JsonRequests.presented(exchange);
        try {
            switch (route.kind()) {
                case CONTROLS -> {
                    if ("GET".equals(method)) {
                        boolean management = JsonRequests.matches(manage, presented);
                        if (!management && !JsonRequests.matches(map, presented)
                                && !JsonRequests.matches(telemetry, presented)) {
                            JsonRequests.unauthorized(exchange, READ_KEY);
                            return;
                        }
                        JsonRequests.query(exchange, Set.of(), INVALID_QUERY);
                        json.send(encode(relay.status(route.airship(), management)), true);
                        return;
                    }
                    String controller = controller(exchange, presented);
                    if (controller == null) return;
                    JsonRequests.query(exchange, Set.of(), INVALID_QUERY);
                    if ("DELETE".equals(method)) {
                        if (relay.release(controller, route.airship())) exchange.sendResponseHeaders(204, -1);
                        else MapHttp.sendText(exchange, 404, ShipControls.Reason.NO_CONTROLLER.message());
                        return;
                    }
                    var manifest = ShipControlJson.decodeManifest(JsonRequests.body(exchange, MAX_MANIFEST, "Manifest"));
                    json.send(encode(relay.publish(controller, route.airship(), manifest)), false);
                }
                case COMMANDS -> {
                    if ("GET".equals(method)) {
                        String controller = controller(exchange, presented);
                        if (controller == null) return;
                        long after = after(JsonRequests.query(exchange, Set.of("after"), INVALID_QUERY));
                        json.send(encode(relay.fetch(controller, route.airship(), after)), true);
                        return;
                    }
                    if (!JsonRequests.matches(manage, presented)) {
                        JsonRequests.unauthorized(exchange, MANAGEMENT_KEY);
                        return;
                    }
                    JsonRequests.query(exchange, Set.of(), INVALID_QUERY);
                    var command = ShipControlJson.decodeCommand(JsonRequests.body(exchange, MAX_COMMAND, "Command"));
                    json.send(encode(relay.send(route.airship(), command)), false);
                }
                case COMMAND -> {
                    String controller = controller(exchange, presented);
                    if (controller == null) return;
                    JsonRequests.query(exchange, Set.of(), INVALID_QUERY);
                    var acknowledgement = ShipControlJson.decodeAcknowledgement(
                            JsonRequests.body(exchange, MAX_ACKNOWLEDGEMENT, "Acknowledgement"));
                    json.send(encode(relay.acknowledge(controller, route.airship(), route.command(), acknowledgement)),
                            false);
                }
            }
        } catch (Failure failure) {
            MapHttp.sendText(exchange, failure.status, failure.getMessage());
        } catch (ShipControls.Conflict conflict) {
            int status = status(conflict.reason());
            if (status == 429 || status == 503) exchange.getResponseHeaders().set("Retry-After", "1");
            MapHttp.sendText(exchange, status, conflict.getMessage());
        } catch (IllegalArgumentException invalid) {
            MapHttp.sendText(exchange, 400, "Invalid " + noun(route.kind(), method) + ": " + invalid.getMessage());
        }
    }

    /** The presenting controller, or null after answering 401. */
    private String controller(HttpExchange exchange, byte[] presented) throws IOException {
        String controller = controllers.identify(presented);
        if (controller == null) JsonRequests.unauthorized(exchange, CONTROLLER_TOKEN);
        return controller;
    }

    private static long after(Map<String, String> query) {
        String value = query.getOrDefault("after", "0");
        if (!SEQUENCE.matcher(value).matches()) throw new Failure(400, "Use after= with a non-negative command sequence.");
        return Long.parseLong(value);
    }

    private static int status(ShipControls.Reason reason) {
        return switch (reason) {
            case UNKNOWN_COMMAND -> 404;
            case QUEUE_FULL -> 429;
            case TOO_MANY_AIRSHIPS, NAVIGATION_UNAVAILABLE -> 503;
            default -> 409;
        };
    }

    private static String noun(Kind kind, String method) {
        return switch (kind) {
            case CONTROLS -> "manifest";
            case COMMANDS -> "GET".equals(method) ? "fetch" : "command";
            case COMMAND -> "acknowledgement";
        };
    }

    /** Every JSON response carries the schema version first. */
    private static byte[] encode(Object value) {
        var entity = new JsonObject();
        entity.addProperty("schemaVersion", ShipControls.SCHEMA_VERSION);
        ShipControlJson.GSON.toJsonTree(value).getAsJsonObject().entrySet()
                .forEach(field -> entity.add(field.getKey(), field.getValue()));
        return ShipControlJson.GSON.toJson(entity).getBytes(StandardCharsets.UTF_8);
    }

    enum Kind {
        CONTROLS("GET, PUT, DELETE"),
        COMMANDS("GET, POST"),
        COMMAND("POST");

        final String allow;
        private final Set<String> methods;

        Kind(String allow) {
            this.allow = allow;
            methods = Set.of(allow.split(", "));
        }

        boolean allows(String method) { return methods.contains(method); }
    }

    record Route(Kind kind, UUID airship, UUID command) {
        static Route match(String path) {
            if (path == null) return null;
            var matcher = PATH.matcher(path);
            if (!matcher.matches()) return null;
            var airship = UUID.fromString(matcher.group(1));
            boolean commands = "commands".equals(matcher.group(2));
            if (matcher.group(3) == null) return new Route(commands ? Kind.COMMANDS : Kind.CONTROLS, airship, null);
            return commands ? new Route(Kind.COMMAND, airship, UUID.fromString(matcher.group(3))) : null;
        }

        boolean acceptsBody(String method) {
            return switch (kind) {
                case CONTROLS -> "PUT".equals(method);
                case COMMANDS, COMMAND -> "POST".equals(method);
            };
        }
    }
}
