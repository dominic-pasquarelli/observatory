package dev.observatory.server;

import java.util.Objects;
import java.util.UUID;

/** One latest desired query, with a sticky scan intent for that same selection. */
final class InspectionRequestBuffer {
    record Query(int radius, UUID selected, boolean scan) {}
    private record Desired(int radius, UUID selected) {}

    private Desired desired;
    private Desired applied;
    private boolean pendingScan;
    private long lastApplied = Long.MIN_VALUE;
    private long lastScan = Long.MIN_VALUE;

    void offer(int radius, UUID selected, boolean scan) {
        if (desired == null || !Objects.equals(desired.selected(), selected)) {
            pendingScan = scan;
        } else {
            pendingScan |= scan;
        }
        desired = new Desired(radius, selected);
    }

    boolean ready(long tick) {
        return desired != null && SubscriptionPolicy.mayRenew(tick, lastApplied)
                && (!desired.equals(applied) || pendingScan && scanReady(tick));
    }

    Query poll(long tick) {
        if (!ready(tick)) return null;
        boolean scan = pendingScan && scanReady(tick);
        if (scan) {
            pendingScan = false;
            lastScan = tick;
        }
        applied = desired;
        lastApplied = tick;
        return new Query(desired.radius(), desired.selected(), scan);
    }

    void cancelPending() {
        desired = null;
        applied = null;
        pendingScan = false;
    }

    private boolean scanReady(long tick) {
        return lastScan == Long.MIN_VALUE
                || tick >= lastScan && Long.compareUnsigned(tick - lastScan, 20) >= 0;
    }
}
