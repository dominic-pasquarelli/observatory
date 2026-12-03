package dev.observatory.api;

import dev.observatory.map.WorldMapService;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Navigation data for a running Observatory server, independent of its browser listener. Writes take an expected
 * revision: zero creates a record, and a positive revision updates that exact version. A stale revision, a landing
 * zone reference that does not resolve, and a full save throw {@link IllegalStateException}. Invalid data throws
 * {@link IllegalArgumentException}.
 */
public interface ObservatoryNavigation {
    static Optional<ObservatoryNavigation> forServer(MinecraftServer server) {
        return WorldMapService.navigation(server);
    }

    UUID worldId();

    MapMarkers.Snapshot markerSnapshot(String dimension);

    /** Use a stable integration-specific source. "manual" belongs to the map's editor. */
    MapMarkers.Stored putMarker(String source, String id, MapMarkers.Draft marker) throws IOException;

    boolean deleteMarker(String source, String id) throws IOException;

    List<ApproachNavigation.Route> approaches(String dimension);

    Optional<ApproachNavigation.Route> approach(String id);

    /** Revision zero creates a new route. A positive revision updates that exact version. */
    default ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, long expectedRevision) throws IOException {
        return putApproach(id, name, dimension, gates, null, expectedRevision);
    }

    /** A non-null landing zone must exist in the approach's dimension. */
    ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, String landingZoneId, long expectedRevision) throws IOException;

    boolean deleteApproach(String id, long expectedRevision) throws IOException;

    List<ApproachNavigation.LandingZone> zones(String dimension);

    Optional<ApproachNavigation.LandingZone> zone(String id);

    ApproachNavigation.LandingZone putZone(String id, ApproachNavigation.LandingZoneDefinition zone,
            long expectedRevision) throws IOException;

    /** A zone that an approach names cannot be deleted. */
    boolean deleteZone(String id, long expectedRevision) throws IOException;

    List<ApproachNavigation.Obstruction> obstructions(String dimension);

    Optional<ApproachNavigation.Obstruction> obstruction(String id);

    ApproachNavigation.Obstruction putObstruction(String id, ApproachNavigation.ObstructionDefinition obstruction,
            long expectedRevision) throws IOException;

    boolean deleteObstruction(String id, long expectedRevision) throws IOException;

    default Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees) {
        return guide(id, gateIndex, airshipId, bowOffsetDegrees, null);
    }

    default Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees, AirshipTelemetry.Vector localOffset) {
        return guide(id, gateIndex, airshipId, bowOffsetDegrees, localOffset, ApproachNavigation.DEFAULT_LOOKAHEAD_SECONDS);
    }

    /** Guidance against a saved approach, its landing zone and the obstructions in its dimension. */
    Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees, AirshipTelemetry.Vector localOffset, double lookaheadSeconds);

    /** Predicted obstruction conflicts for a craft in its current dimension, without an approach. */
    ApproachNavigation.Hazards hazards(UUID airshipId, double lookaheadSeconds, AirshipTelemetry.Vector localOffset);

    /** A saved approach's leg parameters and densified reference path. */
    Optional<ApproachNavigation.Geometry> geometry(String id, double spacing);

    Optional<ApproachNavigation.Draft> draft(UUID airshipId, double bowOffsetDegrees);
}
