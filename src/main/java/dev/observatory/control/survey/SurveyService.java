package dev.observatory.control.survey;

import dev.observatory.api.ObservatoryAirships;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.control.ShipControlService;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.server.ServerStartingEvent;

/**
 * Owns one {@link SurveyManager} per logical server and advances it twice a second on the server thread. The browser
 * map registers a {@link MapLink} while it runs, so surveys can see which chunks have saved terrain detail without
 * this package depending on the map.
 */
public final class SurveyService {
    /** Server ticks between survey updates. */
    static final int INTERVAL_TICKS = 10;
    private static final Map<MinecraftServer, SurveyManager> MANAGERS = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, MapLink> MAPS = new ConcurrentHashMap<>();

    /** What the running browser map tells surveys. */
    public interface MapLink {
        SurveyManager.ChunkCoverage coverage();

        /** How many chunks around this player terrain detail is captured. */
        int captureChunks(ServerPlayer player);
    }

    private SurveyService() {}

    /** Runs after {@link ShipControlService#onStarting}, which creates the relay surveys send through. */
    public static void onStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        ShipControlService.relay(server).ifPresent(relay -> MANAGERS.put(server, new SurveyManager(relay,
                new SurveyManager.Sources() {
                    @Override public Optional<AirshipTelemetry.Snapshot> telemetry() { return ObservatoryAirships.latest(server); }

                    @Override public SurveyManager.ChunkCoverage coverage() {
                        var map = MAPS.get(server);
                        return map == null ? null : map.coverage();
                    }
                }, System::currentTimeMillis)));
    }

    public static Optional<SurveyManager> surveys(MinecraftServer server) {
        return Optional.ofNullable(MANAGERS.get(server));
    }

    /** The browser map started or stopped capturing terrain. */
    public static void link(MinecraftServer server, MapLink map) {
        if (map == null) MAPS.remove(server);
        else MAPS.put(server, map);
    }

    public static void tick(MinecraftServer server) {
        var manager = MANAGERS.get(server);
        if (manager == null || server.getTickCount() % INTERVAL_TICKS != 0) return;
        var map = MAPS.get(server);
        var players = new ArrayList<SurveyManager.PlayerView>();
        for (ServerLevel level : server.getAllLevels()) {
            String dimension = level.dimension().location().toString();
            for (ServerPlayer player : level.players()) {
                if (player.isSpectator()) continue;
                int capture = map == null ? SurveyManager.DEFAULT_CAPTURE_CHUNKS : map.captureChunks(player);
                players.add(new SurveyManager.PlayerView(dimension, player.getX(), player.getY(), player.getZ(), capture));
            }
        }
        manager.tick(players);
    }

    public static void stop(MinecraftServer server) {
        MAPS.remove(server);
        var manager = MANAGERS.remove(server);
        if (manager != null) manager.clear();
    }
}
