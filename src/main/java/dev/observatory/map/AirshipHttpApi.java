package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.ObservatoryAirships;
import dev.observatory.telemetry.AirshipTelemetryService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/** Serializes immutable telemetry published by the server. HTTP workers never read live world state. */
final class AirshipHttpApi implements MapHttp.Telemetry {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final int MAX_CACHED_TRAJECTORIES = 128;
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
            new Endpoint("GET", "/api/v1/diagnostics", "map"),
            new Endpoint("GET", "/api/v1/airships/{id}/trajectory?since={sequence}", "telemetry"),
            new Endpoint("GET", "/api/v1/map?part={part}&dimension={id}", "map"));
    private static final List<Endpoint> NAVIGATION_ENDPOINTS = List.of(
            new Endpoint("GET", "/api/v1/markers", "telemetry"),
            new Endpoint("PUT", "/api/v1/markers/{id}", "manage or marker publisher"),
            new Endpoint("DELETE", "/api/v1/markers/{id}", "manage or marker publisher"),
            new Endpoint("GET", "/api/v1/approaches", "telemetry"),
            new Endpoint("GET", "/api/v1/approaches/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/approaches/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/approaches/{id}", "manage"),
            new Endpoint("GET", "/api/v1/approaches/{id}/guidance", "telemetry"),
            new Endpoint("GET", "/api/v1/approaches/{id}/geometry", "telemetry"),
            new Endpoint("GET", "/api/v1/approaches/draft", "telemetry"),
            new Endpoint("GET", "/api/v1/zones", "telemetry"),
            new Endpoint("GET", "/api/v1/zones/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/zones/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/zones/{id}", "manage"),
            new Endpoint("GET", "/api/v1/obstructions", "telemetry"),
            new Endpoint("GET", "/api/v1/obstructions/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/obstructions/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/obstructions/{id}", "manage"),
            new Endpoint("GET", "/api/v1/airships/{id}/hazards", "telemetry"),
            new Endpoint("GET", "/api/v1/airfields", "telemetry"),
            new Endpoint("GET", "/api/v1/airfields/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/airfields/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/airfields/{id}", "manage"),
            new Endpoint("GET", "/api/v1/procedures", "telemetry"),
            new Endpoint("GET", "/api/v1/procedures/{id}", "telemetry"),
            new Endpoint("PUT", "/api/v1/procedures/{id}", "manage"),
            new Endpoint("DELETE", "/api/v1/procedures/{id}", "manage"),
            new Endpoint("GET", "/api/v1/procedures/{id}/geometry", "telemetry"),
            new Endpoint("GET", "/api/v1/fixes", "telemetry"));
    private static final List<Endpoint> CONTROL_ENDPOINTS = List.of(
            new Endpoint("GET", "/api/v1/airships/{id}/controls", "telemetry"),
            new Endpoint("PUT", "/api/v1/airships/{id}/controls", "controller"),
            new Endpoint("DELETE", "/api/v1/airships/{id}/controls", "controller"),
            new Endpoint("POST", "/api/v1/airships/{id}/commands", "manage"),
            new Endpoint("GET", "/api/v1/airships/{id}/commands?after={sequence}", "controller"),
            new Endpoint("POST", "/api/v1/airships/{id}/commands/{commandId}", "controller"),
            new Endpoint("GET", "/api/v1/airships/{id}/survey", "telemetry"),
            new Endpoint("PUT", "/api/v1/airships/{id}/survey", "manage"),
            new Endpoint("DELETE", "/api/v1/airships/{id}/survey", "manage"),
            new Endpoint("POST", "/api/v1/airships/{id}/survey/pause", "manage"),
            new Endpoint("POST", "/api/v1/airships/{id}/survey/resume", "manage"));

    private final MinecraftServer server;
    private final List<Endpoint> endpoints;
    private final Map<String, HttpPayload> capabilities = new ConcurrentHashMap<>();
    private final Map<UUID, EncodedTrajectory> trajectories = new ConcurrentHashMap<>();
    private volatile EncodedFrame frame;

    AirshipHttpApi(MinecraftServer server, boolean navigationAvailable, boolean controlsAvailable) {
        this.server = server;
        endpoints = java.util.stream.Stream.of(ENDPOINTS, navigationAvailable ? NAVIGATION_ENDPOINTS : List.<Endpoint>of(),
                controlsAvailable ? CONTROL_ENDPOINTS : List.<Endpoint>of()).flatMap(List::stream).toList();
    }

    @Override
    public HttpPayload capabilities() {
        String availability = ObservatoryAirships.latest(server).map(Snapshot::availability).orElse("starting");
        // Availability takes a handful of internal values, so the cache stays tiny.
        return capabilities.computeIfAbsent(availability, value -> encode(new Capabilities(AirshipTelemetry.SCHEMA_VERSION,
                AirshipTelemetry.INTERVAL_TICKS, AirshipTelemetryService.MAX_AIRSHIPS,
                AirshipTelemetry.MAX_TRAJECTORY_SAMPLES, List.of(new Integration("aeronautics", value)), endpoints)));
    }

    @Override
    public HttpPayload airships() {
        var current = current();
        return current == null ? null : current.list.get();
    }

    @Override
    public HttpPayload airship(UUID id) {
        var current = current();
        return current == null ? null : current.airship(id);
    }

    @Override
    public HttpPayload trajectory(UUID id) {
        var trajectory = ObservatoryAirships.trajectory(server, id).orElse(null);
        if (trajectory == null) {
            trajectories.remove(id);
            return null;
        }
        var cached = trajectories.get(id);
        if (cached == null || cached.trajectory() != trajectory) {
            cached = new EncodedTrajectory(trajectory, HttpPayload.lazy(() -> json(trajectory)));
            // At most one entry per reported craft. A burst of departures cannot grow the map without bound.
            if (trajectories.size() >= MAX_CACHED_TRAJECTORIES) trajectories.clear();
            trajectories.put(id, cached);
        }
        return cached.payload().get();
    }

    @Override
    public HttpPayload trajectory(UUID id, long since) {
        var trajectory = ObservatoryAirships.trajectory(server, id).orElse(null);
        return trajectory == null ? null : encode(TrajectoryDelta.of(trajectory, since));
    }

    byte[] rename(UUID id, String name) throws IOException {
        var change = AirshipTelemetryService.rename(server, id, name);
        return change == null ? null : json(change);
    }

    /** Reuses the encodings of the latest capture until the collector publishes another. */
    private EncodedFrame current() {
        var snapshot = ObservatoryAirships.latest(server).orElse(null);
        if (snapshot == null) return null;
        var cached = frame;
        if (cached != null && (cached.snapshot == snapshot || cached.snapshot.equals(snapshot))) return cached;
        var created = new EncodedFrame(snapshot);
        frame = created;
        return created;
    }

    private static HttpPayload encode(Object value) { return HttpPayload.of(json(value)); }

    private static byte[] json(Object value) { return JSON.toJson(value).getBytes(StandardCharsets.UTF_8); }

    private static final class EncodedFrame {
        private final Snapshot snapshot;
        private final Supplier<HttpPayload> list;
        private final Map<UUID, HttpPayload> airships = new ConcurrentHashMap<>();

        private EncodedFrame(Snapshot snapshot) {
            this.snapshot = snapshot;
            this.list = HttpPayload.lazy(() -> json(snapshot));
        }

        /** Only craft present in this capture get an entry, so the map is bounded by the capture. */
        private HttpPayload airship(UUID id) {
            var cached = airships.get(id);
            if (cached != null) return cached;
            for (State state : snapshot.airships()) {
                if (!state.id().equals(id)) continue;
                return airships.computeIfAbsent(id, ignored -> encode(new Detail(snapshot.schemaVersion(),
                        snapshot.sampledAt(), snapshot.sequence(), state)));
            }
            return null;
        }
    }

    private record EncodedTrajectory(Trajectory trajectory, Supplier<HttpPayload> payload) {}

    /**
     * Samples after a sequence the client already holds. {@code delta} is false when that sequence falls outside
     * the retained trail, for example after the trail restarted or aged past it. The samples then replace the trail.
     */
    record TrajectoryDelta(int schemaVersion, UUID id, String dimension, int intervalTicks, long since, boolean delta,
            List<Sample> samples) {
        static TrajectoryDelta of(Trajectory trajectory, long since) {
            var samples = trajectory.samples();
            boolean delta = !samples.isEmpty() && since >= samples.getFirst().sequence() - 1
                    && since <= samples.getLast().sequence();
            int start = samples.size();
            if (delta) {
                while (start > 0 && samples.get(start - 1).sequence() > since) start--;
            } else {
                start = 0;
            }
            return new TrajectoryDelta(trajectory.schemaVersion(), trajectory.id(), trajectory.dimension(),
                    trajectory.intervalTicks(), since, delta, samples.subList(start, samples.size()));
        }
    }

    private record Capabilities(int schemaVersion, int intervalTicks, int maxAirships, int maxTrajectorySamples,
            List<Integration> integrations, List<Endpoint> endpoints) {}
    private record Integration(String id, String availability) {}
    private record Endpoint(String method, String path, String scope) {}
    private record Detail(int schemaVersion, long sampledAt, long sequence, State airship) {}
}
