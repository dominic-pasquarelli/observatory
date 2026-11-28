package dev.observatory.server;

import dev.observatory.model.InspectionLimits;
import dev.observatory.model.InspectionData.WorldLayer;

/** Engine-independent authorization and subscription bounds. Spectator mode grants no privilege. */
public final class SubscriptionPolicy {
    private static final long LEASE_TICKS = 600;
    private static final long RENEW_INTERVAL_TICKS = 5;

    private SubscriptionPolicy() {}

    public static boolean mayInspect(boolean operator, boolean singleplayerOwner,
            boolean allowNonOperators) {
        return operator || singleplayerOwner || allowNonOperators;
    }

    static boolean mayInspectWorld(WorldLayer layer, boolean privileged, boolean shareSlimeChunks) {
        return layer != WorldLayer.SLIME_CHUNKS || privileged || shareSlimeChunks;
    }

    public static int boundedRadius(int requested, int configuredMaximum) {
        int maximum = Math.clamp(configuredMaximum, 8, InspectionLimits.MAX_RADIUS);
        return Math.clamp(requested, 8, maximum);
    }

    /** Clock resets invalidate old leases instead of leaving stale authorization active. */
    public static boolean expired(long tick, long renewedAt) {
        return tick < renewedAt || elapsedAtLeast(tick, renewedAt, LEASE_TICKS);
    }

    public static boolean mayRenew(long tick, long lastRequest) {
        return lastRequest == Long.MIN_VALUE
                || elapsedAtLeast(tick, lastRequest, RENEW_INTERVAL_TICKS);
    }

    private static boolean elapsedAtLeast(long tick, long previous, long interval) {
        // A chronological difference can exceed Long.MAX_VALUE without being negative elapsed time.
        return tick >= previous && Long.compareUnsigned(tick - previous, interval) >= 0;
    }
}
