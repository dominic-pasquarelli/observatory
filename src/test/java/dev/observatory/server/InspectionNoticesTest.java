package dev.observatory.server;

import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InspectionNoticesTest {
    @Test
    void repeatedNoticeIsNotDuplicated() {
        String once = InspectionNotices.join(null, "World layer expired.");
        assertEquals(once, InspectionNotices.join(once, "World layer expired."));
    }

    @Test
    void combinedMessageStaysWithinProtocolLimit() {
        var snapshot = new Snapshot(1, 1, "minecraft:overworld", "ok", "x".repeat(InspectionLimits.MAX_TEXT),
                List.of(), List.of(), null);
        var noticed = InspectionNotices.withNotice(snapshot, "Terrain estimate expired. Scan again to refresh it.");
        assertTrue(noticed.message().length() <= InspectionLimits.MAX_TEXT);
        assertSame(snapshot, InspectionNotices.withNotice(snapshot, " "));
    }
}
