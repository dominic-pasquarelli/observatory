package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.ObservatoryConfig;
import dev.observatory.api.Observation;
import dev.observatory.api.ObservatoryServer;
import dev.observatory.api.ObservatoryServer.InspectStatus;
import dev.observatory.api.ObservatoryServer.StartStatus;
import dev.observatory.api.ScanJob;
import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

/** Exercises the public API on the owning thread with an actual connected player. */
@EventBusSubscriber(modid = Observatory.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class ServerApiSmoke {
    private static final String PLAYER = System.getProperty("observatory.serverApiSmoke", "");
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerApiSmoke.class);
    private static final ScanRequest.World BLOCK_LIGHT = new ScanRequest.World(WorldLayer.BLOCK_LIGHT, 24, 0, null);
    private static Stage stage = Stage.INITIAL_DENIAL;
    private static int directQueryTick;
    private static UUID headlessJob;
    private static UUID completedWorld;
    private static UUID horseId;
    private static BlockPoint fence;
    private static int panelRequestId;
    private static int cancelledTick;
    private static int cancelledSlices;

    private ServerApiSmoke() {}

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (PLAYER.isEmpty() || stage == Stage.COMPLETE) return;
        ServerPlayer viewer = event.getServer().getPlayerList().getPlayerByName(PLAYER);
        if (viewer == null) return;

        switch (stage) {
            case INITIAL_DENIAL -> {
                verifyDenied(viewer);
                stage = Stage.DIRECT_QUERY;
                LOGGER.info("Observatory smoke SERVER_API_DENIED");
            }
            case DIRECT_QUERY -> {
                if (!viewer.hasPermissions(2)) return;
                MobView horse = verifyDirectQuery(viewer);
                verifyInvalidWorldRequest(viewer, new ScanRequest.World(WorldLayer.NONE, 24, 0, null));
                verifyInvalidWorldRequest(viewer, new ScanRequest.World(WorldLayer.BLOCK_LIGHT, 24,
                        InspectionLimits.MAX_WORLD_OFFSET + 1, null));
                horseId = horse.id();
                fence = preparePen(viewer, horse);
                directQueryTick = event.getServer().getTickCount();
                headlessJob = startWhenReady(viewer, BLOCK_LIGHT).orElseThrow();
                var queued = ObservatoryServer.scanStatus(viewer, headlessJob).orElseThrow();
                require(queued.status() == ScanJob.Status.QUEUED && queued.workSlices() == 0
                                && queued.result().isEmpty(),
                        "A newly queued job must not perform work on the calling stack");
                var duplicate = ObservatoryServer.startScan(viewer, BLOCK_LIGHT);
                require(duplicate.status() == StartStatus.BUSY || duplicate.status() == StartStatus.RATE_LIMITED,
                        "One player must not enqueue two active scans");
                stage = Stage.HEADLESS_WORLD;
            }
            case HEADLESS_WORLD -> {
                var finished = completedScan(viewer);
                if (finished.isEmpty()) return;
                require(finished.get() instanceof ScanResult.World result
                                && result.sample().layer() == WorldLayer.BLOCK_LIGHT && result.sample().complete()
                                && !result.sample().tiles().isEmpty(),
                        "A headless World job should finish with the requested cells");
                completedWorld = headlessJob;
                var next = startWhenReady(viewer, new ScanRequest.Terrain(horseId, 12, true));
                if (next.isEmpty()) return;
                headlessJob = next.get();
                stage = Stage.HEADLESS_TERRAIN;
                LOGGER.info("Observatory smoke SERVER_SCAN_WORLD");
            }
            case HEADLESS_TERRAIN -> {
                var finished = completedScan(viewer);
                if (finished.isEmpty()) return;
                require(finished.get() instanceof ScanResult.Terrain result
                                && result.sample().mob().equals(horseId) && result.sample().complete()
                                && result.sample().mode().equals("open_gates") && !result.sample().tiles().isEmpty(),
                        "A headless terrain job should keep the requested mob and open-gate preview");
                var next = startWhenReady(viewer, new ScanRequest.Enclosure(fence, 12, ScanRequest.Face.SOUTH));
                if (next.isEmpty()) return;
                headlessJob = next.get();
                stage = Stage.HEADLESS_ENCLOSURE;
                LOGGER.info("Observatory smoke SERVER_SCAN_TERRAIN");
            }
            case HEADLESS_ENCLOSURE -> {
                var finished = completedScan(viewer);
                if (finished.isEmpty()) return;
                require(finished.get() instanceof ScanResult.Enclosure result
                                && result.sample().status() == EnclosureStatus.CLOSED
                                && result.sample().animals().stream().anyMatch(animal -> animal.id().equals(horseId)),
                        "A headless enclosure job should find the closed fixture pen and its horse");
                var next = startWhenReady(viewer, BLOCK_LIGHT);
                if (next.isEmpty()) return;
                headlessJob = next.get();
                require(ObservatoryServer.cancelScan(viewer, headlessJob), "A queued job should be cancellable");
                var cancelled = ObservatoryServer.scanStatus(viewer, headlessJob).orElseThrow();
                require(cancelled.status() == ScanJob.Status.CANCELLED && cancelled.workSlices() == 0
                                && cancelled.result().isEmpty() && !ObservatoryServer.cancelScan(viewer, headlessJob),
                        "Cancellation should stop a queued job and keep the terminal state readable");
                LOGGER.info("Observatory smoke SERVER_SCAN_ENCLOSURE_AND_CANCEL");
                stage = Stage.START_RUNNING_CANCELLATION;
            }
            case START_RUNNING_CANCELLATION -> {
                // Time slicing can finish this small scan in one visit; cap visits so it is observably running.
                ScanFactory.stepsPerVisit = 16;
                var next = startWhenReady(viewer, BLOCK_LIGHT);
                if (next.isEmpty()) return;
                headlessJob = next.get();
                stage = Stage.CANCEL_RUNNING;
            }
            case CANCEL_RUNNING -> {
                var job = ObservatoryServer.scanStatus(viewer, headlessJob).orElseThrow();
                if (job.status() == ScanJob.Status.QUEUED) return;
                ScanFactory.stepsPerVisit = Integer.MAX_VALUE;
                require(job.status() == ScanJob.Status.RUNNING && job.workSlices() > 0 && job.result().isEmpty(),
                        "The running cancellation fixture should advance at least one slice; it was "
                                + job.status() + " after " + job.workSlices() + " slices");
                cancelledSlices = job.workSlices();
                cancelledTick = event.getServer().getTickCount();
                require(ObservatoryServer.cancelScan(viewer, headlessJob), "A running job should be cancellable");
                stage = Stage.VERIFY_RUNNING_CANCELLATION;
            }
            case VERIFY_RUNNING_CANCELLATION -> {
                if (event.getServer().getTickCount() <= cancelledTick) return;
                var job = ObservatoryServer.scanStatus(viewer, headlessJob).orElseThrow();
                require(job.status() == ScanJob.Status.CANCELLED && job.workSlices() == cancelledSlices
                                && job.result().isEmpty(),
                        "A cancelled running job should acquire no new work or result on a later tick");
                LOGGER.info("Observatory smoke SERVER_SCAN_RUNNING_CANCEL");
                stage = Stage.RESTORE_DENIAL;
                LOGGER.info("Observatory smoke SERVER_API_DIRECT");
            }
            case RESTORE_DENIAL -> {
                if (viewer.hasPermissions(2)) return;
                verifyDenied(viewer);
                require(ObservatoryServer.scanStatus(viewer, completedWorld).isEmpty()
                                && !ObservatoryServer.cancelScan(viewer, headlessJob),
                        "Denial must hide old handles and reject cancellation");
                stage = Stage.WORLD_SCAN;
                LOGGER.info("Observatory smoke SERVER_API_RESTORED_DENIAL");
            }
            case WORLD_SCAN -> {
                // The separate SDK example runs after this marker and uses the same viewer cooldown.
                if (event.getServer().getTickCount() - directQueryTick <= ObservatoryConfig.refreshTicks.get()) return;
                var latest = ObservatoryServer.latest(viewer);
                if (latest.isEmpty()) return;
                var snapshot = latest.get().snapshot();
                var world = snapshot.world();
                if (world == null || world.layer() != WorldLayer.HOSTILE_SPAWN || !world.complete()
                        || world.tiles().isEmpty()) return;
                require(latest.get().source() == Observation.Source.AUTHORITATIVE,
                        "A cached scan must carry authoritative provenance");
                panelRequestId = world.requestId();
                stage = Stage.REVOCATION;
                LOGGER.info("Observatory smoke SERVER_API_CACHED_SCAN");
            }
            case REVOCATION -> {
                if (viewer.hasPermissions(2)) {
                    var latest = ObservatoryServer.latest(viewer).orElseThrow().snapshot().world();
                    require(latest != null && latest.layer() == WorldLayer.HOSTILE_SPAWN
                                    && latest.requestId() == panelRequestId,
                            "The separate example's block-light scan must leave the panel's scan intact");
                    return;
                }
                verifyDenied(viewer);
                stage = Stage.COMPLETE;
                LOGGER.info("Observatory smoke SERVER_API_REVOKED");
            }
            default -> { }
        }
    }

    private static void verifyDenied(ServerPlayer viewer) {
        require(ObservatoryServer.latest(viewer).isEmpty(), "A denied viewer should have no cached observation");
        var result = ObservatoryServer.inspectNearby(viewer, 16, null);
        require(result.status() == InspectStatus.DENIED && result.observation().isEmpty(),
                "A non-operator should not be able to request a direct observation");
        var scan = ObservatoryServer.startScan(viewer, BLOCK_LIGHT);
        require(scan.status() == StartStatus.DENIED && scan.id().isEmpty(),
                "A non-operator should not be able to enqueue an Observatory scan");
    }

    private static MobView verifyDirectQuery(ServerPlayer viewer) {
        require(ObservatoryServer.latest(viewer).isEmpty(), "A viewer without a subscription should have no cached result");
        var result = ObservatoryServer.inspectNearby(viewer, Integer.MAX_VALUE, null);
        require(result.status() == InspectStatus.OK, "An authorized viewer should be able to request a direct observation");
        var observation = result.observation().orElseThrow();
        var snapshot = observation.snapshot();
        require(observation.source() == Observation.Source.AUTHORITATIVE && observation.ageMillis() == 0
                        && snapshot.dimension().equals(viewer.level().dimension().location().toString()),
                "A direct observation should provide authoritative data for the viewer's current dimension");
        MobView horse = snapshot.mobs().stream().filter(mob -> "NetworkStable".equals(mob.name()) && mob.horse() != null)
                .findFirst().orElseThrow();
        require(snapshot.scan() == null && snapshot.world() == null && snapshot.enclosure() == null,
                "A direct query should include nearby details and should leave scan work alone");
        require(ObservatoryServer.latest(viewer).isEmpty(),
                "A direct query should not populate the player's subscription cache");
        require(ObservatoryServer.inspectNearby(viewer, 32, null).status() == InspectStatus.RATE_LIMITED,
                "Only one direct query should be allowed in a single tick");
        return horse;
    }

    private static Optional<UUID> startWhenReady(ServerPlayer viewer, ScanRequest request) {
        var started = ObservatoryServer.startScan(viewer, request);
        require(started.status() == StartStatus.QUEUED || started.status() == StartStatus.RATE_LIMITED,
                "Headless scan request was rejected with " + started.status());
        return started.id();
    }

    private static void verifyInvalidWorldRequest(ServerPlayer viewer, ScanRequest.World request) {
        var result = ObservatoryServer.startScan(viewer, request);
        require(result.status() == StartStatus.INVALID_REQUEST && result.id().isEmpty(),
                "Invalid World requests must be rejected before they acquire a job ID");
    }

    private static Optional<ScanResult> completedScan(ServerPlayer viewer) {
        require(ObservatoryServer.latest(viewer).isEmpty(), "Headless jobs must not open a UI subscription");
        var job = ObservatoryServer.scanStatus(viewer, headlessJob).orElseThrow();
        require(job.dimension().equals(viewer.level().dimension().location().toString()),
                "The scan should retain its requested dimension");
        if (job.status() == ScanJob.Status.QUEUED || job.status() == ScanJob.Status.RUNNING) return Optional.empty();
        require(job.status() == ScanJob.Status.COMPLETED, "Headless scan ended as " + job.status() + " " + job.message());
        require(job.result().isPresent(), "A completed job should retain its result");
        return job.result();
    }

    private static BlockPoint preparePen(ServerPlayer viewer, MobView horse) {
        var position = horse.position();
        var center = BlockPos.containing(position.x(), position.y(), position.z());
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                if (Math.abs(x) == 2 || Math.abs(z) == 2) {
                    viewer.serverLevel().setBlockAndUpdate(center.offset(x, 0, z), Blocks.OAK_FENCE.defaultBlockState());
                }
            }
        }
        var anchor = center.north(2);
        return new BlockPoint(anchor.getX(), anchor.getY(), anchor.getZ());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private enum Stage {
        INITIAL_DENIAL, DIRECT_QUERY, HEADLESS_WORLD, HEADLESS_TERRAIN, HEADLESS_ENCLOSURE,
        START_RUNNING_CANCELLATION, CANCEL_RUNNING, VERIFY_RUNNING_CANCELLATION, RESTORE_DENIAL,
        WORLD_SCAN, REVOCATION, COMPLETE
    }
}
