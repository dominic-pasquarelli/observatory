package dev.observatory.server;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InspectionRequestBufferTest {
    @Test
    void requestArrivingAtFourServerTicksSurvivesUntilTheFiveTickApplyBoundary() {
        var buffer = new InspectionRequestBuffer();
        UUID first = new UUID(0, 1);
        UUID latest = new UUID(0, 2);
        buffer.offer(16, first, false);
        assertEquals(first, buffer.poll(0).selected());
        // Eight client ticks can be only four server ticks on a 10 TPS server.
        buffer.offer(24, latest, false);
        assertNull(buffer.poll(4));
        assertTrue(buffer.ready(5));
        var applied = buffer.poll(5);
        assertEquals(latest, applied.selected());
        assertEquals(24, applied.radius());
        assertNull(buffer.poll(10));
    }

    @Test
    void scanDuringCooldownRemainsPendingAcrossOrdinaryKeepalives() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        buffer.offer(16, selected, true);
        assertTrue(buffer.poll(0).scan());
        buffer.offer(16, selected, true);
        assertNull(buffer.poll(5));
        buffer.offer(16, selected, false);
        assertNull(buffer.poll(19));
        assertTrue(buffer.ready(20));
        assertTrue(buffer.poll(20).scan());
        assertNull(buffer.poll(40));
    }

    @Test
    void latestRadiusAndSelectionWinAndScanDoesNotLeakToAnotherVillager() {
        var buffer = new InspectionRequestBuffer();
        UUID first = new UUID(0, 1);
        UUID second = new UUID(0, 2);
        buffer.offer(16, first, true);
        assertTrue(buffer.poll(0).scan());
        buffer.offer(20, first, true);
        buffer.offer(24, second, false);
        buffer.offer(32, second, false);
        var applied = buffer.poll(5);
        assertEquals(second, applied.selected());
        assertEquals(32, applied.radius());
        assertFalse(applied.scan());
        assertNull(buffer.poll(20));
    }

    @Test
    void sameSelectionRadiusUpdateKeepsItsScanIntentUntilCooldownElapses() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        buffer.offer(16, selected, true);
        assertTrue(buffer.poll(0).scan());
        buffer.offer(24, selected, true);
        var update = buffer.poll(5);
        assertEquals(24, update.radius());
        assertFalse(update.scan());
        buffer.offer(32, selected, false);
        assertEquals(32, buffer.poll(10).radius());
        assertTrue(buffer.poll(20).scan());
    }

    @Test
    void cancellationOrDimensionResetRemovesPendingAndAppliedStateImmediately() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        buffer.offer(16, selected, true);
        buffer.poll(0);
        buffer.offer(24, selected, true);
        buffer.cancelPending();
        assertFalse(buffer.ready(20));
        assertNull(buffer.poll(20));
        buffer.offer(8, null, false);
        var fresh = buffer.poll(21);
        assertNull(fresh.selected());
        assertFalse(fresh.scan());
    }
}
