package dev.observatory.server;

import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.WorldRequest;
import java.util.UUID;

/** Per-viewer cooldowns outlive a paused subscription; intents do not. */
final class InspectionRateState {
    private final InspectionRequestBuffer requests = new InspectionRequestBuffer();
    private long nextSnapshot = Long.MIN_VALUE;
    private long touched;

    void offer(long tick, int radius, UUID selected, ScanMode scan) {
        offer(tick, radius, selected, scan, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world) {
        offer(tick, radius, selected, scan, world, null);
    }

    void offer(long tick, int radius, UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
        touched = tick;
        requests.offer(radius, selected, scan, world, enclosure);
    }

    void pause(long tick) {
        touched = tick;
        requests.cancelPending();
    }

    boolean queryReady(long tick) { return requests.ready(tick); }
    InspectionRequestBuffer.Query poll(long tick) { return requests.poll(tick); }
    boolean snapshotDue(long tick) { return tick >= nextSnapshot; }

    void snapshotSent(long tick, int refreshTicks) {
        int interval = Math.max(10, refreshTicks);
        nextSnapshot = tick > Long.MAX_VALUE - interval ? Long.MAX_VALUE : tick + interval;
    }

    boolean expired(long tick) { return SubscriptionPolicy.expired(tick, touched); }
}
