package dev.observatory.server;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.WorldRequest;
import java.util.UUID;

/** Per-viewer cooldowns outlive a paused subscription; intents do not. */
final class InspectionRateState {
    private final InspectionRequestBuffer requests = new InspectionRequestBuffer();
    private long nextSnapshot = Long.MIN_VALUE;
    private long nextApiSnapshot = Long.MIN_VALUE;
    private long nextApiScan = Long.MIN_VALUE;
    private long touched;

    void offer(long tick, int radius, UUID selected, ScanMode scan) {
        offer(tick, radius, selected, scan, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world) {
        offer(tick, radius, selected, scan, world, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
        offer(tick, radius, selected, scan, world, enclosure, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary) {
        offer(tick, radius, selected, scan, world, enclosure, apiary, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village) {
        offer(tick, radius, selected, scan, world, enclosure, apiary, village, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander) {
        offer(tick, radius, selected, scan, world, enclosure, apiary, village, wander, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure,
            ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander, TeleportData.Request teleport) {
        touched = tick;
        requests.offer(radius, selected, scan, world, enclosure, apiary, village, wander, teleport);
    }

    void pause(long tick) {
        touched = tick;
        requests.cancelPending();
    }

    boolean queryReady(long tick) { return requests.ready(tick); }
    InspectionRequestBuffer.Query poll(long tick) { return requests.poll(tick); }
    boolean snapshotDue(long tick) { return tick >= nextSnapshot; }
    /** True once a due snapshot has waited at least {@code ticks} for budget. */
    boolean snapshotOverdue(long tick, int ticks) {
        return nextSnapshot == Long.MIN_VALUE || tick - nextSnapshot >= ticks;
    }
    boolean apiSnapshotDue(long tick) { return tick >= nextApiSnapshot; }
    boolean apiScanDue(long tick) { return tick >= nextApiScan; }

    void snapshotSent(long tick, int refreshTicks) {
        nextSnapshot = nextSnapshotTime(tick, refreshTicks);
    }

    void apiSnapshotTaken(long tick, int refreshTicks) {
        nextApiSnapshot = nextSnapshotTime(tick, refreshTicks);
        touched = tick;
    }

    void apiScanQueued(long tick) {
        nextApiScan = nextSnapshotTime(tick, 10);
        touched = tick;
    }

    private static long nextSnapshotTime(long tick, int refreshTicks) {
        int interval = Math.max(10, refreshTicks);
        return tick > Long.MAX_VALUE - interval ? Long.MAX_VALUE : tick + interval;
    }

    boolean expired(long tick) { return SubscriptionPolicy.expired(tick, touched); }
}
