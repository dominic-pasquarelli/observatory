package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class HullCapturePlanTest {
    private static final int INTERVAL = 100;

    @Test
    void capturesOnlyWhileAClientRecentlyAskedForHulls() {
        var plan = new HullCapturePlan<String>();
        assertFalse(plan.wanted(0));
        plan.requested(1_000);
        assertTrue(plan.wanted(1_000 + HullCapturePlan.DEMAND_NANOS - 1));
        assertFalse(plan.wanted(1_000 + HullCapturePlan.DEMAND_NANOS));
        plan.requested(5_000_000_000L);
        assertTrue(plan.wanted(5_000_000_000L + 1));
    }

    @Test
    void oversizedHullsAreRetriedLessOftenUntilTheyFit() {
        var plan = new HullCapturePlan<String>();
        long tick = 0;
        assertTrue(plan.due("ship", tick));
        // Each oversized result doubles the wait, up to the cap.
        int[] expected = {2, 4, 8, 16, 32, 32};
        for (int backoff : expected) {
            plan.record("ship", tick, INTERVAL, true);
            assertEquals(backoff, plan.backoff("ship"));
            assertFalse(plan.due("ship", tick + (long) INTERVAL * backoff - 1));
            tick += (long) INTERVAL * backoff;
            assertTrue(plan.due("ship", tick));
        }
        assertEquals(HullCapturePlan.MAX_BACKOFF, plan.backoff("ship"));

        // Once the hull fits again it returns to the configured interval.
        plan.record("ship", tick, INTERVAL, false);
        assertEquals(1, plan.backoff("ship"));
        assertFalse(plan.due("ship", tick + INTERVAL - 1));
        assertTrue(plan.due("ship", tick + INTERVAL));
    }

    @Test
    void forgetsDepartedCraftSoAReturningCraftIsCapturedPromptly() {
        var plan = new HullCapturePlan<String>();
        plan.record("ship", 0, INTERVAL, true);
        plan.record("other", 0, INTERVAL, false);
        plan.retain(List.of("other"));
        assertTrue(plan.due("ship", 1));
        assertEquals(1, plan.backoff("ship"));
        assertFalse(plan.due("other", 1));
    }
}
