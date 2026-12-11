package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.WanderText.Line;
import dev.observatory.client.WanderText.Tone;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.Preference;
import dev.observatory.model.WanderData.Rule;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Source;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WanderTextTest {
    private static final UUID COW = new UUID(1, 2);
    private static final Point START = new Point(10, 64, -5);
    private static final Rule DRY = new Rule(Source.STROLL_DRY, Sampler.LAND, 10, 7, Preference.GRASS, 1);

    private static View ready(Rule area, Rule next, List<Cell> cells, List<String> notes) {
        return new View(Status.READY, 3, 100, COW, "minecraft:cow", area, next, START, 24, 100, 0.4F, 0.5F, 0.12F, 0.02F,
                0.64F, 0.2F, 640, cells, cells.size(), notes);
    }

    private static List<String> texts(List<Line> lines) { return lines.stream().map(Line::text).toList(); }

    private static boolean has(List<Line> lines, String start, Tone tone) {
        return lines.stream().anyMatch(line -> line.text().startsWith(start) && line.tone() == tone);
    }

    @Test
    void chancesNeverRoundARealChanceToZero() {
        assertEquals("0%", WanderText.percent(0));
        assertEquals("0%", WanderText.percent(Double.NaN));
        assertEquals("under 0.1%", WanderText.percent(0.0004));
        assertEquals("4.2%", WanderText.percent(0.042));
        assertEquals("37%", WanderText.percent(0.37));
        assertEquals("over 99%", WanderText.percent(0.999));
        assertEquals("100%", WanderText.percent(1));
    }

    @Test
    void aFinishedCheckKeepsNextPickAreaPullAndCostApart() {
        // Next: 40% and 10% plus 50% staying put; pull: 64% and 16% plus 20% none. Each adds up to one.
        var cells = List.of(new Cell(12, 64, -4, WanderData.ODDS_SCALE, 16_384, 0, WanderData.CELL_WALKABLE),
                new Cell(20, 70, -9, 16_384, 0, 0, WanderData.CELL_UNREACHABLE),
                new Cell(8, 64, -5, 0, WanderData.ODDS_SCALE, 8, WanderData.CELL_WALKABLE),
                new Cell(7, 64, -5, 0, 0, 16, WanderData.CELL_WALKABLE));
        List<Line> lines = WanderText.details(ready(DRY, DRY, cells, List.of("Some draws land in chunks that aren't loaded.")));
        var text = texts(lines);
        assertTrue(has(lines, "Next pick, from where it stood at 10 64 -5", Tone.HEADING), text.toString());
        assertTrue(text.contains("Likeliest spot 40% at 12 64 -4, 1.6 times an even share. Stays put 50%."), text.toString());
        assertTrue(has(lines, "12% of next picks are spots it can't walk to", Tone.WARNING), text.toString());
        assertTrue(has(lines, "2.0% of its draws land in unloaded chunks", Tone.WARNING), text.toString());
        assertTrue(has(lines, "Area pull, over 640 standing spots", Tone.HEADING), text.toString());
        assertTrue(text.contains("Likeliest spot 64% at 8 64 -5, 1.6 times an even share."), text.toString());
        assertTrue(text.stream().anyMatch(line -> line.contains("in the checked box, 49 blocks across")), text.toString());
        assertTrue(text.contains("1 spot it can be sent to is out of its walking reach."), text.toString());
        assertTrue(text.contains("2 spots add route cost, up to 16."), text.toString());
        assertTrue(text.contains("Some draws land in chunks that aren't loaded."), text.toString());
        // The checked box is a scan limit, never described as how far the mob can wander.
        assertFalse(text.stream().anyMatch(line -> line.contains("maximum") || line.contains("wander distance")), text.toString());
    }

    @Test
    void aNextPickThatCouldNotBeDrawnSaysSoAndKeepsTheAreaPull() {
        var cells = List.of(new Cell(8, 64, -5, 0, WanderData.ODDS_SCALE, 0, WanderData.CELL_WALKABLE));
        var view = new View(Status.READY, 1, 1, COW, "minecraft:villager", new Rule(Source.VILLAGER_IDLE, Sampler.LAND, 10, 7,
                Preference.NONE, 1), null, START, 24, 100, 0, 0, 0, 0, 0.8F, 0.2F, 12, cells, 1,
                List.of("Next pick not drawn: It is walking to its workstation rather than strolling."));
        List<Line> lines = WanderText.details(view);
        var text = texts(lines);
        assertTrue(has(lines, "Not drawn", Tone.WARNING), text.toString());
        assertFalse(text.stream().anyMatch(line -> line.startsWith("Stays put") || line.contains("Stays put")), text.toString());
        assertTrue(text.contains("Likeliest spot 80% at 8 64 -5, 1.0 times an even share."), text.toString());
        assertTrue(text.contains("Next pick not drawn: It is walking to its workstation rather than strolling."), text.toString());
        assertTrue(text.contains("No standing spot in the checked area adds route cost."), text.toString());
    }

    @Test
    void aPartialRuleSaysWhatShareOfPicksItCovers() {
        var golem = new Rule(Source.GOLEM, Sampler.LAND, 10, 7, Preference.NONE, 0.3F);
        List<Line> lines = WanderText.details(ready(golem, golem, List.of(), List.of()));
        assertTrue(has(lines, "These odds cover at least 30% of its picks", Tone.WARNING), texts(lines).toString());
    }

    @Test
    void unavailableChecksExplainThemselves() {
        View unsupported = View.unavailable(Status.UNSUPPORTED, COW, "minecraft:spider", START,
                "Wander odds need vanilla ground walking, but it flies.");
        assertEquals("Wander odds not modelled for Spider", WanderText.title(unsupported, false, "Spider"));
        assertEquals(List.of(new Line("Wander odds need vanilla ground walking, but it flies.", Tone.WARNING)),
                WanderText.details(unsupported));
        assertEquals("Wander odds: asking the server…", WanderText.title(null, true, "Cow"));
        View scanning = new View(Status.SCANNING, 0, 0, COW, "minecraft:cow", DRY, DRY, START, 24, 45, 0, 0, 0, 0, 0, 0, 0,
                List.of(), 0, List.of());
        assertEquals("Wander odds: checking Cow… 45%", WanderText.title(scanning, false, "Cow"));
        assertTrue(WanderText.details(scanning).isEmpty());
    }

    @Test
    void ruleSentencesNameTheBoxAndWhyDeepGroundWins() {
        String land = WanderText.rule(DRY);
        assertTrue(land.startsWith("The stroll that avoids water: best of 10 random draws in a 21 × 15 × 21 box."), land);
        assertTrue(land.contains("deep ground catches more draws"), land);
        assertTrue(land.endsWith("It keeps a draw on grass over others, then the brightest."), land);
        String exact = WanderText.rule(new Rule(Source.STROLL, Sampler.EXACT, 10, 7, Preference.DARK, 1));
        assertTrue(exact.contains("Only draws that land on a standing spot count.") && exact.endsWith("It keeps the darkest draw."),
                exact);
        String near = WanderText.rule(new Rule(Source.VILLAGER_NEAR_PLACE, Sampler.LAND, 8, 6, Preference.NONE, 1));
        assertTrue(near.startsWith("A villager's stroll near its workstation or bell: best of 10 random draws in a 17 × 13 × 17 box."),
                near);
    }
}
