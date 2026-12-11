package dev.observatory.server;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * One low-priority daemon thread for bee and wander models, away from the server tick. Jobs receive only
 * immutable captured data. A full queue refuses new work rather than silently dropping queued
 * work, so a viewer is told the server is busy.
 */
final class ModelWorker {
    private static final int QUEUE = 4;
    private static ThreadPoolExecutor executor;

    private ModelWorker() {}

    /** Queues a job, or returns false when the queue is full. */
    static synchronized boolean submit(Runnable job) {
        if (executor == null) {
            var factory = Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("Observatory model ", 1).factory();
            executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE), factory,
                    new ThreadPoolExecutor.AbortPolicy());
        }
        try {
            executor.execute(job);
            return true;
        } catch (RejectedExecutionException busy) {
            return false;
        }
    }

    /** Stops the thread when the server stops. Running jobs see their cancellation flag. */
    static synchronized void shutdown() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
