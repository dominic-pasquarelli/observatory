package dev.observatory.server;

import dev.observatory.ObservatoryConfig;
import dev.observatory.api.ScanJob;
import dev.observatory.api.ScanJob.Status;
import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Server-thread registry for API jobs. Scanning is driven by the shared tick budget. */
final class ScanJobs {
    private static final Logger LOGGER = LoggerFactory.getLogger(ScanJobs.class);
    private static final int MAX_ACTIVE = 24;
    private static final int MAX_RETAINED = 64;
    private static final long TIMEOUT_TICKS = 600;
    private static final long RETENTION_TICKS = 1200;

    private final Map<UUID, Entry> jobs = new LinkedHashMap<>();
    private final Map<UUID, UUID> active = new HashMap<>();
    private final SubscriptionWorkQueue work = new SubscriptionWorkQueue();

    boolean canQueue(ServerPlayer viewer) {
        return active.size() < MAX_ACTIVE && !active.containsKey(viewer.getUUID());
    }

    UUID queue(ServerPlayer viewer, ScanRequest request, int radius, long tick) {
        if (jobs.size() >= MAX_RETAINED) evictOldestResult();
        UUID id = UUID.randomUUID();
        var job = new Entry(id, viewer, viewer.level().dimension(), request, radius, tick);
        jobs.put(id, job);
        active.put(viewer.getUUID(), id);
        work.add(id);
        return id;
    }

    Optional<ScanJob> status(ServerPlayer viewer, UUID id, long tick) {
        Entry entry = lookup(viewer, id, tick);
        return entry == null ? Optional.empty() : Optional.of(entry.snapshot());
    }

    boolean cancel(ServerPlayer viewer, UUID id, long tick) {
        Entry entry = lookup(viewer, id, tick);
        if (entry == null || entry.status.terminal()) return false;
        finish(entry, Status.CANCELLED, null, "Scan cancelled.", tick);
        return true;
    }

    private Entry lookup(ServerPlayer viewer, UUID id, long tick) {
        Entry entry = jobs.get(id);
        if (entry == null || entry.viewer != viewer) return null;
        if (!authorized(entry) || expiredResult(entry, tick)) {
            remove(id);
            return null;
        }
        expireActive(entry, tick);
        if (entry.result != null && entry.radius > ObservatoryConfig.maxRadius.get()) {
            remove(id);
            return null;
        }
        return entry;
    }

    int drain(int capacity, long deadline, long tick) {
        return work.drain(capacity, deadline, id -> advance(id, deadline, tick));
    }

    private SubscriptionWorkQueue.Result advance(UUID id, long deadline, long tick) {
        Entry entry = jobs.get(id);
        if (entry == null) return SubscriptionWorkQueue.Result.REMOVE;
        if (!authorized(entry)) {
            remove(id);
            return SubscriptionWorkQueue.Result.REMOVE;
        }
        if (expireActive(entry, tick)) return SubscriptionWorkQueue.Result.REMOVE;
        if (entry.radius > ObservatoryConfig.maxRadius.get()) {
            finish(entry, Status.FAILED, null, "The server reduced the inspection radius.", tick);
            return SubscriptionWorkQueue.Result.REMOVE;
        }

        try {
            if (entry.scanner == null) {
                entry.scanner = ScanFactory.job(entry.viewer, entry.request, entry.radius);
                entry.status = Status.RUNNING;
            }
            String reason = entry.scanner.invalidReason(entry.viewer);
            if (reason != null) {
                finish(entry, Status.FAILED, null, reason, tick);
                return SubscriptionWorkQueue.Result.FINISHED;
            }
            if (!entry.scanner.complete()) {
                entry.scanner.advance(entry.viewer.serverLevel(), deadline);
                entry.workSlices++;
            }
            entry.updatedTick = tick;
            if (entry.scanner.complete()) {
                finish(entry, Status.COMPLETED, entry.scanner.result(), "", tick);
                return SubscriptionWorkQueue.Result.FINISHED;
            }
            return SubscriptionWorkQueue.Result.WORKED;
        } catch (ScanFactory.UnavailableTarget target) {
            finish(entry, Status.FAILED, null, target.getMessage(), tick);
            return SubscriptionWorkQueue.Result.FINISHED;
        } catch (RuntimeException exception) {
            LOGGER.warn("Observatory API scan {} failed", id, exception);
            finish(entry, Status.FAILED, null, "The scan could not read the world. See the server log.", tick);
            return SubscriptionWorkQueue.Result.FINISHED;
        }
    }

    void maintain(long tick) {
        var entries = jobs.values().iterator();
        while (entries.hasNext()) {
            Entry entry = entries.next();
            if (!authorized(entry) || expiredResult(entry, tick)) {
                detach(entry);
                entries.remove();
            } else {
                expireActive(entry, tick);
            }
        }
    }

    void removeViewer(UUID viewer) {
        jobs.values().removeIf(entry -> {
            if (!entry.viewer.getUUID().equals(viewer)) return false;
            detach(entry);
            return true;
        });
    }

    void clear() {
        jobs.clear();
        active.clear();
        work.clear();
    }

    private static boolean authorized(Entry entry) {
        return entry.dimension.equals(entry.viewer.level().dimension())
                && SubscriptionService.canReadJob(entry.viewer, entry.request);
    }

    private static boolean expiredResult(Entry entry, long tick) {
        return entry.status.terminal() && tick - entry.updatedTick >= RETENTION_TICKS;
    }

    private boolean expireActive(Entry entry, long tick) {
        if (entry.status.terminal() || tick - entry.submittedTick < TIMEOUT_TICKS) return false;
        finish(entry, Status.FAILED, null, "The scan timed out.", tick);
        return true;
    }

    private void evictOldestResult() {
        var oldest = jobs.values().stream().filter(entry -> entry.status.terminal())
                .min(java.util.Comparator.comparingLong(entry -> entry.updatedTick)).orElseThrow();
        remove(oldest.id);
    }

    private void finish(Entry entry, Status status, ScanResult result, String message, long tick) {
        entry.status = status;
        entry.updatedTick = tick;
        entry.result = result;
        entry.message = message;
        entry.scanner = null;
        detach(entry);
    }

    private void remove(UUID id) {
        Entry entry = jobs.remove(id);
        if (entry != null) detach(entry);
    }

    private void detach(Entry entry) {
        active.remove(entry.viewer.getUUID(), entry.id);
        work.remove(entry.id);
    }

    private static final class Entry {
        private final UUID id;
        private final ServerPlayer viewer;
        private final ResourceKey<Level> dimension;
        private final ScanRequest request;
        private final int radius;
        private final long submittedTick;
        private long updatedTick;
        private Status status = Status.QUEUED;
        private int workSlices;
        private String message = "";
        private ScanFactory.JobScan scanner;
        private ScanResult result;

        private Entry(UUID id, ServerPlayer viewer, ResourceKey<Level> dimension, ScanRequest request,
                int radius, long tick) {
            this.id = id;
            this.viewer = viewer;
            this.dimension = dimension;
            this.request = request;
            this.radius = radius;
            submittedTick = tick;
            updatedTick = tick;
        }

        private ScanJob snapshot() {
            return new ScanJob(id, request, dimension.location().toString(), status, submittedTick,
                    updatedTick, workSlices, Optional.ofNullable(result), message);
        }
    }
}
