package dev.observatory.server;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Server-thread round robin which leaves unvisited subscribers first after a budget cut. */
final class SubscriptionWorkQueue {
    enum Result { IDLE, WORKED, FINISHED, REMOVE }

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

    int drain(int maximumJobs, long deadline, Function<UUID, Result> action) {
        int jobs = 0;
        int remaining = queue.size();
        while (remaining-- > 0 && jobs < maximumJobs && System.nanoTime() < deadline) {
            UUID id = queue.removeFirst();
            queued.remove(id);
            Result result = action.apply(id);
            if (result == Result.IDLE || result == Result.WORKED) add(id);
            if (result == Result.WORKED || result == Result.FINISHED) jobs++;
        }
        return jobs;
    }
}
