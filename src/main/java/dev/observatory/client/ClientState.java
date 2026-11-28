package dev.observatory.client;

import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.RouteHistory;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.network.QueryPayload;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Client-only session state. It never reads or changes an entity's server brain. */
public final class ClientState {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;
    public static boolean enabled;
    public static boolean inspect;
    public static boolean paths = true;
    public static boolean intents = true;
    public static boolean destinations = true;
    public static boolean pois;
    public static boolean terrain = true;
    public static boolean curtains = true;
    public static boolean showAll = true;
    public static float opacity = 0.8F;
    public static int radius = 32;
    public static WorldLayer worldLayer = WorldLayer.NONE;
    public static int worldOffset;
    public static boolean routeTrace = true;
    public static boolean routeHeatmap;
    public static boolean bellRange;
    public static int routePlaybackIndex = -1;
    private static final RouteHistory ROUTE_HISTORY = new RouteHistory();
    private static Snapshot snapshot = Snapshot.message("waiting", "Open Observatory to begin inspection.");
    private static UUID selected;
    private static final Set<UUID> pinned = new LinkedHashSet<>();
    private static long receivedNanos;
    private static int ticks;
    private static int lastSentTick = -80;
    private static boolean queryPending;
    private static ScanMode pendingScan = ScanMode.NONE;
    private static WorldRequest pendingWorld;
    private static int worldRequestId;
    private static long worldRequestedNanos;
    private static String scanMode = "current";
    private static String dimension = "";

    private ClientState() {}

