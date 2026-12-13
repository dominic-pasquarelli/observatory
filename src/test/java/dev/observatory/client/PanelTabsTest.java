package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.api.ObservatoryPanel.Tab;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

class PanelTabsTest {
    private static final Path LANG = Path.of("src/main/resources/assets/observatory_debug/lang/en_us.json");

    @Test void everyTabIsShownOnceAndNumberedInDisplayOrder() {
        assertEquals(EnumSet.allOf(Tab.class), EnumSet.copyOf(PanelTabs.ORDER));
        assertEquals(Tab.values().length, PanelTabs.ORDER.size());
        for (int number = 1; number <= PanelTabs.ORDER.size(); number++) {
            Tab tab = PanelTabs.byNumber(number);
            assertEquals(PanelTabs.ORDER.get(number - 1), tab);
            assertEquals(number, PanelTabs.numberOf(tab));
        }
    }

    @Test void numberKeysOutsideTheTabsOpenNothing() {
        assertNull(PanelTabs.byNumber(0));
        assertNull(PanelTabs.byNumber(PanelTabs.ORDER.size() + 1));
    }

    @Test void steppingWrapsAtBothEndsOfTheDisplayOrder() {
        Tab first = PanelTabs.ORDER.getFirst(), last = PanelTabs.ORDER.getLast();
        assertEquals(first, PanelTabs.step(last, 1));
        assertEquals(last, PanelTabs.step(first, -1));
        assertEquals(PanelTabs.ORDER.get(1), PanelTabs.step(first, 1));
    }

    /** These keys are assembled from a prefix, so the scan in {@link LangKeysTest} cannot see them. */
    @Test void everyGroupAndTabPurposeIsTranslated() throws IOException {
        JsonObject lang = JsonParser.parseString(Files.readString(LANG)).getAsJsonObject();
        for (PanelTabs.Group group : PanelTabs.GROUPS) {
            String key = ((TranslatableContents) group.title().getContents()).getKey();
            assertTrue(lang.has(key), key);
        }
        for (Tab tab : Tab.values()) {
            String key = ((TranslatableContents) PanelTabs.purpose(tab).getContents()).getKey();
            assertTrue(lang.has(key), key);
        }
    }
}
