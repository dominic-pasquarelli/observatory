package dev.observatory.server;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SubscriptionWorkQueueTest {
    @Test
    void moreActiveScansThanThePerTickBudgetCannotStarveLaterSubscribers() {
        var queue = new SubscriptionWorkQueue();
        List<UUID> subscribers = IntStream.range(0, 11).mapToObj(i -> new UUID(0, i)).toList();
        subscribers.forEach(queue::add);
        List<UUID> serviced = new ArrayList<>();
        for (int tick = 0; tick < 3; tick++) {
            assertEquals(4, queue.drain(4, Long.MAX_VALUE, id -> {
                serviced.add(id);
                return SubscriptionWorkQueue.Result.WORKED;
            }));
        }
        // Every continuously active subscriber gets its first turn before the
        // first subscriber gets a second turn, despite the four-job cutoff.
        assertEquals(subscribers, serviced.subList(0, subscribers.size()));
        assertEquals(subscribers.getFirst(), serviced.get(11));
    }

    @Test
    void elapsedTimeBudgetLeavesTheNextSubscriberAtTheFront() {
        var queue = new SubscriptionWorkQueue();
        UUID first = new UUID(0, 1);
        UUID second = new UUID(0, 2);
        queue.add(first);
        queue.add(second);
        assertEquals(0, queue.drain(4, Long.MIN_VALUE, id -> {
            throw new AssertionError("An expired budget must not visit any subscriber");
        }));
        List<UUID> serviced = new ArrayList<>();
        queue.drain(1, Long.MAX_VALUE, id -> {
            serviced.add(id);
            return SubscriptionWorkQueue.Result.WORKED;
        });
        assertEquals(List.of(first), serviced);
    }

    @Test
    void idleAndRemovedSubscriptionsDoNotConsumeJobsOrLoopIndefinitely() {
        var queue = new SubscriptionWorkQueue();
        UUID idle = new UUID(0, 1);
        UUID removed = new UUID(0, 2);
        UUID active = new UUID(0, 3);
        queue.add(idle);
        queue.add(removed);
        queue.add(active);
        queue.add(active); // Keepalive must not create a second work slot.
        List<UUID> visited = new ArrayList<>();
        assertEquals(1, queue.drain(4, Long.MAX_VALUE, id -> {
            visited.add(id);
            if (id.equals(idle)) return SubscriptionWorkQueue.Result.IDLE;
            if (id.equals(removed)) return SubscriptionWorkQueue.Result.REMOVE;
            return SubscriptionWorkQueue.Result.WORKED;
        }));
        assertEquals(List.of(idle, removed, active), visited);
        visited.clear();
        queue.drain(4, Long.MAX_VALUE, id -> {
            visited.add(id);
            return SubscriptionWorkQueue.Result.IDLE;
        });
        assertEquals(List.of(idle, active), visited);
    }

    @Test
    void aFinishedScanUsesTheLastSlotWithoutBeingScheduledAgain() {
        var queue = new SubscriptionWorkQueue();
        UUID finished = new UUID(0, 1);
        UUID waiting = new UUID(0, 2);
        queue.add(finished);
        queue.add(waiting);
        assertEquals(1, queue.drain(1, Long.MAX_VALUE, id -> {
            assertEquals(finished, id);
            return SubscriptionWorkQueue.Result.FINISHED;
        }));
        assertEquals(1, queue.drain(1, Long.MAX_VALUE, id -> {
            assertEquals(waiting, id);
            return SubscriptionWorkQueue.Result.FINISHED;
        }));
        assertEquals(0, queue.drain(1, Long.MAX_VALUE, id -> {
            throw new AssertionError("Finished scan should have left the work queue");
        }));
    }
}
