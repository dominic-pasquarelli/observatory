package dev.observatory.map;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * Shares one running computation per key among concurrent callers.
 *
 * <p>Callers asking for a key that is already being built wait for that result instead of repeating the work, and
 * builds for different keys never wait for each other. Nothing is cached after a build finishes, so the owner keeps
 * its own bounded cache and checks it before calling {@link #compute}.
 */
final class InFlight<K, V> {
    private final ConcurrentHashMap<K, CompletableFuture<V>> running = new ConcurrentHashMap<>();

    V compute(K key, Supplier<V> builder) {
        var mine = new CompletableFuture<V>();
        var existing = running.putIfAbsent(key, mine);
        if (existing != null) return await(existing);
        try {
            V value = builder.get();
            mine.complete(value);
            return value;
        } catch (RuntimeException | Error failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            running.remove(key, mine);
        }
    }

    int running() { return running.size(); }

    private static <V> V await(CompletableFuture<V> future) {
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Interrupted while waiting for a shared build");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failed.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(failed.getCause());
        }
    }
}
