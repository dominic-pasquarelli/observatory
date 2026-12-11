package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.ApiaryText.Line;
import dev.observatory.client.ApiaryText.Tone;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Finding;
import dev.observatory.model.ApiaryData.Hive;
import dev.observatory.model.ApiaryData.Stats;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.Point;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApiaryTextTest {
    private static final Point ANCHOR = new Point(0.5, 64.5, 0.5);

    @Test
    void progressAndUnavailableStatesSayWhatIsHappening() {
        assertEquals("Pick a beehive or bee nest", ApiaryText.title(null, false, false));
        assertEquals("Asking the server to check this hive…", ApiaryText.title(null, true, true));
        assertTrue(ApiaryText.title(null, false, true).contains("Rescan"));
        var scanning = new View(Status.SCANNING, ANCHOR, 32, 40, "", 1, 0, List.of(), List.of(), List.of(), List.of(),
                List.of(), Stats.NONE, List.of(), 0, 0);
        assertEquals("Reading the terrain… 40%", ApiaryText.title(scanning, false, true));
        assertNull(ApiaryText.summary(scanning), "No model headline before the model has run");
        var modded = View.message(Status.UNSUPPORTED, ANCHOR, "This hive comes from a mod.");
        assertEquals(new Line("This hive comes from a mod.", Tone.WARNING), ApiaryText.summary(modded));
    }

    @Test
    void theHeadlineIsLabelledAsAModelAndCountsLosses() {
        var stats = new Stats(8, 3, 3, 20, 2, 1, 1, 14, 160, 12, 0, 2, 35, 120);
        View view = ready(stats, List.of(new Finding(false, "1 wither rose can be reached."),
                new Finding(true, "Bees forgot their hive 12 times.")));
        assertEquals("Beehive · 2 hives · 3 bees", ApiaryText.title(view, false, true));
        Line summary = ApiaryText.summary(view);
        assertEquals("Model · 8 runs × 3 bees: 20 of 24 home after 3 days · 3 lost · 1 died", summary.text());
        assertEquals(Tone.LOSS, summary.tone());

        List<Line> lines = ApiaryText.details(view);
        assertEquals("Now: 1 wither rose can be reached.", lines.get(0).text());
        assertEquals("Model: Bees forgot their hive 12 times.", lines.get(1).text());
        assertEquals(Tone.MODEL, lines.get(1).tone());
        assertTrue(lines.stream().anyMatch(line -> line.text().contains("isn't a limit on how far a bee can fly")),
                "The survey radius must not read as a maximum flight distance");
        assertTrue(lines.stream().anyMatch(line -> line.text().contains("not a recording")));
        assertTrue(lines.stream().anyMatch(line -> line.text().startsWith("Nest 5 64 0") && line.tone() == Tone.WARNING),
                "A hive with a blocked front stands out");
    }

    @Test
    void noLossesReadAsGoodAndEmptyModelsSaySo() {
        View calm = ready(new Stats(4, 3, 3, 12, 0, 0, 0, 9, 80, 0, 0, 0, 0, 0), List.of());
        assertEquals(Tone.GOOD, ApiaryText.summary(calm).tone());
        assertEquals("Model · 4 runs × 3 bees: 12 of 12 home after 3 days", ApiaryText.summary(calm).text());
        View empty = ready(Stats.NONE, List.of());
        assertTrue(ApiaryText.summary(empty).text().startsWith("No bees to model"));
    }

    @Test
    void countsAreWorded() {
        assertEquals("1 day", ApiaryText.count(1, "day"));
        assertEquals("3 days", ApiaryText.count(3, "day"));
        assertEquals("2 honey deliveries", ApiaryText.count(2, "honey delivery"));
    }

    private static View ready(Stats stats, List<Finding> findings) {
        var hives = List.of(new Hive(0, 64, 0, 2, 2, 1, 3, ApiaryData.HIVE_CLICKED),
                new Hive(5, 64, 0, 0, 0, 0, 0, ApiaryData.HIVE_NEST | ApiaryData.HIVE_FRONT_BLOCKED));
        var bees = List.of(new ApiaryData.Bee(new Point(1.5, 65, 1.5), 0, 10, ApiaryData.BEE_NECTAR));
        return new View(Status.READY, ANCHOR, 32, 100, "Model: 8 runs of 3 days, 3 bees each.", 2, 100, hives, bees,
                List.of(), List.of(), List.of(), stats, findings, 9000, 0);
    }
}
