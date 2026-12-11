package dev.observatory.server;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldRequest;
import java.util.Objects;
import java.util.UUID;

/** One latest desired query, with a sticky scan intent for that same selection. */
final class InspectionRequestBuffer {
    record Query(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary) {
        Query(int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
            this(radius, selected, scan, world, enclosure, null);
        }
    }
    /** A bee check costs seconds of background work, so a viewer may start one at most this often. */
    static final int APIARY_INTERVAL_TICKS = 100;
    private record Desired(int radius, UUID selected) {}

    private Desired desired;
    private Desired applied;
    private ScanMode pendingScan = ScanMode.NONE;
    private WorldRequest pendingWorld;
    private EnclosureRequest pendingEnclosure;
    private ApiaryData.Request pendingApiary;
    private long lastApplied = Long.MIN_VALUE;
    private long lastScan = Long.MIN_VALUE;
    private long lastApiary = Long.MIN_VALUE;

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
        if (desired == null || !Objects.equals(desired.selected(), selected) || scan != ScanMode.NONE) {
            pendingScan = scan;
        }
        desired = new Desired(radius, selected);
        if (world != null) pendingWorld = world;
        if (enclosure != null) pendingEnclosure = enclosure;
        if (apiary != null) pendingApiary = apiary;
    }

    boolean ready(long tick) {
        return desired != null && SubscriptionPolicy.mayRenew(tick, lastApplied)
                && (!desired.equals(applied) || pendingScan != ScanMode.NONE && scanReady(tick)
                        || worldReady(tick) || enclosureReady(tick) || apiaryReady(tick));
    }

    Query poll(long tick) {
        if (!ready(tick)) return null;
        ScanMode scan = scanReady(tick) ? pendingScan : ScanMode.NONE;
        WorldRequest world = worldReady(tick) ? pendingWorld : null;
        EnclosureRequest enclosure = enclosureReady(tick) ? pendingEnclosure : null;
        ApiaryData.Request apiary = apiaryReady(tick) ? pendingApiary : null;
        if (scan != ScanMode.NONE) {
            pendingScan = ScanMode.NONE;
        }
        if (world != null) pendingWorld = null;
        if (enclosure != null) pendingEnclosure = null;
        if (apiary != null) {
            pendingApiary = null;
            if (!apiary.clear()) lastApiary = tick;
        }
        if (scan != ScanMode.NONE || world != null && world.layer() != WorldLayer.NONE
                || enclosure != null && !enclosure.clear()) {
            lastScan = tick;
        }
        applied = desired;
        lastApplied = tick;
        return new Query(desired.radius(), desired.selected(), scan, world, enclosure, apiary);
    }

    void cancelPending() {
        desired = null;
        applied = null;
        pendingScan = ScanMode.NONE;
        pendingWorld = null;
        pendingEnclosure = null;
        pendingApiary = null;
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

    private boolean apiaryReady(long tick) {
        return pendingApiary != null && (pendingApiary.clear() || lastApiary == Long.MIN_VALUE
                || tick >= lastApiary && Long.compareUnsigned(tick - lastApiary, APIARY_INTERVAL_TICKS) >= 0);
    }
}
