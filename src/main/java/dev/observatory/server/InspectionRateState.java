package dev.observatory.server;

import dev.observatory.model.InspectionData.ScanMode;
import java.util.UUID;

/** Per-viewer cooldowns outlive a paused subscription; intents do not. */
final class InspectionRateState {
    private final InspectionRequestBuffer requests = new InspectionRequestBuffer();
    private long nextSnapshot = Long.MIN_VALUE;
    private long touched;

    void offer(long tick, int radius, UUID selected, ScanMode scan) {
        touched = tick;
        requests.offer(radius, selected, scan);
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
