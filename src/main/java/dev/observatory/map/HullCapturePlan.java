package dev.observatory.map;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Decides when the server thread may mesh an airship hull.
 *
 * <p>Meshing scans up to 131,072 cells on the tick thread, so it runs only while a client has recently asked for
 * hull geometry, and a hull that exceeded the capture limits is retried less often each time it fails again. A
 * successful or empty capture resets the interval. Requests are recorded from HTTP threads. Everything else runs
 * on the owning server thread.
 */
final class HullCapturePlan<T> {
    static final long DEMAND_NANOS = TimeUnit.SECONDS.toNanos(30);
    static final int MAX_BACKOFF = 32;

    private final Map<T, Attempt> attempts = new HashMap<>();
    private volatile long requestedAt;
    private volatile boolean requested;

    /** Called by readers of hull geometry. */
    void requested(long nanos) {
        requestedAt = nanos;
        requested = true;
    }

    /** True while geometry was requested within the demand window. */
    boolean wanted(long nanos) { return requested && nanos - requestedAt < DEMAND_NANOS; }

    void retain(Collection<T> targets) { attempts.keySet().retainAll(targets); }

    boolean due(T target, long tick) {
        var attempt = attempts.get(target);
        return attempt == null || tick >= attempt.next();
    }

    /** Schedules the next attempt one interval away, or a doubling multiple of it after an oversized hull. */
    void record(T target, long tick, int interval, boolean overLimit) {
        var previous = attempts.get(target);
        int backoff = !overLimit ? 1 : previous == null ? 2 : Math.min(MAX_BACKOFF, previous.backoff() * 2);
        attempts.put(target, new Attempt(tick + (long) interval * backoff, backoff));
    }

    /** The current interval multiple for a target, 1 when it is not backing off. */
    int backoff(T target) {
        var attempt = attempts.get(target);
        return attempt == null ? 1 : attempt.backoff();
    }

    private record Attempt(long next, int backoff) {}
}
