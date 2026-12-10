package dev.observatory.seedmap;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;

/**
 * A small bounded work queue for worldgen predictions, run on low-priority daemon threads away from the server tick
 * and the HTTP listener.
 *
 * <p>Jobs carry a key. Asking again for a key that is already queued moves it to the front instead of queueing a
 * second copy, so whatever the browser shows now runs first. A key that is running is not queued again. When the
 * queue is full the job at the back, the one nobody has asked for longest, is dropped; asking for it later queues it
 * afresh. A job can also continue itself at the back, letting other views take their turn between its slices.
 */
public final class SeedWorker implements AutoCloseable {
    private final int capacity;
    private final ArrayDeque<Object> order = new ArrayDeque<>();
    private final Map<Object, Runnable> queued = new HashMap<>();
    // How many threads run each key: a job that queues its own continuation can be picked up by another
    // thread before the first has finished returning.
    private final Map<Object, Integer> running = new HashMap<>();
    private final Thread[] threads;
    private boolean closed;

    public SeedWorker(String name, int threads, int capacity) {
        this(threads, capacity, Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name(name, 1).factory());
    }

    SeedWorker(int threads, int capacity, ThreadFactory factory) {
        if (threads < 1 || capacity < 1) throw new IllegalArgumentException("A worker needs a thread and capacity");
        this.capacity = capacity;
        this.threads = new Thread[threads];
        for (int index = 0; index < threads; index++) {
            this.threads[index] = factory.newThread(this::loop);
            this.threads[index].start();
        }
    }

    /** Queues or promotes {@code key} to run next. Returns false once closed. */
    public boolean request(Object key, Runnable job) { return enqueue(key, job, true); }

    /** Queues {@code key} at the back, for a job continuing after its slice. Returns false once closed. */
    public boolean continueLater(Object key, Runnable job) { return enqueue(key, job, false); }

    /** Whether {@code key} is queued or running. */
    public synchronized boolean pending(Object key) { return queued.containsKey(key) || running.containsKey(key); }

    public synchronized int queuedCount() { return order.size(); }

    private synchronized boolean enqueue(Object key, Runnable job, boolean front) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(job, "job");
        if (closed) return false;
        if (queued.containsKey(key)) {
            if (front) {
                order.remove(key);
                order.addFirst(key);
            }
            return true;
        }
        if (running.containsKey(key) && front) return true;
        while (order.size() >= capacity) queued.remove(order.removeLast());
        queued.put(key, job);
        if (front) order.addFirst(key);
        else order.addLast(key);
        notifyAll();
        return true;
    }

    private void loop() {
        while (true) {
            Object key;
            Runnable job;
            synchronized (this) {
                while (!closed && order.isEmpty()) {
                    try {
                        wait();
                    } catch (InterruptedException interrupted) {
                        if (closed) return;
                    }
                }
                if (closed) return;
                key = order.removeFirst();
                job = queued.remove(key);
                running.merge(key, 1, Integer::sum);
            }
            try {
                job.run();
            } catch (RuntimeException | LinkageError failure) {
                // A job records its own failure for the browser; one bad tile must not stop the worker.
            } finally {
                synchronized (this) {
                    running.computeIfPresent(key, (ignored, count) -> count > 1 ? count - 1 : null);
                }
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            order.clear();
            queued.clear();
            notifyAll();
        }
        for (Thread thread : threads) thread.interrupt();
    }
}
