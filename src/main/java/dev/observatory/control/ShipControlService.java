package dev.observatory.control;

import dev.observatory.api.ObservatoryAirships;
import dev.observatory.api.ObservatoryNavigation;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.server.ServerStartingEvent;

/** Owns one control relay per logical server, independently of the browser map listener. */
public final class ShipControlService {
    private static final Map<MinecraftServer, ShipControlRelay> RELAYS = new ConcurrentHashMap<>();

    private ShipControlService() {}

    /** Runs before the map listener can start, so the listener and Java controllers share one relay. */
    public static void onStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        RELAYS.put(server, new ShipControlRelay(NavigationReferences.of(
                () -> ObservatoryNavigation.forServer(server), () -> ObservatoryAirships.latest(server))));
    }

    public static Optional<ShipControlRelay> relay(MinecraftServer server) {
        return Optional.ofNullable(RELAYS.get(server));
    }

    /** The map listener stopped. Manifests, queues and history end with it. */
    public static void clear(MinecraftServer server) {
        var relay = RELAYS.get(server);
        if (relay != null) relay.clear();
    }

    public static void stop(MinecraftServer server) {
        var relay = RELAYS.remove(server);
        if (relay != null) relay.clear();
    }
}
