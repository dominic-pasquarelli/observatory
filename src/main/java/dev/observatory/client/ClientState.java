package dev.observatory.client;

import dev.observatory.api.ClientDisplay;
import dev.observatory.api.ClientDisplay.Overlay;
import dev.observatory.api.ClientDisplay.RouteDisplay;
import dev.observatory.api.ClientDisplay.Scope;
import dev.observatory.api.ClientRoute;
import dev.observatory.api.ClientSession;
import dev.observatory.api.Observation;
import dev.observatory.api.ScanRequest.Face;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.RouteHistory;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.network.QueryPayload;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;

/** Client-only session state. It never reads or changes an entity's server brain. */
public final class ClientState {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;
    static final int MAX_PINS = 16;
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
    /** Names beside the selected mob's markers in the world. A local display choice, not part of the SDK's display record. */
    public static boolean labels = true;
    /** The on-screen card that names the heat layer in view and its colours. */
    public static boolean hudLegend = true;
    public static int routePlaybackIndex = -1;
    private static final RouteHistory ROUTE_HISTORY = new RouteHistory();
    private static Snapshot snapshot = Snapshot.message("waiting", "Open Observatory to begin inspection.");
    private static UUID selected;
    /** Pins per dimension for the session, so a round trip through a portal keeps them. */
    private static final Map<String, Set<UUID>> pinsByDimension = new HashMap<>();
    private static Set<UUID> pinned = new LinkedHashSet<>();
    private static long receivedNanos;
    private static int ticks;
    private static int lastSentTick = -80;
    private static boolean queryPending;
    private static ScanMode pendingScan = ScanMode.NONE;
    private static WorldRequest pendingWorld;
    /** The spawner chosen for the Mob spawner layer, or null to check the nearest. */
    private static WorldTarget spawnerTarget;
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
    public static Minecraft requireClientThread() {
        Minecraft game = Minecraft.getInstance();
        if (game == null || !game.isSameThread()) {
            throw new IllegalStateException("Use Observatory on the Minecraft client thread");
        }
        return game;
    }

    public static Optional<Observation> latestObservation() {
        Minecraft game = requireClientThread();
        if (!enabled || !freshObservation(game)) return Optional.empty();
        var source = localSource ? Observation.Source.CLIENT_TRACKED : Observation.Source.AUTHORITATIVE;
        return Optional.of(new Observation(source, selected, ageMillis(), snapshot));
    }

    private static boolean freshObservation(Minecraft game) {
        return game.player != null && game.level != null && isFresh() && localSource == clientOnly()
                && snapshot.dimension().equals(game.level.dimension().location().toString());
    }

    public static ClientSession session() {
        Minecraft game = requireClientThread();
        if (game.player == null || game.level == null) {
            return new ClientSession(ClientSession.Mode.NONE, false, false, false, null, Set.of(),
                    WorldLayer.NONE, 0, false, false, false, null, false, Set.of(), null);
        }
        boolean changingDimension = !dimension.equals(game.level.dimension().location().toString());
        boolean server = serverToolsAvailable();
        var mode = !server ? ClientSession.Mode.CLIENT_VIEW
                : game.getSingleplayerServer() != null ? ClientSession.Mode.LOCAL_WORLD : ClientSession.Mode.SERVER_DATA;
        if (changingDimension) {
            return new ClientSession(mode, enabled, inspect, serverDenied && ObservatoryNetwork.canQuery(), null, Set.of(),
                    WorldLayer.NONE, 0, false, false, false, null, false, Set.of(), null);
        }
        BlockPoint anchor = enclosureAnchor == null ? null
                : new BlockPoint(enclosureAnchor.getX(), enclosureAnchor.getY(), enclosureAnchor.getZ());
        return new ClientSession(mode, enabled, inspect, serverDenied && ObservatoryNetwork.canQuery(), selected, pinned,
                server ? worldLayer : WorldLayer.NONE, server ? worldOffset : 0, server && scanPending(),
                server && worldScanPending(), server && enclosurePending(), server ? anchor : null,
                server && enclosureFocused(), server ? highlightedPair : Set.of(), server ? locatedEnclosureAnimal : null);
    }

    public static ClientDisplay display() {
        var overlays = EnumSet.noneOf(Overlay.class);
        if (paths) overlays.add(Overlay.PATHS);
        if (intents) overlays.add(Overlay.MOVE_TARGETS);
        if (attackTargets) overlays.add(Overlay.ATTACK_TARGETS);
        if (destinations) overlays.add(Overlay.ASSIGNMENTS);
        if (pois) overlays.add(Overlay.POIS);
        if (terrain) overlays.add(Overlay.TERRAIN);
        if (curtains) overlays.add(Overlay.SCAN_EXTENT);
        if (bellRange) overlays.add(Overlay.BELL_RANGE);
        return new ClientDisplay(overlays, showAll ? Scope.ALL_NEARBY : Scope.SELECTED_AND_PINNED, radius,
                opacity, !routeTrace ? RouteDisplay.OFF : routeHeatmap ? RouteDisplay.HEATMAP : RouteDisplay.TRAIL);
    }

