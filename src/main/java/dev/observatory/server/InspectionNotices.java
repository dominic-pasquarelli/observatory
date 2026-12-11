package dev.observatory.server;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;

/**
 * Short explanations attached to an outgoing snapshot, such as why an overlay was cleared.
 *
 * <p>Kept on the server side so the published model records stay free of protocol limits.
 */
final class InspectionNotices {
    private InspectionNotices() {}

    /** Joins two notices, keeping both within the protocol's text limit. */
    static String join(String existing, String added) {
        if (added == null || added.isBlank()) return existing;
        if (existing == null || existing.isBlank()) return InspectionLimits.text(added);
        if (existing.contains(added)) return existing;
        return InspectionLimits.text(existing + " " + added);
    }

    /** Appends a notice to the snapshot's message within the text limit. */
    static Snapshot withNotice(Snapshot snapshot, String notice) {
        if (notice == null || notice.isBlank()) return snapshot;
        return new Snapshot(snapshot.gameTick(), snapshot.dayTime(), snapshot.dimension(), snapshot.status(),
                join(snapshot.message(), notice), snapshot.mobs(), snapshot.pois(), snapshot.scan(),
                snapshot.world(), snapshot.enclosure(), snapshot.apiary(), snapshot.village(), snapshot.wander());
    }

    /** Places an explanation ahead of the scan's existing note within the text limit. */
    static AreaScan withNotePrefix(AreaScan scan, String prefix) {
        if (scan == null || prefix == null || prefix.isBlank()) return scan;
        return new AreaScan(scan.mob(), scan.origin(), scan.radius(), scan.tiles(), scan.truncated(),
                InspectionLimits.text(prefix + " " + scan.note()), scan.mode(), scan.complete(),
                scan.comparisonAvailable(), scan.connected(), scan.additional(), scan.gates());
    }
}
