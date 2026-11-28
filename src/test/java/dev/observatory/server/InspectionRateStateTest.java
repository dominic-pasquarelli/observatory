package dev.observatory.server;

import org.junit.jupiter.api.Test;

import static dev.observatory.model.InspectionData.ScanMode.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InspectionRateStateTest {
    @Test
    void repeatedStopStartCannotBypassQuerySnapshotOrScanCooldowns() {
        var rates = new InspectionRateState();
        UUID selected = new UUID(0, 1);
        rates.offer(0, 16, selected, CURRENT);
        assertEquals(CURRENT, rates.poll(0).scan());
        assertTrue(rates.snapshotDue(0));
        rates.snapshotSent(0, 10);

        for (int tick = 1; tick < 5; tick++) {
            rates.pause(tick);
            rates.offer(tick, 24, selected, CURRENT);
            assertNull(rates.poll(tick), "Stop/start must preserve the query apply cooldown");
            assertFalse(rates.snapshotDue(tick), "Stop/start must preserve the snapshot cooldown");
        }
        assertEquals(NONE, rates.poll(5).scan(), "The queued query can apply while its scan waits");
        rates.pause(6);
        rates.offer(6, 32, selected, CURRENT);
        assertNull(rates.poll(9));
        assertFalse(rates.snapshotDue(9));
        assertEquals(NONE, rates.poll(10).scan());
        assertTrue(rates.snapshotDue(10));
        rates.snapshotSent(10, 10);
        assertEquals(CURRENT, rates.poll(20).scan(), "Scan intent should execute when the original cooldown ends");
    }

    @Test
    void pauseCancelsPendingScanWithoutResettingTheLastScanTime() {
        var rates = new InspectionRateState();
        UUID selected = new UUID(0, 1);
        rates.offer(0, 16, selected, CURRENT);
        assertEquals(CURRENT, rates.poll(0).scan());
        rates.offer(1, 16, selected, CURRENT);
        rates.pause(2);
        rates.offer(3, 16, selected, NONE);
        assertNull(rates.poll(4));
        assertEquals(NONE, rates.poll(5).scan(), "A plain resume must not restore a cancelled scan intent");
        assertNull(rates.poll(20), "Cancelled work must not restart by itself");
    }

    @Test
    void pausedViewerStateExpiresAfterTheLeaseAndSnapshotAdditionDoesNotOverflow() {
        var rates = new InspectionRateState();
        rates.pause(100);
        assertFalse(rates.expired(699));
        assertTrue(rates.expired(700));
        rates.snapshotSent(Long.MAX_VALUE - 4, 10);
        assertFalse(rates.snapshotDue(Long.MAX_VALUE - 1));
        assertTrue(rates.snapshotDue(Long.MAX_VALUE));
    }
}
