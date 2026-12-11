package dev.observatory.server;

import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * The latest pending request for one costly check, started at most once per interval. A request
 * that clears the result is never held back. Used by {@link InspectionRequestBuffer} for the bee
 * and village checks.
 */
final class ThrottledRequest<T> {
    private final int interval;
    private final Predicate<T> clears;
    @Nullable private T pending;
    private long last = Long.MIN_VALUE;

    ThrottledRequest(int interval, Predicate<T> clears) {
        this.interval = interval;
        this.clears = clears;
    }

    /** Replaces any pending request; null leaves it as it is. */
    void offer(@Nullable T request) {
        if (request != null) pending = request;
    }

    boolean ready(long tick) {
        return pending != null && (clears.test(pending) || last == Long.MIN_VALUE
                || tick >= last && Long.compareUnsigned(tick - last, interval) >= 0);
    }

    /** The pending request if it may start now, which then counts as started; otherwise null. */
    @Nullable
    T take(long tick) {
        if (!ready(tick)) return null;
        T request = pending;
        pending = null;
        if (!clears.test(request)) last = tick;
        return request;
    }

    void cancel() { pending = null; }
}