    public static void setDisplay(ClientDisplay preferences) {
        for (Overlay overlay : Overlay.values()) setOverlay(overlay, preferences.overlays().contains(overlay));
        setOverlayScope(preferences.scope());
        setRadius(preferences.radius());
        setOpacity(preferences.opacity());
        setRouteDisplay(preferences.routeDisplay());
    }

    public static void setOverlay(Overlay overlay, boolean value) {
        switch (overlay) {
            case PATHS -> paths = value;
            case MOVE_TARGETS -> intents = value;
            case ATTACK_TARGETS -> attackTargets = value;
            case ASSIGNMENTS -> destinations = value;
            case POIS -> pois = value;
            case TERRAIN -> terrain = value;
            case SCAN_EXTENT -> curtains = value;
            case BELL_RANGE -> bellRange = value;
        }
    }

    public static void setOverlayScope(Scope scope) { showAll = scope == Scope.ALL_NEARBY; }

    public static void setRadius(int blocks) {
        if (radius == blocks) return;
        radius = blocks;
        if (enabled) request();
    }

    public static void setOpacity(float value) { opacity = value; }

    public static void setRouteDisplay(RouteDisplay display) {
        routeTrace = display != RouteDisplay.OFF;
        if (routeTrace) routeHeatmap = display == RouteDisplay.HEATMAP;
    }

    public static void saveDisplay() { ClientPreferences.save(); }

    public static ClientRoute route() {
        var route = ROUTE_HISTORY;
        var heatmap = route.visitHeatmap(routePlaybackIndex);
        return new ClientRoute(route.target(), route.name(), route.dimension(), ClientRoute.Status.valueOf(route.status().name()),
                route.elapsedTicks(), route.gaps(), routePlaybackIndex,
                route.samples().stream().map(sample -> new ClientRoute.Sample(sample.tick(), sample.position(),
                        sample.activity(), sample.connectedToPrevious())).toList(),
                new ClientRoute.Heatmap(heatmap.cells().stream().map(cell -> new ClientRoute.Cell(cell.x(), cell.y(),
                        cell.z(), cell.samples(), cell.highestY())).toList(), heatmap.sampleCount(), heatmap.peakSamples()));
    }

    public static boolean setRoutePlayback(int index) {
        if (index < -1 || index >= ROUTE_HISTORY.samples().size()) return false;
        routePlaybackIndex = index;
        return true;
    }

