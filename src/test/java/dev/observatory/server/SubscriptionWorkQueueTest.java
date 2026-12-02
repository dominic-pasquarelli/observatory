package dev.observatory.server;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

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

    @Test
    void oneItemCannotTakeTheWholeBudget() {
        var queue = new SubscriptionWorkQueue();
        for (int index = 0; index < 4; index++) queue.add(java.util.UUID.randomUUID());
        long start = System.nanoTime();
        long deadline = start + 40_000_000L;
        var slices = new java.util.ArrayList<Long>();
        queue.drain(16, deadline, (id, slice) -> {
            slices.add(slice);
            return SubscriptionWorkQueue.Result.WORKED;
        });
        assertEquals(4, slices.size());
        assertTrue(slices.getFirst() < start + 20_000_000L,
                "The first of four items should get roughly a quarter of the time, not all of it");
        assertTrue(slices.stream().allMatch(slice -> slice <= deadline), "No slice may pass the tick deadline");
        assertEquals(deadline, slices.getLast(), "Time the earlier items leave unused passes to the last item");
    }
}
