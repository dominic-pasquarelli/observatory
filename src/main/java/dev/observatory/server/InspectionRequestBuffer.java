package dev.observatory.server;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import java.util.Objects;
import java.util.UUID;

/** One latest desired query, with a sticky scan intent for that same selection. */
final class InspectionRequestBuffer {
    record Query(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander, TeleportData.Request teleport) {
        Query(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
            this(radius, selected, scan, world, enclosure, null, null, null, null);
        }
    }
    /** A bee check costs seconds of background work, so a viewer may start one at most this often. */
    static final int APIARY_INTERVAL_TICKS = 100;
    /** A village check costs seconds of server-thread slices; the same limit applies. */
    static final int VILLAGE_INTERVAL_TICKS = 100;
    /** A wander check costs a fraction of a second of slices and background work. */
    static final int WANDER_INTERVAL_TICKS = 60;
    /** A teleport check follows about 4,200 columns in slices; the same limit as the wander check. */
    static final int TELEPORT_INTERVAL_TICKS = 60;
    private record Desired(int radius, UUID selected) {}

    private Desired desired;
    private Desired applied;
    private ScanMode pendingScan = ScanMode.NONE;
    private WorldRequest pendingWorld;
    private EnclosureRequest pendingEnclosure;
    private final ThrottledRequest<ApiaryData.Request> apiary =
            new ThrottledRequest<>(APIARY_INTERVAL_TICKS, ApiaryData.Request::clear);
    private final ThrottledRequest<VillageData.Request> village =
            new ThrottledRequest<>(VILLAGE_INTERVAL_TICKS, VillageData.Request::clear);
    private final ThrottledRequest<WanderData.Request> wander =
            new ThrottledRequest<>(WANDER_INTERVAL_TICKS, WanderData.Request::clear);
    private final ThrottledRequest<TeleportData.Request> teleport =
            new ThrottledRequest<>(TELEPORT_INTERVAL_TICKS, TeleportData.Request::clear);
    private long lastApplied = Long.MIN_VALUE;
    private long lastScan = Long.MIN_VALUE;

    void offer(int radius, UUID selected, ScanMode scan) {
        offer(radius, selected, scan, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world) {
        offer(radius, selected, scan, world, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
        offer(radius, selected, scan, world, enclosure, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary) {
        offer(radius, selected, scan, world, enclosure, apiary, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village) {
        offer(radius, selected, scan, world, enclosure, apiary, village, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander) {
        offer(radius, selected, scan, world, enclosure, apiary, village, wander, null);
    }

    void offer(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander, TeleportData.Request teleport) {
        if (desired == null || !Objects.equals(desired.selected(), selected) || scan != ScanMode.NONE) {
            pendingScan = scan;
        }
        desired = new Desired(radius, selected);
        if (world != null) pendingWorld = world;
        if (enclosure != null) pendingEnclosure = enclosure;
        this.apiary.offer(apiary);
        this.village.offer(village);
        this.wander.offer(wander);
        this.teleport.offer(teleport);
    }

    boolean ready(long tick) {
        return desired != null && SubscriptionPolicy.mayRenew(tick, lastApplied)
                && (!desired.equals(applied) || pendingScan != ScanMode.NONE && scanReady(tick)
                        || worldReady(tick) || enclosureReady(tick) || apiary.ready(tick) || village.ready(tick) || wander.ready(tick)
                        || teleport.ready(tick));
    }

    Query poll(long tick) {
        if (!ready(tick)) return null;
        ScanMode scan = scanReady(tick) ? pendingScan : ScanMode.NONE;
        WorldRequest world = worldReady(tick) ? pendingWorld : null;
        EnclosureRequest enclosure = enclosureReady(tick) ? pendingEnclosure : null;
        ApiaryData.Request apiary = this.apiary.take(tick);
        VillageData.Request village = this.village.take(tick);
        WanderData.Request wander = this.wander.take(tick);
        TeleportData.Request teleport = this.teleport.take(tick);
        if (scan != ScanMode.NONE) {
            pendingScan = ScanMode.NONE;
        }
        if (world != null) pendingWorld = null;
        if (enclosure != null) pendingEnclosure = null;
        if (scan != ScanMode.NONE || world != null && world.layer() != WorldLayer.NONE
                || enclosure != null && !enclosure.clear()) {
            lastScan = tick;
        }
        applied = desired;
        lastApplied = tick;
        return new Query(desired.radius(), desired.selected(), scan, world, enclosure, apiary, village, wander, teleport);
    }

    void cancelPending() {
        desired = null;
        applied = null;
        pendingScan = ScanMode.NONE;
        pendingWorld = null;
        pendingEnclosure = null;
        apiary.cancel();
        village.cancel();
        wander.cancel();
        teleport.cancel();
    }

    private boolean scanReady(long tick) {
        return lastScan == Long.MIN_VALUE
                || tick >= lastScan && Long.compareUnsigned(tick - lastScan, 20) >= 0;
    }

    private boolean worldReady(long tick) {
        return pendingWorld != null && (pendingWorld.layer() == WorldLayer.NONE || scanReady(tick));
    }

    private boolean enclosureReady(long tick) {
        return pendingEnclosure != null && (pendingEnclosure.clear() || scanReady(tick));
    }
}
