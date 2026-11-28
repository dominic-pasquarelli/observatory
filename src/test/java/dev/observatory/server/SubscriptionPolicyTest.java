package dev.observatory.server;

import dev.observatory.model.InspectionData.WorldLayer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SubscriptionPolicyTest {
    @Test
    void defaultAccessRequiresOperatorOrIntegratedWorldOwnership() {
        assertFalse(SubscriptionPolicy.mayInspect(false, false, false));
        assertTrue(SubscriptionPolicy.mayInspect(true, false, false));
        assertTrue(SubscriptionPolicy.mayInspect(false, true, false));
        assertTrue(SubscriptionPolicy.mayInspect(false, false, true));
    }

    @Test
    void seedDerivedOverlayRequiresSeparatePermission() {
        assertTrue(SubscriptionPolicy.mayInspectWorld(WorldLayer.CHUNKS, false, false));
        assertTrue(SubscriptionPolicy.mayInspectWorld(WorldLayer.SKY_LIGHT, false, false));
        assertFalse(SubscriptionPolicy.mayInspectWorld(WorldLayer.SLIME_CHUNKS, false, false));
        assertTrue(SubscriptionPolicy.mayInspectWorld(WorldLayer.SLIME_CHUNKS, true, false));
        assertTrue(SubscriptionPolicy.mayInspectWorld(WorldLayer.SLIME_CHUNKS, false, true));
    }

    @Test
    void configuredMaximumNarrowsClientRequestsWithoutIntegerOverflow() {
        assertEquals(24, SubscriptionPolicy.boundedRadius(Integer.MAX_VALUE, 24));
        assertEquals(8, SubscriptionPolicy.boundedRadius(Integer.MIN_VALUE, 24));
        assertEquals(64, SubscriptionPolicy.boundedRadius(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(8, SubscriptionPolicy.boundedRadius(64, Integer.MIN_VALUE));
        assertEquals(16, SubscriptionPolicy.boundedRadius(16, 24));
    }

    @Test
    void leasesExpireAtTheBoundaryAndOnClockReset() {
        assertFalse(SubscriptionPolicy.expired(1_599, 1_000));
        assertTrue(SubscriptionPolicy.expired(1_600, 1_000));
        assertTrue(SubscriptionPolicy.expired(999, 1_000));
        assertTrue(SubscriptionPolicy.expired(Long.MAX_VALUE, Long.MIN_VALUE + 1));
        assertFalse(SubscriptionPolicy.expired(Long.MAX_VALUE, Long.MAX_VALUE - 599));
    }

    @Test
    void renewalCannotBypassRateLimitWithSameTickOrClockRewind() {
        assertTrue(SubscriptionPolicy.mayRenew(0, Long.MIN_VALUE));
        assertTrue(SubscriptionPolicy.mayRenew(Long.MIN_VALUE, Long.MIN_VALUE));
        assertFalse(SubscriptionPolicy.mayRenew(100, 100));
        assertFalse(SubscriptionPolicy.mayRenew(104, 100));
        assertTrue(SubscriptionPolicy.mayRenew(105, 100));
        assertFalse(SubscriptionPolicy.mayRenew(99, 100));
        assertFalse(SubscriptionPolicy.mayRenew(Long.MAX_VALUE, Long.MAX_VALUE - 4));
        assertTrue(SubscriptionPolicy.mayRenew(Long.MAX_VALUE, Long.MIN_VALUE + 1));
    }
}
