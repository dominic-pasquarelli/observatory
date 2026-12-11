package dev.observatory.client;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Status;
import java.util.Objects;
import java.util.UUID;

/**
 * Client side of the wander check: the mob asked about, the request waiting to be sent, and which
 * heat layer to draw. The server owns the check; this class only asks for it and filters out
 * answers to older requests. See docs/WANDER_ODDS.md.
 */
public final class WanderClient {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;

    /** What the heat tiles show. One at a time, as overlapping heat would mix their colors. */
    public enum Layer {
        /** Each spot's chance of being the mob's next random wander target, from where it stood. */
        NEXT,
        /** Each spot's chance of being picked, averaged over every spot the mob can walk to. */
        AREA,
        /** The extra cost the route search adds for standing on each spot. */
        COST,
        /** No heat tiles. */
        OFF
    }

    private static Layer layer = Layer.NEXT;
    private static boolean marks = true;
    private static UUID mob;
    private static WanderData.Request pending;
    private static int requestId;
    private static long requestedNanos;

    private WanderClient() {}

    /** The mob whose odds are held or asked for, or null. */
    public static UUID mob() { return mob; }
    public static Layer layer() { return layer; }
    public static void setLayer(Layer value) { layer = Objects.requireNonNull(value); }
    /** Whether spots the mob can't walk to, or might not, are outlined. */
    public static boolean marks() { return marks; }
    public static void setMarks(boolean value) { marks = value; }

    /** True from asking until the server's first answer, or until the answer is overdue. */
    public static boolean pending() {
        return requestedNanos != 0 && System.nanoTime() - requestedNanos < STALE_AFTER_NANOS;
    }

    /** The held result for the mob asked about, or null. */
    public static WanderData.View view() { return mob == null ? null : ClientState.snapshot().wander(); }

    /** True while the server is still sampling or modelling. */
    public static boolean running() {
        WanderData.View view = view();
        return view != null && view.status() == Status.SCANNING;
    }

    /** True when the held or requested check is for the mob selected in Observatory. */
    public static boolean forSelected() {
        UUID selected = ClientState.selected();
        return selected != null && selected.equals(mob);
    }

    /** Checks the mob selected in Observatory. Returns false if none is selected or it can't be asked now. */
    public static boolean checkSelected() {
        MobView selected = ClientState.selectedView();
        return selected != null && check(selected.id());
    }

    /** Selects a mob and checks it, as the Enclosure and Village tabs do for their own rows. */
    public static boolean check(UUID id) {
        if (id == null || !ClientState.serverToolsAvailable()) return false;
        if (!id.equals(ClientState.selected())) ClientState.select(id);
        mob = id;
        refresh();
        return true;
    }

    /** Asks for the mob's odds again, from where it stands now. */
    public static void refresh() {
        if (mob == null || !ClientState.serverToolsAvailable()) return;
        if (!ClientState.enabled) ClientState.setEnabled(true);
        pending = WanderData.Request.of(mob, nextRequestId());
        requestedNanos = System.nanoTime();
        ClientState.dropWander();
        ClientState.request();
    }

    /** Forgets the mob and overlay, and tells the server to drop the check. */
    public static void clear() {
        boolean held = mob != null;
        reset();
        if (!held || !ClientState.serverToolsAvailable()) return;
        pending = WanderData.Request.clearing(nextRequestId());
        ClientState.request();
    }

    /** Hands the waiting request to the next query, once. */
    static WanderData.Request takePending() {
        WanderData.Request request = pending;
        pending = null;
        return request;
    }

    /**
     * Keeps only the answer to the latest request. {@code authorized} is false for a refusal or a
     * waiting message, which ends the wait for an answer.
     */
    static Snapshot accept(Snapshot snapshot, boolean authorized) {
        if (!authorized) requestedNanos = 0;
        WanderData.View view = snapshot.wander();
        if (view == null) return snapshot;
        if (mob == null || view.requestId() != requestId || !mob.equals(view.mob())) return snapshot.withWander(null);
        requestedNanos = 0;
        return snapshot;
    }

    /** Forgets the mob and any waiting request without telling the server; used on disconnect and denial. */
    static void reset() {
        mob = null;
        pending = null;
        requestedNanos = 0;
        ClientState.dropWander();
        WanderOverlay.reset();
    }

    private static int nextRequestId() {
        requestId = requestId == Integer.MAX_VALUE ? 1 : requestId + 1;
        return requestId;
    }
}
