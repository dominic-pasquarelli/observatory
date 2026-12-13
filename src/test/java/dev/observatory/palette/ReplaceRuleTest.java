package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class ReplaceRuleTest {
    private static final Set<String> PLAN = Set.of("minecraft:andesite", "minecraft:tuff");

    @Test void theFirstBlockBrokenBecomesTheTarget() {
        var first = ReplaceRule.FRESH.decide("minecraft:stone", PLAN);
        assertTrue(first.replace());
        assertEquals("minecraft:stone", first.next().target());
        assertTrue(first.next().decide("minecraft:stone", PLAN).replace());
    }

    @Test void otherBlocksBrokenOnTheWayLeaveAGap() {
        var rule = new ReplaceRule("minecraft:stone");
        var ore = rule.decide("minecraft:coal_ore", PLAN);
        assertFalse(ore.replace());
        assertEquals(rule, ore.next(), "an ore does not take over as the target");
    }

    @Test void thePlansOwnBlocksAreAlwaysRefilledWithoutBecomingTheTarget() {
        var first = ReplaceRule.FRESH.decide("minecraft:tuff", PLAN);
        assertTrue(first.replace());
        assertEquals(ReplaceRule.FRESH, first.next());
        assertTrue(new ReplaceRule("minecraft:stone").decide("minecraft:andesite", PLAN).replace());
    }
}
