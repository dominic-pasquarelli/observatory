package dev.observatory.api;

import dev.observatory.server.SubscriptionService;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/** Read-only integration for NeoForge mods on the logical server. */
public final class ObservatoryServer {
    private ObservatoryServer() {}

    /**
     * Reads the latest observation from an active Observatory subscription for this viewer.
     * It includes available terrain, world, and enclosure samples with their completion status.
     *
     * @param viewer the connected player whose inspection permissions and current dimension apply
     * @return empty if there is no fresh, authorized observation
     * @throws IllegalStateException if called off the owning server thread
     */
    public static Optional<Observation> latest(ServerPlayer viewer) {
        return SubscriptionService.latestObservation(viewer);
    }

    /**
     * Observes nearby loaded entities and points of interest on demand. The configured inspection
     * radius and mob cap apply. Requests may be rate-limited. This does not open a panel, create a
     * subscription or start any terrain, world or enclosure scans.
     *
     * @param viewer the connected player whose position, dimension and permissions apply
     * @param requestedRadius desired inspection radius in blocks
     * @param selectedMob UUID of a nearby mob to prioritize and inspect in detail, or null
     * @return the observation or a status explaining why it is unavailable
     * @throws IllegalStateException if called off the owning server thread
     */
    public static InspectResult inspectNearby(ServerPlayer viewer, int requestedRadius, UUID selectedMob) {
        return SubscriptionService.inspectNearby(viewer, requestedRadius, selectedMob);
    }

    /**
     * Queues a scan independent of the viewer's Observatory panel. Call on the owning server thread.
     * A queued request is identified by its returned UUID.
     */
    public static StartResult startScan(ServerPlayer viewer, ScanRequest request) {
        return SubscriptionService.startScan(viewer, request);
    }

    /**
     * Reads progress or a completed sample for a job owned by this viewer. Call on the owning server thread.
     * Unavailable, expired, and unauthorized handles return empty.
     */
    public static Optional<ScanJob> scanStatus(ServerPlayer viewer, UUID id) {
        return SubscriptionService.scanStatus(viewer, id);
    }

    /**
     * Cancels a queued or running job owned by this viewer. Call on the owning server thread.
     * Returns true if this call cancelled the job.
     */
    public static boolean cancelScan(ServerPlayer viewer, UUID id) {
        return SubscriptionService.cancelScan(viewer, id);
    }

    public enum StartStatus {
        QUEUED, DENIED, UNAVAILABLE, INVALID_REQUEST, RATE_LIMITED, BUSY
    }

    public record StartResult(StartStatus status, Optional<UUID> id) {
        public StartResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(id);
            if ((status == StartStatus.QUEUED) != id.isPresent()) {
                throw new IllegalArgumentException("Only a queued start has a job ID");
            }
        }
    }

    /** Result of an on-demand server query. */
    public enum InspectStatus {
        OK, DENIED, UNAVAILABLE, RATE_LIMITED
    }

    /** A successful query includes one immutable observation. */
    public record InspectResult(InspectStatus status, Optional<Observation> observation) {
        public InspectResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(observation);
            if ((status == InspectStatus.OK) != observation.isPresent()) {
                throw new IllegalArgumentException("An observation is required only for a successful inspection");
            }
        }
    }
}
