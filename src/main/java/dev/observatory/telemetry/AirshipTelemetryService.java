package dev.observatory.telemetry;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.integration.OptionalIntegrations;
import dev.observatory.integration.SableMapMarkers;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/** Captures on the server tick thread and publishes immutable position and history frames. */
public final class AirshipTelemetryService {
    public static final int MAX_AIRSHIPS = 96;
    private static final Map<MinecraftServer, Collector> COLLECTORS = new ConcurrentHashMap<>();

    private AirshipTelemetryService() {}

    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % AirshipTelemetry.INTERVAL_TICKS != 0) return;
        COLLECTORS.computeIfAbsent(server, Collector::new).capture(server);
    }

    public static void stop(MinecraftServer server) {
        var collector = COLLECTORS.remove(server);
        if (collector != null && collector.names != null) collector.names.close();
    }

    public static Optional<Snapshot> snapshot(MinecraftServer server) {
        var collector = COLLECTORS.get(server);
        var frame = collector == null ? null : collector.published;
        if (frame == null) return Optional.empty();
        return Optional.of(collector.names == null ? frame.snapshot() : collector.named(frame));
    }

    /** Changes an Observatory label for a tracked airship. An empty name restores the captured native name. */
    public static NameChange rename(MinecraftServer server, UUID id, String name) throws IOException {
        String normalized = AirshipNames.normalize(name);
        var collector = COLLECTORS.get(server);
        var frame = collector == null ? null : collector.published;
        if (frame == null || collector.names == null || !frame.snapshot().availability().equals("available")) {
            throw new IllegalStateException("Airship tracking is unavailable");
        }
        for (State state : frame.snapshot().airships()) {
            if (!state.id().equals(id)) continue;
            collector.names.update(id, normalized);
            return new NameChange(id.toString(), normalized.isEmpty() ? state.name() : normalized);
        }
        return null;
    }

    public record NameChange(String id, String name) {}

    public static Optional<Trajectory> trajectory(MinecraftServer server, UUID id) {
        var frame = latest(server);
        return frame == null ? Optional.empty() : Optional.ofNullable(frame.trajectories().get(id));
    }

    private static Frame latest(MinecraftServer server) {
        Collector collector = COLLECTORS.get(server);
        return collector == null ? null : collector.published;
    }

    private static Snapshot withNames(Snapshot snapshot, Map<UUID, String> names) {
        if (names.isEmpty() || snapshot.airships().isEmpty()) return snapshot;
        List<State> states = snapshot.airships().stream().map(state -> {
            String name = names.get(state.id());
            if (name == null || name.equals(state.name())) return state;
            return new State(state.id(), state.dimension(), name, state.position(), state.orientation(),
                    state.headingDegrees(), state.linearVelocity(), state.angularVelocity());
        }).toList();
        return new Snapshot(snapshot.schemaVersion(), snapshot.sampledAt(), snapshot.sequence(), snapshot.intervalTicks(),
                snapshot.availability(), snapshot.truncated(), states);
    }

    private static final class Collector {
        private final boolean installed = OptionalIntegrations.isModLoaded("aeronautics")
                && OptionalIntegrations.isModLoaded("sable");
        private final AirshipNames names;
        private final Map<UUID, AirshipTrack> tracks = new LinkedHashMap<>();
        private volatile Frame published;
        private volatile Named named;
        private long sequence;

        private Collector(MinecraftServer server) {
            names = installed ? new AirshipNames(server.getWorldPath(LevelResource.ROOT)) : null;
        }

        /** Applies saved names once per capture and alias change, so readers share one immutable snapshot. */
        private Snapshot named(Frame frame) {
            var aliases = names.snapshot();
            var cached = named;
            if (cached != null && cached.frame() == frame && cached.aliases() == aliases) return cached.snapshot();
            var snapshot = withNames(frame.snapshot(), aliases);
            named = new Named(frame, aliases, snapshot);
            return snapshot;
        }

        private void capture(MinecraftServer server) {
            if (!installed) {
                if (published == null) {
                    published = new Frame(snapshot(System.currentTimeMillis(), ++sequence, "missing", false, List.of()),
                            Map.of());
                }
                return;
            }

            long sampledAt = System.currentTimeMillis();
            long currentSequence = ++sequence;
            var states = new LinkedHashMap<UUID, State>();
            String availability = "unavailable";
            boolean truncated = false;
            for (var level : server.getAllLevels()) {
                var result = SableMapMarkers.read(level, MAX_AIRSHIPS - states.size());
                if (result.status().equals("available")) availability = "available";
                truncated |= result.truncated();
                String dimension = level.dimension().location().toString();
                for (var marker : result.markers()) {
                    if (Math.abs(marker.x()) > 30_000_000 || Math.abs(marker.z()) > 30_000_000) continue;
                    var id = UUID.fromString(marker.id());
                    states.putIfAbsent(id, new State(id, dimension, marker.label(),
                            new Vector(marker.x(), marker.y(), marker.z()), marker.orientation(), marker.yaw(),
                            marker.linearVelocity(), marker.angularVelocity()));
                }
            }

            tracks.keySet().retainAll(states.keySet());
            var trajectories = new LinkedHashMap<UUID, Trajectory>();
            for (State state : states.values()) {
                var track = tracks.computeIfAbsent(state.id(), id -> new AirshipTrack());
                track.update(state, sampledAt, currentSequence);
                trajectories.put(state.id(), track.trajectory());
            }
            published = new Frame(snapshot(sampledAt, currentSequence, availability, truncated,
                    List.copyOf(states.values())), Map.copyOf(trajectories));
        }
    }

    private static Snapshot snapshot(long sampledAt, long sequence, String availability, boolean truncated,
            List<State> states) {
        return new Snapshot(AirshipTelemetry.SCHEMA_VERSION, sampledAt, sequence, AirshipTelemetry.INTERVAL_TICKS,
                availability, truncated, states);
    }

    private record Frame(Snapshot snapshot, Map<UUID, Trajectory> trajectories) {}
    private record Named(Frame frame, Map<UUID, String> aliases, Snapshot snapshot) {}
}