    public static Snapshot snapshot() { return snapshot; }
    public static RouteHistory routeHistory() { return ROUTE_HISTORY; }
    public static UUID selected() { return selected; }
    public static Set<UUID> pinned() { return Set.copyOf(pinned); }
    public static boolean visible(UUID id) { return showAll || id.equals(selected) || pinned.contains(id); }
    public static MobView selectedView() {
        return selected == null ? null : snapshot.mobs().stream()
                .filter(view -> view.id().equals(selected)).findFirst().orElse(null);
    }
    public static boolean isFresh() {
        return receivedNanos != 0 && System.nanoTime() - receivedNanos < STALE_AFTER_NANOS
                && "ok".equals(snapshot.status());
    }
    public static String statusLabel() {
        if ("ok".equals(snapshot.status())) return isFresh() ? "LIVE" : "STALE";
        return snapshot.status().toUpperCase(java.util.Locale.ROOT);
    }
    public static boolean scanPending() { return pendingScan != ScanMode.NONE; }
    public static boolean worldScanPending() {
        return worldRequestedNanos != 0 && System.nanoTime() - worldRequestedNanos < STALE_AFTER_NANOS;
    }
    public static String scanMode() { return scanMode; }
    public static long ageMillis() {
        return receivedNanos == 0 ? -1 : Math.max(0, (System.nanoTime() - receivedNanos) / 1_000_000);
    }
    public static void accept(Snapshot incoming) {
        boolean authorized = "ok".equals(incoming.status());
        if (authorized && (!enabled || !dimension.equals(incoming.dimension()))) return;
        if (authorized) {
            ROUTE_HISTORY.accept(incoming);
        } else {
            worldRequestedNanos = 0;
            if ("denied".equals(incoming.status())) clearRouteRecording();
            else stopRouteRecording();
        }
        var world = incoming.world();
        if (world != null && enabled && world.layer() == worldLayer
                && world.requestId() == worldRequestId && dimension.equals(incoming.dimension())) {
            worldRequestedNanos = 0;
            snapshot = incoming;
        } else {
            snapshot = world == null ? incoming : incoming.withWorld(null);
        }
        receivedNanos = System.nanoTime();
    }
    public static void select(UUID id) {
        if (!java.util.Objects.equals(selected, id)) {
            pendingScan = ScanMode.NONE;
            if (worldLayer == WorldLayer.GOLEM_SPAWN) {
                clearWorld();
                pendingWorld = new WorldRequest(WorldLayer.NONE, 0, nextWorldRequestId());
            }
        }
        selected = id;
        request();
    }
    public static void togglePin() {
        if (selected == null) return;
        if (!pinned.remove(selected)) {
            if (pinned.size() >= 16) pinned.remove(pinned.iterator().next());
            pinned.add(selected);
        }
    }
    public static void setEnabled(boolean value) {
        enabled = value;
        if (!enabled) {
            inspect = false;
            pendingScan = ScanMode.NONE;
            clearWorld();
            stopRouteRecording();
        }
        request();
    }
    public static void startRouteRecording() {
        if (!enabled || !isFresh() || !dimension.equals(snapshot.dimension())) return;
        MobView mob = selectedView();
        if (mob == null) return;
        ROUTE_HISTORY.start(snapshot.dimension(), snapshot.gameTick(), mob);
        routePlaybackIndex = -1;
    }
    public static void stopRouteRecording() { ROUTE_HISTORY.stop(); }
    public static void clearRouteRecording() {
        ROUTE_HISTORY.clear();
        routePlaybackIndex = -1;
    }
    public static void request() {
        queryPending = true;
    }
    public static void requestScan(boolean openGates) {
        if (selected == null) return;
        if (!enabled) setEnabled(true);
        pendingScan = openGates ? ScanMode.OPEN_GATES : ScanMode.CURRENT;
        scanMode = openGates ? "open_gates" : "current";
        request();
    }
    public static void requestWorldScan() {
        if (!enabled) setEnabled(true);
        int offset = Math.clamp(worldOffset, -InspectionLimits.MAX_WORLD_OFFSET, InspectionLimits.MAX_WORLD_OFFSET);
        pendingWorld = new WorldRequest(worldLayer, offset, nextWorldRequestId());
        worldRequestedNanos = worldLayer == WorldLayer.NONE ? 0 : System.nanoTime();
        snapshot = snapshot.withWorld(null);
        request();
    }
    private static int nextWorldRequestId() {
        worldRequestId = worldRequestId == Integer.MAX_VALUE ? 1 : worldRequestId + 1;
        return worldRequestId;
    }
    private static void clearWorld() {
        worldLayer = WorldLayer.NONE;
        pendingWorld = null;
        worldRequestedNanos = 0;
        snapshot = snapshot.withWorld(null);
    }
    private static void flushQuery() {
        if (!queryPending || ticks - lastSentTick < 8) return;
        if (ObservatoryNetwork.canQuery()) {
            ObservatoryNetwork.sendQuery(new QueryPayload(enabled, radius, selected, pendingScan, pendingWorld));
        } else if (enabled) {
            snapshot = Snapshot.message("unavailable", "Install the matching Observatory build on this server.");
            receivedNanos = 0;
            worldRequestedNanos = 0;
            clearRouteRecording();
        }
        queryPending = false;
        pendingScan = ScanMode.NONE;
        pendingWorld = null;
        lastSentTick = ticks;
    }
    public static void openScreen() {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!enabled) setEnabled(true);
        game.setScreen(new ObservatoryScreen());
    }
    public static void toggleInspect() {
        setInspect(!inspect);
        Minecraft game = Minecraft.getInstance();
        if (game.player != null) game.player.displayClientMessage(Component.literal(inspect
                ? "Inspect mode active. Left-click a mob to select it."
                : "Observatory inspect OFF"), true);
    }
    public static void setInspect(boolean value) {
        if (value && !enabled) setEnabled(true);
        inspect = value;
        releaseAttack();
    }
    public static void releaseAttack() {
        Minecraft game = Minecraft.getInstance();
        game.options.keyAttack.setDown(false);
        while (game.options.keyAttack.consumeClick()) { /* discard queued attacks on inspection entry */ }
    }
    public static void tick() {
        Minecraft game = Minecraft.getInstance();
        if (game.level == null || game.player == null) {
            if (!dimension.isEmpty()) reset();
            return;
        }
        String current = game.level.dimension().location().toString();
        if (!dimension.equals(current)) {
            dimension = current;
            selected = null;
            pinned.clear();
            snapshot = Snapshot.message("waiting", "Waiting for a server snapshot.");
            receivedNanos = 0;
            pendingScan = ScanMode.NONE;
            clearWorld();
            stopRouteRecording();
            if (enabled) request();
        }
        ticks++;
        if (enabled && ticks % 80 == 0) request();
        flushQuery();
    }
    public static void reset() {
        enabled = false;
        inspect = false;
        selected = null;
        pinned.clear();
        snapshot = Snapshot.message("waiting", "Not connected to a world.");
        receivedNanos = 0;
        dimension = "";
        ticks = 0;
        lastSentTick = -80;
        queryPending = false;
        pendingScan = ScanMode.NONE;
        scanMode = "current";
        clearWorld();
        worldOffset = 0;
        clearRouteRecording();
    }
}
