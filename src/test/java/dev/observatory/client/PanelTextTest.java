package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.observatory.model.InspectionData.Point;
import org.junit.jupiter.api.Test;

class PanelTextTest {
    @Test void clockStartsAtSixAndWrapsAroundTheDayInBothDirections() {
        assertEquals("06:00", PanelText.clock(0));
        assertEquals("00:00", PanelText.clock(18000));
        assertEquals("05:59", PanelText.clock(23999));
        assertEquals("06:00", PanelText.clock(24000));
        assertEquals("05:00", PanelText.clock(-1000));
    }

    @Test void durationTruncatesPartialSecondsAndSwitchesToMinutes() {
        assertEquals("0s", PanelText.duration(19));
        assertEquals("59s", PanelText.duration(1199));
        assertEquals("1m 0s", PanelText.duration(1219));
        assertEquals("5m 0s", PanelText.duration(6000));
    }

    @Test void titleCaseDropsTheNamespaceAndNamesBlankKeysUnknown() {
        assertEquals("Iron golem", PanelText.titleCase("minecraft:iron_golem"));
        assertEquals("Work", PanelText.titleCase("WORK"));
        assertEquals("Unknown", PanelText.titleCase(""));
        assertEquals("Unknown", PanelText.titleCase("minecraft:"));
    }

    @Test void coordinatesFloorNegativeFractionsToTheContainingBlock() {
        assertEquals("-1, 64, -2", PanelText.coords(new Point(-0.25, 64.9, -1.01)));
        assertEquals("0, -64, 0", PanelText.coords(new Point(0.99, -63.5, 0)));
    }
}
