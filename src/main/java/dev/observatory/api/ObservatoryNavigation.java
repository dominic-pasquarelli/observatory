package dev.observatory.api;

import dev.observatory.map.WorldMapService;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/** Navigation data for a running Observatory server, independent of its browser listener. */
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
    ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, long expectedRevision) throws IOException;

    boolean deleteApproach(String id, long expectedRevision) throws IOException;

    default Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees) {
        return guide(id, gateIndex, airshipId, bowOffsetDegrees, null);
    }

    Optional<ApproachNavigation.Guidance> guide(String id, int gateIndex, UUID airshipId,
            double bowOffsetDegrees, AirshipTelemetry.Vector localOffset);

    Optional<ApproachNavigation.Draft> draft(UUID airshipId, double bowOffsetDegrees);
}
