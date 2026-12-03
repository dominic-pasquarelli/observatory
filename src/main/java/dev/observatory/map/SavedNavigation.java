package dev.observatory.map;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.ObservatoryAirships;
import dev.observatory.api.ObservatoryNavigation;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.navigation.MarkerStore;
import dev.observatory.navigation.NavigationLibrary;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/**
 * The shared per-save stores and immutable telemetry sources. Saved {@code manual} waypoints are the fixes that the
 * library's procedures and approaches use, so every {@code manual} marker write runs through
 * {@link NavigationLibrary#changeFix}. Lock order: the library's reference lock, then the marker store. Other
 * sources' markers are never fixes and are written directly.
 */
final class SavedNavigation implements ObservatoryNavigation, AutoCloseable {
    private final UUID worldId;
    private final MarkerStore markers;
    private final NavigationLibrary library;
    private final Supplier<Optional<AirshipTelemetry.Snapshot>> telemetry;
    private final Function<UUID, Optional<AirshipTelemetry.Trajectory>> trajectories;

    SavedNavigation(Path world, MinecraftServer server) throws IOException {
        this(world, () -> ObservatoryAirships.latest(server), id -> ObservatoryAirships.trajectory(server, id));
    }

    SavedNavigation(Path world, Supplier<Optional<AirshipTelemetry.Snapshot>> telemetry,
            Function<UUID, Optional<AirshipTelemetry.Trajectory>> trajectories) throws IOException {
        worldId = MapAccess.identity(world);
        markers = new MarkerStore(world);
        library = new NavigationLibrary(world, markers);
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
        if (!MapMarkers.MANUAL_SOURCE.equals(source)) return markers.put(source, id, marker, System.currentTimeMillis());
        MapMarkers.requireIdentifier(id);
        var after = marker == null ? null : ProcedureNavigation.Fix.of(source, id, marker).orElse(null);
        return library.changeFix(id, after, () -> markers.put(source, id, marker, System.currentTimeMillis()));
    }

    @Override
    public boolean deleteMarker(String source, String id) throws IOException {
        if (!MapMarkers.MANUAL_SOURCE.equals(source)) return markers.delete(source, id, System.currentTimeMillis());
        MapMarkers.requireIdentifier(id);
        return library.changeFix(id, null, () -> markers.delete(source, id, System.currentTimeMillis()));
    }

    @Override
    public List<ApproachNavigation.Route> approaches(String dimension) { return library.approaches(dimension); }

    @Override
    public Optional<ApproachNavigation.Route> approach(String id) { return library.approach(id); }

    @Override
    public ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, String landingZoneId, String airfieldId, long expectedRevision)
            throws IOException {
        return library.putApproach(id, name, dimension, gates, landingZoneId, airfieldId, expectedRevision);
    }

    @Override
    public boolean deleteApproach(String id, long expectedRevision) throws IOException {
        return library.deleteApproach(id, expectedRevision);
    }

    @Override
    public List<ApproachNavigation.LandingZone> zones(String dimension) { return library.zones(dimension); }

    @Override
    public Optional<ApproachNavigation.LandingZone> zone(String id) { return library.zone(id); }

    @Override
    public ApproachNavigation.LandingZone putZone(String id, ApproachNavigation.LandingZoneDefinition zone,
            long expectedRevision) throws IOException {
        return library.putZone(id, zone, expectedRevision);
    }

    @Override
    public boolean deleteZone(String id, long expectedRevision) throws IOException {
        return library.deleteZone(id, expectedRevision);
    }

    @Override
    public List<ApproachNavigation.Obstruction> obstructions(String dimension) { return library.obstructions(dimension); }

    @Override
    public Optional<ApproachNavigation.Obstruction> obstruction(String id) { return library.obstruction(id); }

    @Override
    public ApproachNavigation.Obstruction putObstruction(String id,
            ApproachNavigation.ObstructionDefinition obstruction, long expectedRevision) throws IOException {
        return library.putObstruction(id, obstruction, expectedRevision);
    }

    @Override
    public boolean deleteObstruction(String id, long expectedRevision) throws IOException {
        return library.deleteObstruction(id, expectedRevision);
    }

    @Override
    public List<ProcedureNavigation.Airfield> airfields(String dimension) { return library.airfields(dimension); }

    @Override
    public Optional<ProcedureNavigation.Airfield> airfield(String id) { return library.airfield(id); }

    @Override
    public ProcedureNavigation.Airfield putAirfield(String id, ProcedureNavigation.AirfieldDefinition airfield,
            long expectedRevision) throws IOException {
        return library.putAirfield(id, airfield, expectedRevision);
    }

    @Override
    public boolean deleteAirfield(String id, long expectedRevision) throws IOException {
        return library.deleteAirfield(id, expectedRevision);
    }

    @Override
    public List<ProcedureNavigation.Procedure> procedures(String dimension, String airfieldId, String kind) {
        return library.procedures(dimension, airfieldId, kind);
    }

    @Override
    public Optional<ProcedureNavigation.Procedure> procedure(String id) { return library.procedure(id); }

    @Override
    public ProcedureNavigation.Procedure putProcedure(String id, ProcedureNavigation.ProcedureDefinition procedure,
            long expectedRevision) throws IOException {
        return library.putProcedure(id, procedure, expectedRevision);
    }

    @Override
    public boolean deleteProcedure(String id, long expectedRevision) throws IOException {
        return library.deleteProcedure(id, expectedRevision);
    }

    @Override
    public Optional<ProcedureNavigation.ProcedureGeometry> procedureGeometry(String id, double spacing) {
        return library.procedureGeometry(id, spacing);
    }

    @Override
    public List<ProcedureNavigation.FixUsage> fixes(String dimension) { return library.fixes(dimension); }

    @Override
    public Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees, AirshipTelemetry.Vector localOffset, double lookaheadSeconds) {
        return approach(id).map(route -> {
            // Writes keep this reference valid. A hand-edited save that breaks it omits the zone from guidance.
            var zone = route.landingZoneId() == null ? null : library.zone(route.landingZoneId())
                    .filter(candidate -> candidate.dimension().equals(route.dimension())).orElse(null);
            return ApproachNavigation.guide(route, gateIndex, airshipId, telemetry.get().orElse(null), bowOffsetDegrees,
                    localOffset, zone, library.obstructions(route.dimension()), lookaheadSeconds,
                    System.currentTimeMillis());
        });
    }

    @Override
    public ApproachNavigation.Hazards hazards(UUID airshipId, double lookaheadSeconds,
            AirshipTelemetry.Vector localOffset) {
        return ApproachNavigation.hazards(airshipId, telemetry.get().orElse(null), library.obstructions(null),
                lookaheadSeconds, localOffset, System.currentTimeMillis());
    }

    @Override
    public Optional<ApproachNavigation.Geometry> geometry(String id, double spacing) {
        return approach(id).map(route -> ApproachNavigation.geometry(route, spacing));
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
            library.close();
        } finally {
            markers.close();
        }
    }
}
