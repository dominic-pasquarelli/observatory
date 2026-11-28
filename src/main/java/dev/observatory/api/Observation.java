package dev.observatory.api;

import dev.observatory.model.InspectionData.Snapshot;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable readout usable on worker threads once obtained from a game thread.
 *
 * @param source which side supplied the observations
 * @param selectedMob requested selection, or null when there is no selection
 * @param ageMillis elapsed time since the provider received or collected the snapshot
 * @param snapshot data available for this player, dimension, and sample
 */
public record Observation(Source source, UUID selectedMob, long ageMillis, Snapshot snapshot) {
    /** Version of the public observation data and JSON document, independent of the game wire protocol. */
    public static final int SCHEMA_VERSION = 1;

    public Observation {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(snapshot, "snapshot");
        if (ageMillis < 0) throw new IllegalArgumentException("ageMillis must be nonnegative");
    }

    public int schemaVersion() { return SCHEMA_VERSION; }

    public enum Source { AUTHORITATIVE, CLIENT_TRACKED }
}
