package dev.observatory.seedmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The seed worker serves the most recently wanted tile first, never queues the same tile twice,
 * forgets the oldest wishes when full and survives a failing job.
 */
class SeedWorkerTest {
    @Test
    void newestRequestRunsFirstDuplicatesMergeAndTheOldestWishIsDropped() throws Exception {
        var order = new CopyOnWriteArrayList<String>();
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var done = new CountDownLatch(3);
        try (var worker = new SeedWorker(1, 3, Thread.ofPlatform().daemon().factory())) {
            worker.request("blocker", () -> {
                started.countDown();
                await(release);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (String key : List.of("a", "b", "c")) worker.request(key, record(order, key, done));
            // "a" again moves to the front instead of queuing twice; "d" then pushes out the back ("b").
            worker.request("a", record(order, "a-again", done));
            assertEquals(3, worker.queuedCount());
            worker.request("d", record(order, "d", done));
            assertEquals(3, worker.queuedCount());
            assertFalse(worker.pending("b"));
            assertTrue(worker.pending("blocker"));
            release.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("d", "a", "c"), order);
        }
    }

    @Test
    void aContinuationWaitsBehindNewRequestsAndAFailedJobDoesNotStopTheWorker() throws Exception {
        var order = new CopyOnWriteArrayList<String>();
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var done = new CountDownLatch(2);
        try (var worker = new SeedWorker(1, 8, Thread.ofPlatform().daemon().factory())) {
            worker.request("blocker", () -> {
                started.countDown();
                await(release);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            worker.request("broken", () -> {
                throw new IllegalStateException("worldgen failed");
            });
            worker.continueLater("slice", record(order, "slice", done));
            worker.request("fresh", record(order, "fresh", done));
            release.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("fresh", "slice"), order);
        }
    }

    @Test
    void aClosedWorkerTakesNoMoreWork() {
        var worker = new SeedWorker(1, 4, Thread.ofPlatform().daemon().factory());
        worker.close();
        assertFalse(worker.request("late", () -> {}));
        assertFalse(worker.continueLater("late", () -> {}));
    }

    private static Runnable record(List<String> order, String name, CountDownLatch done) {
        return () -> {
            order.add(name);
            done.countDown();
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
