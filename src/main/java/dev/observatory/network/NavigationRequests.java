package dev.observatory.network;

import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ObservatoryNavigation;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Obstruction;
import dev.observatory.network.NavigationSnapshotPayload.Pin;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import dev.observatory.network.NavigationSnapshotPayload.RouteChoice;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import dev.observatory.network.NavigationSnapshotPayload.Zone;
import dev.observatory.server.SubscriptionService;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.ToDoubleFunction;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Selects chart data on the owning server thread without inspecting or loading chunks. */
final class NavigationRequests {
    private static final int MINIMUM_REQUEST_TICKS = 10;
    private static final Map<ServerPlayer, Integer> LAST_REQUEST = new WeakHashMap<>();

    private NavigationRequests() {}

    static void handle(NavigationQueryPayload request, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)
                || !context.listener().hasChannel(NavigationSnapshotPayload.TYPE)) return;
        var server = player.getServer();
        if (server == null || !allowRequest(player, server.getTickCount())) return;
        String dimension = player.level().dimension().location().toString();
        if (!SubscriptionService.canInspect(player)) {
            context.reply(NavigationSnapshotPayload.empty(request.requestId(), dimension, Status.DENIED));
            return;
        }
        var available = ObservatoryNavigation.forServer(server);
        if (available.isEmpty()) {
            context.reply(NavigationSnapshotPayload.empty(request.requestId(), dimension, Status.UNAVAILABLE));
            return;
        }
        var navigation = available.orElseThrow();
        var markers = navigation.markerSnapshot(dimension).markers();
        double x = player.getX(), z = player.getZ();
        var pins = closest(markers.stream()
                .filter(marker -> Math.abs(marker.x()) <= 30_000_000 && Math.abs(marker.z()) <= 30_000_000
                        && Math.abs(marker.y()) <= 30_000_000).toList(),
                marker -> Math.hypot(marker.x() - x, marker.z() - z), NavigationSnapshotPayload.MAX_PINS)
                .stream().map(marker -> new Pin(marker.source(), marker.id(), marker.label(), marker.category(),
                        new Point(marker.x(), marker.y(), marker.z())))
                .toList();
        var routes = navigation.approaches(dimension);
        var choices = routes.stream().map(route -> new RouteChoice(route.id(), route.name())).toList();
        Route selected = routes.stream().filter(route -> route.id().equals(request.approachId())).findFirst()
                .map(route -> new Route(route.id(), route.revision(), route.gates().stream()
                        .map(gate -> new Gate(gate.name(), new Point(gate.x(), gate.y(), gate.z()), gate.headingDegrees(),
                                gate.leg()))
                        .toList(), route.landingZoneId()))
                .orElse(null);
        var savedZones = navigation.zones(dimension);
        var zones = closest(savedZones, zone -> Math.max(0, Math.hypot(zone.x() - x, zone.z() - z) - zone.radius()),
                NavigationSnapshotPayload.MAX_ZONES).stream()
                .map(zone -> new Zone(zone.id(), zone.name(), zone.category(), new Point(zone.x(), zone.y(), zone.z()),
                        zone.radius(), zone.headingDegrees()))
                .toList();
        var savedObstructions = navigation.obstructions(dimension);
        var obstructions = closest(savedObstructions, obstruction -> footprintDistance(obstruction.shape(), x, z),
                NavigationSnapshotPayload.MAX_OBSTRUCTIONS).stream()
                .map(obstruction -> new Obstruction(obstruction.id(), obstruction.name(), obstruction.buffer(),
                        obstruction.shape()))
                .toList();
        context.reply(new NavigationSnapshotPayload(request.requestId(), dimension, Status.READY,
                markers.size() > pins.size(), pins, choices, selected, savedZones.size() > zones.size(), zones,
                savedObstructions.size() > obstructions.size(), obstructions));
    }

    private static <T> List<T> closest(List<T> values, ToDoubleFunction<T> distance, int limit) {
        return values.stream().sorted(Comparator.comparingDouble(distance)).limit(limit).toList();
    }

    /** Horizontal distance from a point to an obstruction's footprint, zero inside it. */
    private static double footprintDistance(ApproachNavigation.Shape shape, double x, double z) {
        return switch (shape) {
            case ApproachNavigation.Cylinder cylinder ->
                    Math.max(0, Math.hypot(cylinder.x() - x, cylinder.z() - z) - cylinder.radius());
            case ApproachNavigation.Box box -> Math.hypot(Math.max(0, Math.max(box.minX() - x, x - box.maxX())),
                    Math.max(0, Math.max(box.minZ() - z, z - box.maxZ())));
        };
    }

    private static synchronized boolean allowRequest(ServerPlayer player, int tick) {
        Integer previous = LAST_REQUEST.get(player);
        if (previous != null && tick - previous < MINIMUM_REQUEST_TICKS) return false;
        LAST_REQUEST.put(player, tick);
        return true;
    }
}
