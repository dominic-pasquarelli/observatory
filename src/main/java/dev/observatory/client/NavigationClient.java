package dev.observatory.client;

import dev.observatory.api.ApproachNavigation.LegGeometry;
import dev.observatory.network.NavigationQueryPayload;
import dev.observatory.network.NavigationSnapshotPayload;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.neoforged.neoforge.network.PacketDistributor;

/** Local chart selection and a short lease on a connected save's published pins. */
public final class NavigationClient {
    private static final int REFRESH_TICKS = 40;
    private static final int SELECTION_RETRY_TICKS = 10;
    private static final long LEASE_MILLIS = 8000;
    private static NavigationSnapshotPayload snapshot;
    private static long receivedAt;
    private static int requestId;
    private static int refreshIn;
    private static int gateIndex;
    private static String dimension = "";
    private static String approachId = "";
    private static Display display = Display.OFF;
    private static BiConsumer<NavigationSnapshotPayload, Integer> minimap;
    private static Route legsRoute;
    private static List<LegGeometry> legs = List.of();

    enum Display { OFF, OBSERVATORY, JOURNEYMAP }

    private NavigationClient() {}

    public static void registerMinimap(BiConsumer<NavigationSnapshotPayload, Integer> update) {
        minimap = update;
    }

    static void removeMinimap(BiConsumer<NavigationSnapshotPayload, Integer> update) {
        if (minimap == update) minimap = null;
        if (display == Display.JOURNEYMAP && minimap == null) display = Display.OBSERVATORY;
    }

    static List<Display> availableDisplays() {
        return hasMinimap() ? List.of(Display.values()) : List.of(Display.OFF, Display.OBSERVATORY);
    }

    static boolean hasMinimap() { return minimap != null; }
    static Display display() { return display; }
    static String approachId() { return approachId; }
    static int gateIndex() { return gateIndex; }

    static boolean connected() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(NavigationQueryPayload.TYPE)
                && connection.hasChannel(NavigationSnapshotPayload.TYPE);
    }

    static void open() {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.screen instanceof NavigationScreen) return;
        refreshIn = 0;
        game.setScreen(new NavigationScreen(game.screen instanceof ChatScreen ? null : game.screen));
    }

    static void setDisplay(Display value) {
        display = value == Display.JOURNEYMAP && minimap == null ? Display.OBSERVATORY : value;
        refreshIn = 0;
        updateMinimap();
    }

    static void select(String id) {
        if (approachId.equals(id)) return;
        approachId = id;
        gateIndex = 0;
        nextRequest();
        updateMinimap();
    }

    static void changeGate(int delta) {
        Route route = currentRoute();
        if (route == null) return;
        gateIndex = Math.clamp(gateIndex + delta, 0, route.gates().size() - 1);
        updateMinimap();
    }

    static NavigationSnapshotPayload current() {
        if (snapshot == null || Util.getMillis() - receivedAt > LEASE_MILLIS) return null;
        var game = Minecraft.getInstance();
        return game.level != null && snapshot.dimension().equals(game.level.dimension().location().toString())
                ? snapshot : null;
    }

    static Route currentRoute() {
        var current = current();
        if (current == null || current.status() != Status.READY || current.route() == null
                || !current.route().id().equals(approachId)) return null;
        return current.route();
    }

    /** The selected route's legs, rebuilt only when a new route arrives. */
    static List<LegGeometry> currentLegs() {
        Route route = currentRoute();
        if (route == null) return List.of();
        if (route != legsRoute) {
            legs = ChartShapes.legs(route);
            legsRoute = route;
        }
        return legs;
    }

    static Gate activeGate() {
        Route route = currentRoute();
        return route == null ? null : route.gates().get(gateIndex);
    }

    static void accept(NavigationSnapshotPayload incoming) {
        if (incoming.requestId() != requestId || !dimension.equals(incoming.dimension())) return;
        Route previous = snapshot == null ? null : snapshot.route();
        snapshot = incoming;
        receivedAt = Util.getMillis();
        Route route = currentRoute();
        if (route == null || previous == null || !previous.id().equals(route.id())
                || previous.revision() != route.revision()) gateIndex = 0;
        else gateIndex = Math.min(gateIndex, route.gates().size() - 1);
        if (incoming.status() == Status.READY && route == null) approachId = "";
        updateMinimap();
    }

    static void tick() {
        Minecraft game = Minecraft.getInstance();
        if (game.level == null || game.player == null || !connected()) {
            if (!dimension.isEmpty()) reset();
            return;
        }
        String currentDimension = game.level.dimension().location().toString();
        if (!dimension.equals(currentDimension)) {
            dimension = currentDimension;
            approachId = "";
            snapshot = null;
            gateIndex = 0;
            nextRequest();
        }
        updateMinimap();
        if (display == Display.OFF && !(game.screen instanceof NavigationScreen)) return;
        if (refreshIn > 0) {
            refreshIn--;
            return;
        }
        PacketDistributor.sendToServer(new NavigationQueryPayload(requestId, approachId));
        boolean awaitingSelection = snapshot == null || snapshot.requestId() != requestId;
        refreshIn = (awaitingSelection ? SELECTION_RETRY_TICKS : REFRESH_TICKS) - 1;
    }

    static void reset() {
        snapshot = null;
        approachId = "";
        dimension = "";
        display = Display.OFF;
        gateIndex = 0;
        nextRequest();
        updateMinimap();
    }

    private static void nextRequest() {
        requestId = requestId == Integer.MAX_VALUE ? 0 : requestId + 1;
        refreshIn = 0;
    }

    private static void updateMinimap() {
        if (minimap == null) return;
        var chart = display == Display.JOURNEYMAP && !Minecraft.getInstance().options.hideGui ? current() : null;
        minimap.accept(chart, currentRoute() == null ? -1 : gateIndex);
    }
}
