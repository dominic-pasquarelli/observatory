package dev.observatory.server;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Server-thread round robin which leaves unvisited subscribers first after a budget cut. */
final class SubscriptionWorkQueue {
    enum Result { IDLE, WORKED, FINISHED, REMOVE }

    /** Shortest useful slice; below it per-visit overhead dominates the work done. */
    private static final long MIN_SLICE_NANOS = 100_000L;

    private final ArrayDeque<UUID> queue = new ArrayDeque<>();
    private final Set<UUID> queued = new HashSet<>();

    void add(UUID id) {
        if (queued.add(id)) queue.addLast(id);
    }

    void remove(UUID id) {
        if (queued.remove(id)) queue.remove(id);
    }

    void clear() {
        queue.clear();
        queued.clear();
    }

    int size() { return queue.size(); }

    int drain(int maximumJobs, long deadline, Function<UUID, Result> action) {
        return drain(maximumJobs, deadline, (id, itemDeadline) -> action.apply(id));
    }

    /**
     * Visits each queued item at most once. Every item gets an equal share of the time
     * left, recomputed as items finish, so time an idle item leaves unused passes to the
     * items after it and one large scan cannot consume a whole tick's budget.
     */
    int drain(int maximumJobs, long deadline, BiFunction<UUID, Long, Result> action) {
        int jobs = 0;
        int remaining = queue.size();
        while (remaining > 0 && jobs < maximumJobs) {
            long now = System.nanoTime();
            if (now >= deadline) break;
            long itemDeadline = deadline == Long.MAX_VALUE ? deadline
                    : now + Math.max(MIN_SLICE_NANOS, (deadline - now) / remaining);
            remaining--;
            UUID id = queue.removeFirst();
            queued.remove(id);
            Result result = action.apply(id, Math.min(deadline, itemDeadline));
            if (result == Result.IDLE || result == Result.WORKED) add(id);
            if (result == Result.WORKED || result == Result.FINISHED) jobs++;
        }
        return jobs;
    }
}
