package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;

/**
 * Client side of the bee check: the picked hive, the request waiting to be sent, and which map
 * layers to draw. The server owns the check; this class only asks for it and filters out answers
 * to older requests. See docs/BEES.md.
 */
public final class ApiaryClient {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;

    /** Parts of the world overlay the player can hide one by one. */
    public enum Layer {
        /** Columns of airspace the flight rules reach from the hive fronts, and unknown ground. */
        REACH,
        /** Where modelled bees spent their time. */
        HEAT,
        /** Flowers seen now, brightest where modelled bees fed most. */
        FLOWERS,
        /** Wither roses, cactus, fire, lava and powder snow touching reachable air. */
        HAZARDS,
        /** The hive-search and forget distances around the clicked hive. */
        RINGS,
        /** Where modelled bees forgot their hive, failed to route home, left the area or died. */
        LOSSES,
        /** A few modelled flights, from leaving the hive to the end of the run. */
        TRAILS
    }

    private static final Set<Layer> shown = EnumSet.allOf(Layer.class);
    private static BlockPos anchor;
    private static boolean fillHives;
    private static ApiaryData.Request pending;
    private static int requestId;
    private static long requestedNanos;

    private ApiaryClient() {}

    public static boolean hasAnchor() { return anchor != null; }
    public static BlockPos anchor() { return anchor; }
    /** True when the next check models every hive full of fresh bees rather than the bees seen now. */
    public static boolean fillHives() { return fillHives; }
    public static boolean shown(Layer layer) { return shown.contains(layer); }

    public static void setShown(Layer layer, boolean value) {
        if (value) shown.add(layer);
        else shown.remove(layer);
    }

    /** True from asking until the server's first answer, or until the answer is overdue. */
    public static boolean pending() {
        return requestedNanos != 0 && System.nanoTime() - requestedNanos < STALE_AFTER_NANOS;
    }

    /** The held result for the picked hive, or null. */
    public static ApiaryData.View view() { return ClientState.snapshot().apiary(); }

    /** True while the server is still reading terrain or modelling. */
    public static boolean running() {
        ApiaryData.View view = view();
        return view != null && (view.status() == Status.SCANNING || view.status() == Status.SIMULATING);
    }

    /** A click on a beehive or bee nest in the world: pick it and open the Bees tab. */
    static void inspect(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!ClientState.serverToolsAvailable()) {
            game.player.displayClientMessage(Component.literal(ClientState.serverToolsRestriction()), true);
            return;
        }
        if (pick(position)) game.setScreen(new ObservatoryScreen(Tab.BEES));
    }

    /** Picks a loaded beehive or nest and asks for a check. Returns false if it cannot be picked now. */
    static boolean pick(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null || !ClientState.serverToolsAvailable()
                || game.level.isOutsideBuildHeight(position)
                || !game.level.hasChunk(position.getX() >> 4, position.getZ() >> 4)
                || !game.level.getBlockState(position).is(BlockTags.BEEHIVES)) {
            return false;
        }
        anchor = position.immutable();
        refresh();
        return true;
    }

    /** Asks for the picked hive to be checked again. */
    public static void refresh() {
        if (anchor == null || !ClientState.serverToolsAvailable()) return;
        if (!ClientState.enabled) ClientState.setEnabled(true);
        pending = new ApiaryData.Request(anchor.getX(), anchor.getY(), anchor.getZ(), nextRequestId(), false, fillHives);
        requestedNanos = System.nanoTime();
        ClientState.dropApiary();
        ClientState.request();
    }

    /** Chooses which bees the next check models, and runs it again when a hive is picked. */
    public static void setFillHives(boolean value) {
        if (fillHives == value) return;
        fillHives = value;
        if (anchor != null) refresh();
    }

    /** Forgets the hive and its overlay, and tells the server to drop the check. */
    public static void clear() {
        boolean server = ClientState.serverToolsAvailable();
        reset();
        if (server) {
            pending = ApiaryData.Request.clearing(nextRequestId());
            ClientState.request();
        }
    }

    /** Hands the request waiting to be sent to the next query, once. */
    static ApiaryData.Request takePending() {
        ApiaryData.Request request = pending;
        pending = null;
        return request;
    }

    /**
     * Keeps only the answer to the latest request. {@code authorized} is false for a refusal or a
     * waiting message, which ends the wait for an answer.
     */
    static Snapshot accept(Snapshot snapshot, boolean authorized) {
        if (!authorized) requestedNanos = 0;
        ApiaryData.View view = snapshot.apiary();
        if (view == null) return snapshot;
        if (anchor == null || view.requestId() != requestId) return snapshot.withApiary(null);
        requestedNanos = 0;
        return snapshot;
    }

    /** Forgets the hive and any waiting request without telling the server; used on disconnect and denial. */
    static void reset() {
        anchor = null;
        pending = null;
        requestedNanos = 0;
        ClientState.dropApiary();
        ApiaryOverlay.reset();
    }

    private static int nextRequestId() {
        requestId = requestId == Integer.MAX_VALUE ? 1 : requestId + 1;
        return requestId;
    }
}
