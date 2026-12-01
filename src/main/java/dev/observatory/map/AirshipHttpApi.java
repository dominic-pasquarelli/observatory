package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.ObservatoryAirships;
import dev.observatory.telemetry.AirshipTelemetryService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/** Serializes immutable telemetry published by the server. HTTP workers never read live world state. */
final class AirshipHttpApi implements MapHttp.Telemetry {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final List<Endpoint> ENDPOINTS = List.of(
            new Endpoint("GET", "/api/v1/capabilities", "telemetry"),
            new Endpoint("GET", "/api/v1/airships", "telemetry"),
            new Endpoint("GET", "/api/v1/airships/{id}", "telemetry"),
            new Endpoint("GET", "/api/v1/airships/{id}/trajectory", "telemetry"),
            new Endpoint("POST", "/api/v1/airships/{id}/name", "manage"),
            new Endpoint("GET", "/api/v1/map", "map"),
            new Endpoint("GET", "/api/v1/map?part=markers", "map"),
            new Endpoint("GET", "/api/v1/map?part=terrain", "map"),
            new Endpoint("GET", "/api/v1/map?part=models", "map"),
            new Endpoint("GET", "/api/v1/atlas", "map"),
            new Endpoint("GET", "/api/v1/atlas-index", "map"),
            new Endpoint("GET", "/api/v1/atlas-region", "map"),
            new Endpoint("GET", "/api/v1/detail", "map"),
            new Endpoint("GET", "/api/v1/detail-index", "map"),
            new Endpoint("GET", "/api/v1/diagnostics", "map"));
    private static final List<Endpoint> NAVIGATION_ENDPOINTS = List.of(
            new Endpoint("GET", "/api/v1/markers", "telemetry"),
            new Endpoint("PUT", "/api/v1/markers/{id}", "manage or marker publisher"),
            new Endpoint("DELETE", "/api/v1/markers/{id}", "manage or marker publisher"),
            new Endpoint("GET", "/api/v1/approaches", "telemetry"),
            new Endpoint("GET", "/api/v1/approaches/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/approaches/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/approaches/{id}", "manage"),
            new Endpoint("GET", "/api/v1/approaches/{id}/guidance", "telemetry"),
            new Endpoint("GET", "/api/v1/approaches/draft", "telemetry"));

    private final MinecraftServer server;
    private final List<Endpoint> endpoints;

    AirshipHttpApi(MinecraftServer server, boolean navigationAvailable) {
        this.server = server;
        endpoints = navigationAvailable
                ? java.util.stream.Stream.concat(ENDPOINTS.stream(), NAVIGATION_ENDPOINTS.stream()).toList() : ENDPOINTS;
    }

    @Override
    public byte[] capabilities() {
        String availability = ObservatoryAirships.latest(server).map(AirshipTelemetry.Snapshot::availability)
                .orElse("starting");
        return encode(new Capabilities(AirshipTelemetry.SCHEMA_VERSION, AirshipTelemetry.INTERVAL_TICKS,
                AirshipTelemetryService.MAX_AIRSHIPS, AirshipTelemetry.MAX_TRAJECTORY_SAMPLES,
                List.of(new Integration("aeronautics", availability)), endpoints));
    }

    @Override
    public byte[] airships() { return ObservatoryAirships.latest(server).map(AirshipHttpApi::encode).orElse(null); }

    @Override
    public byte[] airship(UUID id) {
        return ObservatoryAirships.latest(server).flatMap(frame -> frame.airships().stream()
                .filter(airship -> airship.id().equals(id)).findFirst()
                .map(airship -> new Detail(frame.schemaVersion(), frame.sampledAt(), frame.sequence(), airship)))
                .map(AirshipHttpApi::encode).orElse(null);
    }

    @Override
    public byte[] trajectory(UUID id) { return ObservatoryAirships.trajectory(server, id).map(AirshipHttpApi::encode).orElse(null); }

    byte[] rename(UUID id, String name) throws IOException {
        var change = AirshipTelemetryService.rename(server, id, name);
        return change == null ? null : encode(change);
    }

    private static byte[] encode(Object value) { return JSON.toJson(value).getBytes(StandardCharsets.UTF_8); }

    private record Capabilities(int schemaVersion, int intervalTicks, int maxAirships, int maxTrajectorySamples,
            List<Integration> integrations, List<Endpoint> endpoints) {}
    private record Integration(String id, String availability) {}
    private record Endpoint(String method, String path, String scope) {}
    private record Detail(int schemaVersion, long sampledAt, long sequence, State airship) {}
}
