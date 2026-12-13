package dev.observatory.client;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Status;
import java.util.Objects;
import java.util.UUID;

/**
 * Client side of the enderman teleport check: the enderman asked about, the request waiting to be
 * sent, and which layer to draw. The server owns the check; this class only asks for it and filters
 * out answers to older requests. See docs/ENDERMEN.md.
 */
public final class TeleportClient {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;
    static final String ENDERMAN = "minecraft:enderman";

    /** What the tiles show. One at a time, as overlapping heat would mix colors. */
    public enum Layer {
        /** Where a random teleport lands: after damage, in daylight, when wet or stared at up close. */
        RANDOM,
        /** Where a chase teleport toward its target lands. */
        CHASE,
        /** Where random draws come down but the body doesn't fit or would touch a fluid. */
        FAILED,
        /** No tiles. */
        OFF
    }

    private static Layer layer = Layer.RANDOM;
    private static UUID mob;
    private static TeleportData.Request pending;
    private static int requestId;
    private static long requestedNanos;

    private TeleportClient() {}

    public static UUID mob() { return mob; }
    public static Layer layer() { return layer; }
    public static void setLayer(Layer value) { layer = Objects.requireNonNull(value); }

    /** True for the endermen the check covers, by entity type. */
    static boolean covers(MobView mob) { return mob != null && ENDERMAN.equals(mob.type()); }

    /** True from asking until the server's first answer, or until the answer is overdue. */
    public static boolean pending() {
        return requestedNanos != 0 && System.nanoTime() - requestedNanos < STALE_AFTER_NANOS;
    }

    /** The held result for the enderman asked about, or null. */
    public static TeleportData.View view() { return mob == null ? null : ClientState.snapshot().teleport(); }

    public static boolean running() {
        TeleportData.View view = view();
        return view != null && view.status() == Status.SCANNING;
    }

    /** True when the held or requested check is for the mob selected in Observatory. */
    public static boolean forSelected() {
        UUID selected = ClientState.selected();
        return selected != null && selected.equals(mob);
    }

    /** Checks the selected enderman. False when none is selected or it can't be asked now. */
    public static boolean checkSelected() {
        MobView selected = ClientState.selectedView();
        if (!covers(selected) || !ClientState.serverToolsAvailable()) return false;
        mob = selected.id();
        refresh();
        return true;
    }

    /** Asks for the odds again, from where the enderman stands now. */
    public static void refresh() {
        if (mob == null || !ClientState.serverToolsAvailable()) return;
        if (!ClientState.enabled) ClientState.setEnabled(true);
        pending = TeleportData.Request.of(mob, nextRequestId());
        requestedNanos = System.nanoTime();
        ClientState.dropTeleport();
        ClientState.request();
    }

    /** Forgets the enderman and overlay, and tells the server to drop the check. */
    public static void clear() {
        boolean held = mob != null;
        reset();
        if (!held || !ClientState.serverToolsAvailable()) return;
        pending = TeleportData.Request.clearing(nextRequestId());
        ClientState.request();
    }

    /** Hands the waiting request to the next query, once. */
    static TeleportData.Request takePending() {
        TeleportData.Request request = pending;
        pending = null;
        return request;
    }

    /** Keeps only the answer to the latest request. */
    static Snapshot accept(Snapshot snapshot, boolean authorized) {
        if (!authorized) requestedNanos = 0;
        TeleportData.View view = snapshot.teleport();
        if (view == null) return snapshot;
        if (mob == null || view.requestId() != requestId || !mob.equals(view.mob())) return snapshot.withTeleport(null);
        requestedNanos = 0;
        return snapshot;
    }

    /** Forgets the enderman and any waiting request without telling the server. */
    static void reset() {
        mob = null;
        pending = null;
        requestedNanos = 0;
        ClientState.dropTeleport();
        TeleportOverlay.reset();
    }

    private static int nextRequestId() {
        requestId = requestId == Integer.MAX_VALUE ? 1 : requestId + 1;
        return requestId;
    }
}
