package dev.observatory.api;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One immutable view of a server scan. Times use server-session scheduler ticks.
 * Work slices count scheduled advances. The sample becomes available on completion.
 */
public record ScanJob(UUID id, ScanRequest request, String dimension, Status status,
        long submittedTick, long updatedTick, int workSlices, Optional<ScanResult> result, String message) {
    public ScanJob {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(message, "message");
        if ((status == Status.COMPLETED) != result.isPresent()) {
            throw new IllegalArgumentException("Only a completed job has a result");
        }
    }

    public enum Status {
        QUEUED, RUNNING, COMPLETED, CANCELLED, FAILED;

        public boolean terminal() {
            return this == COMPLETED || this == CANCELLED || this == FAILED;
        }
    }
}
