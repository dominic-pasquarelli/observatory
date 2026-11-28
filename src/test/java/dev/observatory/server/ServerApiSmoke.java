package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.ObservatoryConfig;
import dev.observatory.api.Observation;
import dev.observatory.api.ObservatoryServer;
import dev.observatory.api.ObservatoryServer.InspectStatus;
import dev.observatory.model.InspectionData.WorldLayer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Exercises the public API on the owning thread with an actual connected player. */
@EventBusSubscriber(modid = Observatory.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class ServerApiSmoke {
    private static final String PLAYER = System.getProperty("observatory.serverApiSmoke", "");
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerApiSmoke.class);
    private static Stage stage = Stage.INITIAL_DENIAL;
    private static int directQueryTick;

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
                verifyDirectQuery(viewer);
                directQueryTick = event.getServer().getTickCount();
                stage = Stage.RESTORE_DENIAL;
                LOGGER.info("Observatory smoke SERVER_API_DIRECT");
            }
            case RESTORE_DENIAL -> {
                if (viewer.hasPermissions(2)) return;
                verifyDenied(viewer);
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
                stage = Stage.REVOCATION;
                LOGGER.info("Observatory smoke SERVER_API_CACHED_SCAN");
            }
            case REVOCATION -> {
                if (viewer.hasPermissions(2)) return;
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
    }

    private static void verifyDirectQuery(ServerPlayer viewer) {
        require(ObservatoryServer.latest(viewer).isEmpty(), "A viewer without a subscription should have no cached result");
        var result = ObservatoryServer.inspectNearby(viewer, Integer.MAX_VALUE, null);
        require(result.status() == InspectStatus.OK, "An authorized viewer should be able to request a direct observation");
        var observation = result.observation().orElseThrow();
        var snapshot = observation.snapshot();
        require(observation.source() == Observation.Source.AUTHORITATIVE && observation.ageMillis() == 0
                        && snapshot.dimension().equals(viewer.level().dimension().location().toString()),
                "A direct observation should provide authoritative data for the viewer's current dimension");
        require(snapshot.mobs().stream().anyMatch(mob -> "NetworkStable".equals(mob.name()) && mob.horse() != null)
                        && snapshot.scan() == null && snapshot.world() == null && snapshot.enclosure() == null,
                "A direct query should include nearby details and should leave scan work alone");
        require(ObservatoryServer.latest(viewer).isEmpty(),
                "A direct query should not populate the player's subscription cache");
        require(ObservatoryServer.inspectNearby(viewer, 32, null).status() == InspectStatus.RATE_LIMITED,
                "Only one direct query should be allowed in a single tick");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private enum Stage { INITIAL_DENIAL, DIRECT_QUERY, RESTORE_DENIAL, WORLD_SCAN, REVOCATION, COMPLETE }
}
