package dev.observatory.api;

import dev.observatory.client.ClientState;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.RouteHistory;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Observation and inspection controls for NeoForge mods on the physical client.
 * Call these methods on the Minecraft client thread. World actions return false when
 * the current client session cannot perform them. Scan methods report admission to the
 * client request buffer, and results remain subject to server authorization and limits.
 */
public final class ObservatoryClient {
    private ObservatoryClient() {}

    /**
     * Returns the active inspection's latest fresh observation on the client thread.
     * The result is empty when inspection is paused, the world is unavailable,
     * or the current connection has yet to provide a usable observation.
     *
     * @throws IllegalStateException when called off the client thread
     */
    public static Optional<Observation> latest() {
        return ClientState.latestObservation();
    }

    public static ClientSession session() { return ClientState.session(); }

    public static ClientDisplay display() {
        ClientState.requireClientThread();
        return ClientState.display();
    }

    /** Applies a display profile and saves it in this Minecraft installation. */
    public static void setDisplay(ClientDisplay preferences) {
        ClientState.requireClientThread();
        ClientState.setDisplay(Objects.requireNonNull(preferences, "preferences"));
        ClientState.saveDisplay();
    }

    public static void setRadius(int blocks) {
        ClientState.requireClientThread();
        ClientDisplay.validateRadius(blocks);
        ClientState.setRadius(blocks);
        ClientState.saveDisplay();
    }

    public static void setOpacity(float opacity) {
        ClientState.requireClientThread();
        ClientDisplay.validateOpacity(opacity);
        ClientState.setOpacity(opacity);
        ClientState.saveDisplay();
    }

    public static void setOverlay(ClientDisplay.Overlay overlay, boolean enabled) {
        ClientState.requireClientThread();
        ClientState.setOverlay(Objects.requireNonNull(overlay, "overlay"), enabled);
        ClientState.saveDisplay();
    }

    public static void setOverlayScope(ClientDisplay.Scope scope) {
        ClientState.requireClientThread();
        ClientState.setOverlayScope(Objects.requireNonNull(scope, "scope"));
        ClientState.saveDisplay();
    }

    public static void setRouteDisplay(ClientDisplay.RouteDisplay display) {
        ClientState.requireClientThread();
        ClientState.setRouteDisplay(Objects.requireNonNull(display, "display"));
        ClientState.saveDisplay();
    }

    public static boolean setInspectionEnabled(boolean enabled) {
        if (!inWorld()) return false;
        ClientState.setEnabled(enabled);
        return true;
    }

    public static boolean setInspectClick(boolean enabled) {
        if (!inWorld()) return false;
        ClientState.setInspect(enabled);
        return true;
    }

    /** Selects a mob UUID for inspection. Supply null to clear the selection. */
    public static boolean selectMob(UUID mob) {
        if (!inWorld()) return false;
        ClientState.select(mob);
        return true;
    }

    public static boolean setPinned(UUID mob, boolean pinned) {
        Objects.requireNonNull(mob, "mob");
        if (!inWorld()) return false;
        ClientState.setPinned(mob, pinned);
        return true;
    }

    /** Queues the inspector's terrain scan for the selected ground mob. */
    public static boolean scanTerrain(boolean openGates) {
        return inWorld() && ClientState.scanTerrain(openGates);
    }

    /** Requests a World overlay. The height offset is clamped to the layer's supported range. */
    public static boolean scanWorld(WorldLayer layer, int yOffset) {
        Objects.requireNonNull(layer, "layer");
        return inWorld() && ClientState.scanWorld(layer, yOffset);
    }

    public static boolean clearWorldScan() {
        return inWorld() && ClientState.clearWorldScan();
    }

    /** Requests an enclosure around a loaded fence, gate or wall without opening the panel. */
    public static boolean scanEnclosure(BlockPoint anchor, ScanRequest.Face face) {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(face, "face");
        return inWorld() && ClientState.requestEnclosure(anchor, face);
    }

    public static boolean rescanEnclosure() {
        if (!inWorld() || !ClientState.hasEnclosureAnchor() || !ClientState.serverToolsAvailable()
                || ClientState.enclosurePending()) return false;
        ClientState.refreshEnclosure();
        return true;
    }

    public static boolean clearEnclosure() {
        if (!inWorld() || !ClientState.hasEnclosureAnchor()) return false;
        ClientState.clearEnclosure();
        return true;
    }

    public static boolean setEnclosureFocus(boolean focused) {
        if (!inWorld() || focused && (!ClientState.hasEnclosureAnchor() || !ClientState.serverToolsAvailable())) {
            return false;
        }
        ClientState.setEnclosureFocus(focused);
        return true;
    }

    public static boolean locateEnclosureAnimal(UUID animal) {
        Objects.requireNonNull(animal, "animal");
        if (!inWorld() || !ClientState.locateEnclosureAnimal(animal)) return false;
        ClientState.setInspect(false);
        return true;
    }

    public static boolean clearLocatedEnclosureAnimal() {
        if (!inWorld() || ClientState.locatedEnclosureAnimal() == null) return false;
        ClientState.clearLocatedEnclosureAnimal();
        return true;
    }

    public static boolean highlightPair(UUID first, UUID second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        return inWorld() && ClientState.highlightPair(first, second);
    }

    public static boolean clearHighlightedPair() {
        return inWorld() && ClientState.highlightPair(null, null);
    }

    /** Takes an immutable copy of recorded samples and the current playback heatmap. */
    public static ClientRoute route() {
        ClientState.requireClientThread();
        return ClientState.route();
    }

    public static boolean recordRoute() {
        return inWorld() && ClientState.startRouteRecording();
    }

    public static boolean stopRoute() {
        if (!inWorld() || ClientState.routeHistory().status() != RouteHistory.Status.RECORDING) return false;
        ClientState.stopRouteRecording();
        return true;
    }

    public static boolean clearRoute() {
        if (!inWorld() || ClientState.routeHistory().status() == RouteHistory.Status.EMPTY) return false;
        ClientState.clearRouteRecording();
        return true;
    }

    /** Selects an existing sample by zero-based index, or follows the latest with -1. */
    public static boolean setRoutePlayback(int index) {
        return inWorld() && ClientState.setRoutePlayback(index);
    }

    private static boolean inWorld() {
        return ClientState.prepareWorldAction();
    }
}
