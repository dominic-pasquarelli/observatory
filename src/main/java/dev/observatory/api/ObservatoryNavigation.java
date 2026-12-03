package dev.observatory.api;

import dev.observatory.map.WorldMapService;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Navigation data for a running Observatory server, independent of its browser listener. Writes take an expected
 * revision: zero creates a record, and a positive revision updates that exact version. A stale revision, a reference
 * that does not resolve or would be left dangling, and a full save throw {@link IllegalStateException}. Invalid data
 * throws {@link IllegalArgumentException}.
 *
 * <p>Saved {@code manual} waypoints are fixes that SIDs, STARs and approach gates share. Reads resolve each fix's
 * current position. A waypoint that a procedure or approach uses cannot be deleted, made temporary or moved to another
 * dimension, and a move must leave every user buildable.
 */
public interface ObservatoryNavigation {
    static Optional<ObservatoryNavigation> forServer(MinecraftServer server) {
        return WorldMapService.navigation(server);
    }

    UUID worldId();

    MapMarkers.Snapshot markerSnapshot(String dimension);

    /** Use a stable integration-specific source. "manual" belongs to the map's editor and holds the fixes. */
    MapMarkers.Stored putMarker(String source, String id, MapMarkers.Draft marker) throws IOException;

    boolean deleteMarker(String source, String id) throws IOException;

    /** Approaches in a dimension, with fix gates at their fixes' current positions. */
    List<ApproachNavigation.Route> approaches(String dimension);

    Optional<ApproachNavigation.Route> approach(String id);

    /** Revision zero creates a new route. A positive revision updates that exact version. */
    default ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, long expectedRevision) throws IOException {
        return putApproach(id, name, dimension, gates, null, null, expectedRevision);
    }

    /** A non-null landing zone must exist in the approach's dimension. */
    default ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, String landingZoneId, long expectedRevision) throws IOException {
        return putApproach(id, name, dimension, gates, landingZoneId, null, expectedRevision);
    }

    /**
     * A non-null airfield must exist in the approach's dimension and list its landing zone. A gate with a
     * {@code fixId} takes its X and Z from that waypoint in the same dimension.
     */
    ApproachNavigation.Route putApproach(String id, String name, String dimension,
            List<ApproachNavigation.Gate> gates, String landingZoneId, String airfieldId, long expectedRevision)
            throws IOException;

    boolean deleteApproach(String id, long expectedRevision) throws IOException;

    List<ProcedureNavigation.Airfield> airfields(String dimension);

    Optional<ProcedureNavigation.Airfield> airfield(String id);

    /** Each landing zone must exist in the airfield's dimension and belong to no other airfield. */
    ProcedureNavigation.Airfield putAirfield(String id, ProcedureNavigation.AirfieldDefinition airfield,
            long expectedRevision) throws IOException;

    /** An airfield that a procedure or approach names cannot be deleted. */
    boolean deleteAirfield(String id, long expectedRevision) throws IOException;

    /**
     * Resolved SIDs and STARs in a dimension, ordered by name. {@code airfieldId} and {@code kind} ({@code sid} or
     * {@code star}) optionally narrow the list.
     */
    List<ProcedureNavigation.Procedure> procedures(String dimension, String airfieldId, String kind);

    /** A resolved procedure. One that a damaged save left without a fix or zone throws {@link IllegalStateException}. */
    Optional<ProcedureNavigation.Procedure> procedure(String id);

    /** Stores a procedure and returns it resolved. Its airfield, a SID's zone and its fixes must already exist. */
    ProcedureNavigation.Procedure putProcedure(String id, ProcedureNavigation.ProcedureDefinition procedure,
            long expectedRevision) throws IOException;

    boolean deleteProcedure(String id, long expectedRevision) throws IOException;

    /** A procedure's route points, leg parameters and densified reference path. */
    Optional<ProcedureNavigation.ProcedureGeometry> procedureGeometry(String id, double spacing);

    /** The dimension's saved waypoints, each with the SIDs, STARs and approaches that use it. */
    List<ProcedureNavigation.FixUsage> fixes(String dimension);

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

    /** A saved approach's leg parameters and densified reference path, with fix gates at their fixes. */
    Optional<ApproachNavigation.Geometry> geometry(String id, double spacing);

    Optional<ApproachNavigation.Draft> draft(UUID airshipId, double bowOffsetDegrees);
}
