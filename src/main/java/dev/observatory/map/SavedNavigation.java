package dev.observatory.map;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.ObservatoryAirships;
import dev.observatory.api.ObservatoryNavigation;
import dev.observatory.navigation.ApproachStore;
import dev.observatory.navigation.MarkerStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/** The shared per-save stores and immutable telemetry sources. */
final class SavedNavigation implements ObservatoryNavigation, AutoCloseable {
    private final UUID worldId;
    private final MarkerStore markers;
    private final ApproachStore approaches;
    private final Supplier<Optional<AirshipTelemetry.Snapshot>> telemetry;
    private final Function<UUID, Optional<AirshipTelemetry.Trajectory>> trajectories;

    SavedNavigation(Path world, MinecraftServer server) throws IOException {
        this(world, () -> ObservatoryAirships.latest(server), id -> ObservatoryAirships.trajectory(server, id));
    }

    SavedNavigation(Path world, Supplier<Optional<AirshipTelemetry.Snapshot>> telemetry,
            Function<UUID, Optional<AirshipTelemetry.Trajectory>> trajectories) throws IOException {
        worldId = MapAccess.identity(world);
        markers = new MarkerStore(world);
        approaches = new ApproachStore(world);
        this.telemetry = telemetry;
        this.trajectories = trajectories;
    }

    @Override
    public UUID worldId() { return worldId; }

    @Override
    public MapMarkers.Snapshot markerSnapshot(String dimension) {
        return markers.snapshot(dimension, telemetry.get().orElse(null), System.currentTimeMillis());
    }

    @Override
    public MapMarkers.Stored putMarker(String source, String id, MapMarkers.Draft marker) throws IOException {
        return markers.put(source, id, marker, System.currentTimeMillis());
    }

    @Override
    public boolean deleteMarker(String source, String id) throws IOException {
        return markers.delete(source, id, System.currentTimeMillis());
    }

    @Override
    public List<ApproachNavigation.Route> approaches(String dimension) { return approaches.list(dimension); }

    @Override
    public Optional<ApproachNavigation.Route> approach(String id) { return approaches.get(id); }

    @Override
    public ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, long expectedRevision) throws IOException {
        return approaches.put(id, name, dimension, gates, expectedRevision);
    }

    @Override
    public boolean deleteApproach(String id, long expectedRevision) throws IOException {
        return approaches.delete(id, expectedRevision);
    }

    @Override
    public Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees, AirshipTelemetry.Vector localOffset) {
        return approach(id).map(route -> ApproachNavigation.guide(route, gateIndex, airshipId,
                telemetry.get().orElse(null), bowOffsetDegrees, localOffset, System.currentTimeMillis()));
    }

    @Override
    public Optional<ApproachNavigation.Draft> draft(UUID airshipId, double bowOffsetDegrees) {
        return trajectories.apply(airshipId).flatMap(track -> {
            String name = telemetry.get().stream().flatMap(snapshot -> snapshot.airships().stream())
                    .filter(ship -> ship.id().equals(airshipId)).map(AirshipTelemetry.State::name)
                    .findFirst().orElse("Airship");
            return ApproachNavigation.draft(name, track, bowOffsetDegrees);
        });
    }

    @Override
    public void close() {
        try {
            approaches.close();
        } finally {
            markers.close();
        }
    }
}
