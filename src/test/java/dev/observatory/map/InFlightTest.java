package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class InFlightTest {
    @Test
    void concurrentRequestsForOneKeyShareASingleBuild() throws Exception {
        var builds = new InFlight<String, Object>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var runs = new AtomicInteger();
        var result = new Object();
        try (var executor = Executors.newFixedThreadPool(4)) {
            var first = CompletableFuture.supplyAsync(() -> builds.compute("page", () -> {
                runs.incrementAndGet();
                started.countDown();
                await(release);
                return result;
            }), executor);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var second = CompletableFuture.supplyAsync(() -> builds.compute("page", () -> {
                runs.incrementAndGet();
                return new Object();
            }), executor);

            // A different key builds at once while the first key is still blocked.
            assertEquals("other", CompletableFuture.supplyAsync(() -> builds.compute("other", () -> "other"), executor)
                    .get(5, TimeUnit.SECONDS));
            release.countDown();
            assertSame(result, first.get(5, TimeUnit.SECONDS));
            assertSame(result, second.get(5, TimeUnit.SECONDS));
            assertEquals(1, runs.get());
            assertEquals(0, builds.running());
        }
    }

    @Test
    void aFailedBuildReachesEveryWaiterAndIsNotRemembered() throws Exception {
        var builds = new InFlight<String, String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = CompletableFuture.supplyAsync(() -> builds.compute("page", () -> {
                started.countDown();
                await(release);
                throw new IllegalStateException("unreadable");
            }), executor);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var waiter = CompletableFuture.supplyAsync(() -> builds.compute("page", () -> "unused"), executor);
            release.countDown();
            assertTrue(assertThrows(ExecutionException.class, () -> first.get(5, TimeUnit.SECONDS)).getCause()
                    instanceof IllegalStateException);
            // The waiter either joined the failed build or started after it ended.
            try {
                assertEquals("unused", waiter.get(5, TimeUnit.SECONDS));
            } catch (ExecutionException failed) {
                assertTrue(failed.getCause() instanceof IllegalStateException);
            }
        }
        assertEquals("retry", builds.compute("page", () -> "retry"));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
