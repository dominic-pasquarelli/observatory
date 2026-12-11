package dev.observatory.server;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.VillageData;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.EnclosureRequest;
import org.junit.jupiter.api.Test;

import static dev.observatory.model.InspectionData.ScanMode.*;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InspectionRequestBufferTest {
    @Test
    void newerEnclosureIntentSurvivesKeepalivesAndClearDoesNotCancelWorldScan() {
        var buffer = new InspectionRequestBuffer();
        var pen = new EnclosureRequest(0, 64, -5, 2, 1, false);
        var next = new EnclosureRequest(3, 64, -5, 4, 2, false);
        var clear = new EnclosureRequest(0, 0, 0, -1, 3, true);
        var light = new WorldRequest(WorldLayer.BLOCK_LIGHT, 0, 4);
        buffer.offer(16, null, NONE, null, pen);
        assertEquals(pen, buffer.poll(0).enclosure());
        buffer.offer(16, null, NONE, light, pen);
        buffer.offer(16, null, NONE, null, next);
        buffer.offer(16, null, NONE);
        assertNull(buffer.poll(19));
        var both = buffer.poll(20);
        assertEquals(next, both.enclosure());
        assertEquals(light, both.world());
        buffer.offer(16, null, NONE, light, pen);
        buffer.offer(16, null, NONE, null, clear);
        assertEquals(clear, buffer.poll(25).enclosure());
        var retained = buffer.poll(40);
        assertNull(retained.enclosure());
        assertEquals(light, retained.world());
    }

    @Test
    void beeChecksStartAtMostEveryFiveSecondsWhileClearsAreImmediate() {
        var buffer = new InspectionRequestBuffer();
        var first = new ApiaryData.Request(0, 64, 0, 1, false, false);
        var older = new ApiaryData.Request(0, 64, 0, 2, false, false);
        var latest = new ApiaryData.Request(4, 64, 0, 3, false, true);
        buffer.offer(16, null, NONE, null, null, first);
        assertEquals(first, buffer.poll(0).apiary());
        buffer.offer(16, null, NONE, null, null, older);
        buffer.offer(16, null, NONE, null, null, latest);
        buffer.offer(16, null, NONE);
        assertNull(buffer.poll(InspectionRequestBuffer.APIARY_INTERVAL_TICKS - 1),
                "A second check must wait out the interval, held through keepalives");
        assertEquals(latest, buffer.poll(InspectionRequestBuffer.APIARY_INTERVAL_TICKS).apiary(),
                "The newest pick replaces a held one");

        long start = InspectionRequestBuffer.APIARY_INTERVAL_TICKS;
        var clear = ApiaryData.Request.clearing(4);
        buffer.offer(16, null, NONE, null, null, new ApiaryData.Request(0, 64, 0, 5, false, false));
        buffer.offer(16, null, NONE, null, null, clear);
        assertEquals(clear, buffer.poll(start + 5).apiary(), "Clearing never waits and drops the held pick");
        var again = new ApiaryData.Request(0, 64, 0, 6, false, false);
        buffer.offer(16, null, NONE, null, null, again);
        assertNull(buffer.poll(start + 50), "A clear must not restart the interval early");
        assertEquals(again, buffer.poll(start + InspectionRequestBuffer.APIARY_INTERVAL_TICKS).apiary());
    }

    @Test
    void villageChecksAreThrottledApartFromBeeChecks() {
        var buffer = new InspectionRequestBuffer();
        var bee = new ApiaryData.Request(0, 64, 0, 1, false, false);
        var bell = VillageData.Request.bell(10, 64, 10, 2);
        buffer.offer(16, null, NONE, null, null, bee, bell);
        var first = buffer.poll(0);
        assertEquals(bee, first.apiary());
        assertEquals(bell, first.village(), "A bee check doesn't hold back a village check");
        var villager = VillageData.Request.villager(new UUID(3, 4), 3);
        buffer.offer(16, null, NONE, null, null, null, villager);
        buffer.offer(16, null, NONE);
        assertNull(buffer.poll(InspectionRequestBuffer.VILLAGE_INTERVAL_TICKS - 1),
                "A second village check waits out the interval, held through keepalives");
        assertEquals(villager, buffer.poll(InspectionRequestBuffer.VILLAGE_INTERVAL_TICKS).village());
        var clear = VillageData.Request.clearing(5);
        buffer.offer(16, null, NONE, null, null, null, VillageData.Request.bell(0, 64, 0, 4));
        buffer.offer(16, null, NONE, null, null, null, clear);
        assertEquals(clear, buffer.poll(InspectionRequestBuffer.VILLAGE_INTERVAL_TICKS + 5).village(),
                "Clearing never waits and drops the held pick");
    }

    @Test
    void worldIntentSurvivesKeepalivesAndCanRunWithMobScan() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        var spawn = new WorldRequest(WorldLayer.HOSTILE_SPAWN, -3, 7);
        buffer.offer(16, selected, CURRENT);
        buffer.poll(0);
        buffer.offer(16, selected, OPEN_GATES, spawn);
        buffer.offer(16, selected, NONE);
        assertNull(buffer.poll(19));
        var both = buffer.poll(20);
        assertEquals(OPEN_GATES, both.scan());
        assertEquals(spawn, both.world());
        assertNull(buffer.poll(40));
    }

    @Test
    void clearSupersedesDeferredWorldIntentWithoutConsumingScanCooldown() {
        var buffer = new InspectionRequestBuffer();
        var light = new WorldRequest(WorldLayer.BLOCK_LIGHT, 0, 7);
        var clear = new WorldRequest(WorldLayer.NONE, 0, 9);
        buffer.offer(16, null, NONE, light);
        buffer.poll(0);
        buffer.offer(16, null, NONE, new WorldRequest(WorldLayer.CHUNKS, 0, 8));
        buffer.offer(16, null, NONE, clear);
        assertEquals(clear, buffer.poll(5).world());
        assertNull(buffer.poll(20));
        buffer.offer(16, null, NONE, light);
        assertEquals(light, buffer.poll(20).world());
    }
    @Test
    void requestArrivingAtFourServerTicksSurvivesUntilTheFiveTickApplyBoundary() {
        var buffer = new InspectionRequestBuffer();
        UUID first = new UUID(0, 1);
        UUID latest = new UUID(0, 2);
        buffer.offer(16, first, NONE);
        assertEquals(first, buffer.poll(0).selected());
        // Eight client ticks can be only four server ticks on a 10 TPS server.
        buffer.offer(24, latest, NONE);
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
        buffer.offer(16, selected, CURRENT);
        assertEquals(CURRENT, buffer.poll(0).scan());
        buffer.offer(16, selected, OPEN_GATES);
        assertNull(buffer.poll(5));
        buffer.offer(16, selected, NONE);
        assertNull(buffer.poll(19));
        assertTrue(buffer.ready(20));
        assertEquals(OPEN_GATES, buffer.poll(20).scan());
        assertNull(buffer.poll(40));
    }

    @Test
    void latestRadiusAndSelectionWinAndScanDoesNotLeakToAnotherVillager() {
        var buffer = new InspectionRequestBuffer();
        UUID first = new UUID(0, 1);
        UUID second = new UUID(0, 2);
        buffer.offer(16, first, CURRENT);
        assertEquals(CURRENT, buffer.poll(0).scan());
        buffer.offer(20, first, CURRENT);
        buffer.offer(24, second, NONE);
        buffer.offer(32, second, NONE);
        var applied = buffer.poll(5);
        assertEquals(second, applied.selected());
        assertEquals(32, applied.radius());
        assertEquals(NONE, applied.scan());
        assertNull(buffer.poll(20));
    }

    @Test
    void sameSelectionRadiusUpdateKeepsItsScanIntentUntilCooldownElapses() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        buffer.offer(16, selected, CURRENT);
        assertEquals(CURRENT, buffer.poll(0).scan());
        buffer.offer(24, selected, CURRENT);
        var update = buffer.poll(5);
        assertEquals(24, update.radius());
        assertEquals(NONE, update.scan());
        buffer.offer(32, selected, NONE);
        assertEquals(32, buffer.poll(10).radius());
        assertEquals(CURRENT, buffer.poll(20).scan());
    }

    @Test
    void cancellationOrDimensionResetRemovesPendingAndAppliedStateImmediately() {
        var buffer = new InspectionRequestBuffer();
        UUID selected = new UUID(0, 1);
        buffer.offer(16, selected, CURRENT);
        buffer.poll(0);
        buffer.offer(24, selected, CURRENT);
        buffer.cancelPending();
        assertFalse(buffer.ready(20));
        assertNull(buffer.poll(20));
        buffer.offer(8, null, NONE);
        var fresh = buffer.poll(21);
        assertNull(fresh.selected());
        assertEquals(NONE, fresh.scan());
    }
}