    public static RouteHistory routeHistory() { return ROUTE_HISTORY; }
    public static UUID selected() { return selected; }
    public static Set<UUID> pinned() { return Set.copyOf(pinned); }
    public static boolean isPinned(UUID id) { return id != null && pinned.contains(id); }
    /** True when another pin would replace the oldest one in this dimension. */
    static boolean pinsFull() { return pinned.size() >= MAX_PINS; }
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
        if (!enabled || !serverToolsAvailable() || !freshObservation(requireClientThread())
                || enclosurePending() || !hasEnclosureAnimal(id)) return false;
        locatedEnclosureAnimal = id;
        return true;
    }
    public static void clearLocatedEnclosureAnimal() { locatedEnclosureAnimal = null; }
    private static boolean hasEnclosureAnimal(UUID id) {
        var view = snapshot.enclosure();
        return id != null && view != null && view.status().enclosed()
                && view.animals().stream().anyMatch(animal -> id.equals(animal.id()));
    }
    public static boolean isPairHighlighted(UUID id) { return highlightedPair.contains(id); }
    public static boolean pairHighlighted(UUID first, UUID second) {
        return first != null && second != null && !first.equals(second)
                && highlightedPair.contains(first) && highlightedPair.contains(second);
    }
    public static boolean highlightPair(UUID first, UUID second) {
        if (first == null || second == null) {
            highlightedPair = Set.of();
            return true;
        }
        if (first.equals(second) || !enabled || !serverToolsAvailable() || !freshObservation(requireClientThread())
                || enclosurePending() || !hasPairMembers(first, second)) return false;
        highlightedPair = Set.of(first, second);
        return true;
    }
    private static boolean hasPairMembers(UUID first, UUID second) {
        var view = snapshot.enclosure();
        if (view == null || !view.status().enclosed()) return false;
        return view.animals().stream().filter(animal -> animal.horse() != null)
                .filter(animal -> animal.id().equals(first) || animal.id().equals(second)).count() == 2;
    }
    public static MobView selectedView() {
        if (selected == null) return null;
        // Called by the panel several times a tick; a plain loop avoids a stream per call.
        for (MobView view : snapshot.mobs()) {
            if (view.id().equals(selected)) return view;
        }
        return null;
    }

    public static boolean isFresh() {
        return receivedNanos != 0 && System.nanoTime() - receivedNanos < STALE_AFTER_NANOS
                && "ok".equals(snapshot.status());
    }
    public static String statusLabel() {
        if ("ok".equals(snapshot.status())) return isFresh() ? "LIVE" : "STALE";
        return snapshot.status().toUpperCase(java.util.Locale.ROOT);
    }
    /** The spawner a Nearby row or a click chose for the Mob spawner layer; null means the nearest one. */
    public static BlockPoint spawnerTarget() { return spawnerTarget == null ? null : spawnerTarget.block(); }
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
            PickedChecks.reset();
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
        snapshot = PickedChecks.accept(snapshot, authorized);
        receivedNanos = System.nanoTime();
    }
    public static void select(UUID id) {
        if (!Objects.equals(selected, id)) {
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
        setPinned(selected, !pinned.contains(selected));
    }
    public static void setPinned(UUID id, boolean value) {
        if (!value) pinned.remove(id);
        else if (!pinned.contains(id)) {
            if (pinned.size() >= MAX_PINS) pinned.remove(pinned.iterator().next());
            pinned.add(id);
        }
    }
    public static void setEnabled(boolean value) {
        enabled = value;
        if (!enabled) {
            inspect = false;
            pendingScan = ScanMode.NONE;
            clearWorld();
            resetEnclosure();
            PickedChecks.reset();
            stopRouteRecording();
        }
        request();
    }
    public static boolean startRouteRecording() {
        if (ROUTE_HISTORY.status() == RouteHistory.Status.RECORDING || latestObservation().isEmpty()) return false;
        MobView mob = selectedView();
        if (mob == null) return false;
        ROUTE_HISTORY.start(snapshot.dimension(), snapshot.gameTick(), mob);
        routePlaybackIndex = -1;
        return true;
    }
    public static void stopRouteRecording() { ROUTE_HISTORY.stop(); }
    public static void clearRouteRecording() {
        ROUTE_HISTORY.clear();
        routePlaybackIndex = -1;
    }
    public static void request() {
        queryPending = true;
    }
    public static boolean scanTerrain(boolean openGates) {
        if (!serverToolsAvailable() || !freshObservation(requireClientThread())) return false;
        MobView mob = selectedView();
        if (mob == null || !"ground".equals(mob.navigation())) return false;
        terrain = true;
        requestScan(openGates);
        return true;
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
        // A refresh of the spawner layer keeps the chosen spawner.
        pendingWorld = new WorldRequest(worldLayer, offset, nextWorldRequestId(),
                worldLayer == WorldLayer.SPAWNER ? spawnerTarget : null);
        worldRequestedNanos = worldLayer == WorldLayer.NONE ? 0 : System.nanoTime();
        snapshot = snapshot.withWorld(null);
        request();
    }
    public static boolean scanWorld(WorldLayer layer, int yOffset) {
        if (layer == WorldLayer.NONE || !serverToolsAvailable()) return false;
        if (layer == WorldLayer.GOLEM_SPAWN) {
            MobView mob = selectedView();
            if (!freshObservation(requireClientThread()) || mob == null || !"villager".equals(mob.category())) return false;
        }
        if (layer != WorldLayer.SPAWNER) spawnerTarget = null;
        worldLayer = layer;
        worldOffset = switch (layer) {
            case STRUCTURES, SPAWNER -> 0;
            case GOLEM_SPAWN -> Math.clamp(yOffset, -InspectionLimits.GOLEM_VERTICAL_RANGE, InspectionLimits.GOLEM_VERTICAL_RANGE);
            default -> Math.clamp(yOffset, -InspectionLimits.MAX_WORLD_OFFSET, InspectionLimits.MAX_WORLD_OFFSET);
        };
        requestWorldScan();
        return true;
    }
    /** Checks one exact spawner block in this dimension. Refreshing keeps it; clearing the layer forgets it. */
    public static boolean scanSpawner(BlockPoint block, int yOffset) {
        Minecraft game = requireClientThread();
        if (block == null || game.level == null || !serverToolsAvailable()) return false;
        spawnerTarget = new WorldTarget(game.level.dimension().location().toString(), block.x(), block.y(), block.z());
        return scanWorld(WorldLayer.SPAWNER, yOffset);
    }
    public static boolean clearWorldScan() {
        if (worldLayer == WorldLayer.NONE) return false;
        clearWorld();
        setEnclosureFocus(false);
        if (enabled && serverToolsAvailable()) {
            pendingWorld = new WorldRequest(WorldLayer.NONE, 0, nextWorldRequestId());
            request();
        }
        return true;
    }
    private static int nextWorldRequestId() {
        worldRequestId = worldRequestId == Integer.MAX_VALUE ? 1 : worldRequestId + 1;
        return worldRequestId;
    }
    private static void clearWorld() {
        worldLayer = WorldLayer.NONE;
        spawnerTarget = null;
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
        if (requestEnclosure(anchor, face)) game.setScreen(new ObservatoryScreen(true));
    }
    public static boolean requestEnclosure(BlockPoint anchor, Face face) {
        return requestEnclosure(new BlockPos(anchor.x(), anchor.y(), anchor.z()),
                face == Face.AUTO ? null : Direction.valueOf(face.name()));
    }
    private static boolean requestEnclosure(BlockPos anchor, Direction face) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null || !serverToolsAvailable()
                || game.level.isOutsideBuildHeight(anchor) || !game.level.hasChunk(anchor.getX() >> 4, anchor.getZ() >> 4)) {
            return false;
        }
        var state = game.level.getBlockState(anchor);
        if (!state.is(BlockTags.FENCES) && !state.is(BlockTags.FENCE_GATES) && !state.is(BlockTags.WALLS)) return false;
        if (!anchor.equals(enclosureAnchor) || face != enclosureFace) {
            highlightedPair = Set.of();
            clearLocatedEnclosureAnimal();
        }
        enclosureAnchor = anchor.immutable();
        enclosureFace = face;
        setEnclosureFocus(true);
        refreshEnclosure();
        return true;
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
    /** Drops the held bee check from the current snapshot; the request state lives in {@link ApiaryClient}. */
    static void dropApiary() {
        snapshot = snapshot.withApiary(null);
    }
    /** Drops the held village check from the current snapshot; the request state lives in {@link VillageClient}. */
    static void dropVillage() {
        snapshot = snapshot.withVillage(null);
    }
    /** Drops the held wander check from the current snapshot; the request state lives in {@link WanderClient}. */
    static void dropWander() {
        snapshot = snapshot.withWander(null);
    }
    /** Drops the held teleport check from the current snapshot; the request state lives in {@link TeleportClient}. */
    static void dropTeleport() {
        snapshot = snapshot.withTeleport(null);
    }
    private static void flushQuery() {
        if (!queryPending || ticks - lastSentTick < 8) return;
        if (ObservatoryNetwork.canQuery()) {
            ObservatoryNetwork.sendQuery(new QueryPayload(enabled, radius, selected, pendingScan, pendingWorld, pendingEnclosure,
                    ApiaryClient.takePending(), VillageClient.takePending(), WanderClient.takePending(),
                    TeleportClient.takePending()));
        } else {
            ApiaryClient.takePending();
            VillageClient.takePending();
            WanderClient.takePending();
            TeleportClient.takePending();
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
                ? serverToolsAvailable() ? "Inspect: click a mob, fence, beehive, bell or spawner." : "Inspect: click a mob."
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
        synchronizeSession(game);
        ticks++;
        if (enabled && localSource && (!isFresh() || queryPending || ticks % 10 == 0)) {
            snapshot = ClientObservation.snapshot(game, radius, selected);
            ROUTE_HISTORY.accept(snapshot);
            receivedNanos = System.nanoTime();
        }
        if (enabled && ticks % 80 == 0) request();
        flushQuery();
    }

    public static boolean prepareWorldAction() {
        Minecraft game = requireClientThread();
        if (game.level == null || game.player == null) return false;
        synchronizeSession(game);
        return true;
    }

    private static void synchronizeSession(Minecraft game) {
        String current = game.level.dimension().location().toString();
        if (!dimension.equals(current)) {
            dimension = current;
            selected = null;
            pinned = pinsByDimension.computeIfAbsent(current, key -> new LinkedHashSet<>());
            snapshot = Snapshot.message("waiting", "Waiting for a server snapshot.");
            receivedNanos = 0;
            pendingScan = ScanMode.NONE;
            clearWorld();
            resetEnclosure();
            PickedChecks.reset();
            stopRouteRecording();
            if (enabled) request();
        }
        boolean useLocal = clientOnly();
        if (useLocal != localSource) {
            localSource = useLocal;
            stopRouteRecording();
            clearWorld();
            resetEnclosure();
            PickedChecks.reset();
            snapshot = Snapshot.message("waiting", useLocal ? "Waiting for client observations." : "Waiting for server data.");
            receivedNanos = 0;
            if (enabled) request();
        }
    }
    public static void reset() {
        enabled = false;
        inspect = false;
        selected = null;
        pinsByDimension.clear();
        pinned = new LinkedHashSet<>();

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
        PickedChecks.reset();
        worldOffset = 0;
        clearRouteRecording();
        ClientPanel.reset();
    }
}
