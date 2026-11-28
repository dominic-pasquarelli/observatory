package dev.observatory.client;

import dev.observatory.api.Observation;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.EnclosureStatus;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;

/** Client-only session state. It never reads or changes an entity's server brain. */
public final class ClientState {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;
    public static boolean enabled;
    public static boolean inspect;
    public static boolean paths = true;
    public static boolean intents = true;
    public static boolean attackTargets;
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
    private static boolean serverDenied;
    private static boolean localSource;
    private static BlockPos enclosureAnchor;
    private static Direction enclosureFace;
    private static EnclosureRequest pendingEnclosure;
    private static int enclosureRequestId;
    private static long enclosureRequestedNanos;
    private static boolean enclosureFocus;
    private static Set<UUID> highlightedPair = Set.of();
    private static UUID locatedEnclosureAnimal;
    private static String scanMode = "current";
    private static String dimension = "";

    private ClientState() {}

    public static Snapshot snapshot() { return snapshot; }
    public static Optional<Observation> latestObservation() {
        Minecraft game = Minecraft.getInstance();
        if (!game.isSameThread()) throw new IllegalStateException("Read Observatory on the client thread");
        if (!enabled || game.player == null || game.level == null || !isFresh() || localSource != clientOnly()
                || !snapshot.dimension().equals(game.level.dimension().location().toString())) {
            return Optional.empty();
        }
        var source = localSource ? Observation.Source.CLIENT_TRACKED : Observation.Source.AUTHORITATIVE;
        return Optional.of(new Observation(source, selected, ageMillis(), snapshot));
    }
    public static RouteHistory routeHistory() { return ROUTE_HISTORY; }
    public static UUID selected() { return selected; }
    public static Set<UUID> pinned() { return Set.copyOf(pinned); }
    public static boolean visible(UUID id) { return showAll || id.equals(selected) || pinned.contains(id); }
    public static boolean serverToolsAvailable() { return ObservatoryNetwork.canQuery() && !serverDenied; }
    public static boolean clientOnly() { return !serverToolsAvailable(); }
    static String serverToolsRestriction() {
        return serverDenied && ObservatoryNetwork.canQuery()
                ? "Ask a server operator for Observatory access."
                : "Install a compatible Observatory version on the server.";
    }
    public static String sessionLabel() {
        if (clientOnly()) return "Client view";
        return Minecraft.getInstance().getSingleplayerServer() == null ? "Server data" : "Local world";
    }
    public static boolean hasEnclosureAnchor() { return enclosureAnchor != null; }
    public static boolean enclosureFocused() { return enclosureFocus && hasEnclosureAnchor(); }
    public static void setEnclosureFocus(boolean enabled) { enclosureFocus = enabled; }
    public static boolean enclosurePending() {
        return enclosureRequestedNanos != 0 && System.nanoTime() - enclosureRequestedNanos < STALE_AFTER_NANOS;
    }
    public static UUID locatedEnclosureAnimal() { return locatedEnclosureAnimal; }
    public static boolean locateEnclosureAnimal(UUID id) {
        if (!isFresh() || enclosurePending() || !hasEnclosureAnimal(id)) return false;
        locatedEnclosureAnimal = id;
        return true;
    }
    public static void clearLocatedEnclosureAnimal() { locatedEnclosureAnimal = null; }
    private static boolean hasEnclosureAnimal(UUID id) {
        var view = snapshot.enclosure();
        return id != null && view != null && view.status() == EnclosureStatus.CLOSED
                && view.animals().stream().anyMatch(animal -> id.equals(animal.id()));
    }
    public static boolean isPairHighlighted(UUID id) { return highlightedPair.contains(id); }
    public static boolean pairHighlighted(UUID first, UUID second) {
        return first != null && second != null && !first.equals(second)
                && highlightedPair.contains(first) && highlightedPair.contains(second);
    }
    public static void highlightPair(UUID first, UUID second) {
        if (first == null || second == null) {
            highlightedPair = Set.of();
        } else if (!first.equals(second) && isFresh() && hasPairMembers(first, second)) {
            highlightedPair = Set.of(first, second);
        }
    }
    private static boolean hasPairMembers(UUID first, UUID second) {
        var view = snapshot.enclosure();
        if (view == null || view.status() != EnclosureStatus.CLOSED) return false;
        return view.animals().stream().filter(animal -> animal.horse() != null)
                .filter(animal -> animal.id().equals(first) || animal.id().equals(second)).count() == 2;
    }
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
        if (!enabled || !ObservatoryNetwork.canQuery()) return;
        boolean authorized = "ok".equals(incoming.status());
        if (authorized && !dimension.equals(incoming.dimension())) return;
        if ("denied".equals(incoming.status())) {
            serverDenied = true;
            if (localSource) return;
            clearRouteRecording();
            clearWorld();
            resetEnclosure();
        }
        if (authorized) {
            serverDenied = false;
            if (localSource) stopRouteRecording();
            localSource = false;
            ROUTE_HISTORY.accept(incoming);
        } else {
            worldRequestedNanos = 0;
            enclosureRequestedNanos = 0;
            stopRouteRecording();
        }
        var world = incoming.world();
        if (world != null && enabled && world.layer() == worldLayer
                && world.requestId() == worldRequestId && dimension.equals(incoming.dimension())) {
            worldRequestedNanos = 0;
            snapshot = incoming;
        } else {
            snapshot = world == null ? incoming : incoming.withWorld(null);
        }
        var enclosure = snapshot.enclosure();
        if (enclosure != null && (enclosureAnchor == null || enclosure.requestId() != enclosureRequestId)) {
            snapshot = snapshot.withEnclosure(null);
            enclosure = null;
        }
        if (enclosure != null && enclosure.status() != EnclosureStatus.SCANNING) {
            enclosureRequestedNanos = 0;
            if (!hasEnclosureAnimal(locatedEnclosureAnimal)) clearLocatedEnclosureAnimal();
            if (highlightedPair.size() == 2) {
                var ids = highlightedPair.iterator();
                if (!hasPairMembers(ids.next(), ids.next())) highlightedPair = Set.of();
            }
        } else if (enclosure == null && !enclosurePending()) {
            highlightedPair = Set.of();
            clearLocatedEnclosureAnimal();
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
            resetEnclosure();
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
        if (selected == null || !serverToolsAvailable()) return;
        if (!enabled) setEnabled(true);
        pendingScan = openGates ? ScanMode.OPEN_GATES : ScanMode.CURRENT;
        scanMode = openGates ? "open_gates" : "current";
        request();
    }
    public static void requestWorldScan() {
        if (!serverToolsAvailable()) return;
        if (!enabled) setEnabled(true);
        setEnclosureFocus(false);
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
    public static void inspectEnclosure(BlockPos anchor, Direction face) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!serverToolsAvailable()) {
            game.player.displayClientMessage(Component.literal(serverToolsRestriction()), true);
            return;
        }
        if (!anchor.equals(enclosureAnchor) || face != enclosureFace) {
            highlightedPair = Set.of();
            clearLocatedEnclosureAnimal();
        }
        enclosureAnchor = anchor.immutable();
        enclosureFace = face;
        setEnclosureFocus(true);
        refreshEnclosure();
        game.setScreen(new ObservatoryScreen(true));
    }
    public static void refreshEnclosure() {
        if (enclosureAnchor == null || !serverToolsAvailable()) return;
        if (!enabled) setEnabled(true);
        pendingEnclosure = new EnclosureRequest(enclosureAnchor.getX(), enclosureAnchor.getY(), enclosureAnchor.getZ(),
                enclosureFace == null ? -1 : enclosureFace.get3DDataValue(), nextEnclosureRequestId(), false);
        enclosureRequestedNanos = System.nanoTime();
        snapshot = snapshot.withEnclosure(null);
        request();
    }
    public static void clearEnclosure() {
        resetEnclosure();
        if (serverToolsAvailable()) {
            pendingEnclosure = new EnclosureRequest(0, 0, 0, -1, nextEnclosureRequestId(), true);
            request();
        }
    }
    private static int nextEnclosureRequestId() {
        enclosureRequestId = enclosureRequestId == Integer.MAX_VALUE ? 1 : enclosureRequestId + 1;
        return enclosureRequestId;
    }
    private static void resetEnclosure() {
        enclosureAnchor = null;
        enclosureFace = null;
        pendingEnclosure = null;
        enclosureRequestedNanos = 0;
        setEnclosureFocus(false);
        highlightedPair = Set.of();
        clearLocatedEnclosureAnimal();
        snapshot = snapshot.withEnclosure(null);
    }
    private static void flushQuery() {
        if (!queryPending || ticks - lastSentTick < 8) return;
        if (ObservatoryNetwork.canQuery()) {
            ObservatoryNetwork.sendQuery(new QueryPayload(enabled, radius, selected, pendingScan, pendingWorld, pendingEnclosure));
        }
        queryPending = false;
        pendingScan = ScanMode.NONE;
        pendingWorld = null;
        pendingEnclosure = null;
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
                ? serverToolsAvailable() ? "Inspect: click a mob or fence." : "Inspect: click a mob."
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
            resetEnclosure();
            stopRouteRecording();
            if (enabled) request();
        }
        ticks++;
        boolean useLocal = clientOnly();
        if (useLocal != localSource) {
            localSource = useLocal;
            stopRouteRecording();
            clearWorld();
            resetEnclosure();
            snapshot = Snapshot.message("waiting", useLocal ? "Waiting for client observations." : "Waiting for server data.");
            receivedNanos = 0;
            if (enabled) request();
        }
        if (enabled && useLocal && (!isFresh() || queryPending || ticks % 10 == 0)) {
            snapshot = ClientObservation.snapshot(game, radius, selected);
            ROUTE_HISTORY.accept(snapshot);
            receivedNanos = System.nanoTime();
        }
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
        serverDenied = false;
        localSource = false;
        clearWorld();
        resetEnclosure();
        worldOffset = 0;
        clearRouteRecording();
    }
}
