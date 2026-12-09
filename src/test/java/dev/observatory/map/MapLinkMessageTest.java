package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.map.MapLinkMessage.Line;
import dev.observatory.map.MapLinkMessage.Link;
import java.util.List;
import org.junit.jupiter.api.Test;

class MapLinkMessageTest {
    private static final String VIEW = "http://127.0.0.1:8214/#key=view-key";
    private static final String EDIT = VIEW + "&manage=edit-key";

    /** Everything a reader or a log could see: the text and every link target. */
    private static String everything(List<Line> lines) {
        StringBuilder text = new StringBuilder();
        for (Line line : lines) {
            text.append(line.text()).append('\n');
            if (line.link() != null) text.append(line.link().url()).append('\n');
        }
        return text.toString();
    }

    @Test void aPlayerAlwaysGetsEditingAndTheConsoleOnlyWhenItAsks() {
        assertTrue(MapLinkMessage.editing(true, false));
        assertTrue(MapLinkMessage.editing(true, true));
        assertFalse(MapLinkMessage.editing(false, false));
        assertTrue(MapLinkMessage.editing(false, true));
    }

    @Test void aPlayerOpensTheMapWithEditingAndCanCopyAViewOnlyLink() {
        List<Line> lines = MapLinkMessage.lines(VIEW, EDIT, true, true, false, 8214);
        assertEquals(2, lines.size(), "no port forwarding note in singleplayer");
        assertEquals("Observatory World Map " + EDIT, lines.get(0).text());
        assertEquals(new Link(EDIT, EDIT, false, "Open the map with editing"), lines.get(0).link());
        assertTrue(lines.get(1).text().contains("can edit waypoints, routes and airships"));
        assertTrue(lines.get(1).text().endsWith("copy the view-only link."));
        // The link to share is the view-only one; the management key is only in the link that opens the map.
        assertEquals(new Link("view-only link", VIEW, true, "Copy a link that can only view the map"), lines.get(1).link());
        assertFalse(lines.get(1).text().contains("edit-key"));
    }

    @Test void theConsoleStartKeepsTheManagementKeyOutOfItsOutput() {
        List<Line> lines = MapLinkMessage.lines(VIEW, EDIT, false, false, true, 8214);
        assertEquals("Observatory World Map " + VIEW, lines.get(0).text());
        assertEquals(VIEW, lines.get(0).link().url());
        assertEquals("For editing, run observatory_map manage.", lines.get(1).text());
        assertTrue(lines.get(2).text().contains("forward server loopback port 8214"));
        assertFalse(everything(lines).contains("edit-key"), "routine console output never holds the management key");
    }

    @Test void theConsoleGetsTheManagementLinkOnRequest() {
        List<Line> lines = MapLinkMessage.lines(VIEW, EDIT, true, false, true, 8214);
        assertEquals("Observatory World Map " + EDIT, lines.get(0).text());
        assertTrue(lines.get(1).text().endsWith("Use observatory_map link for a view-only link."));
        assertNull(lines.get(1).link(), "the console can't copy, so there is no copy action");
        assertEquals(3, lines.size());
    }
}
