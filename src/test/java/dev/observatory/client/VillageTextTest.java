package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.VillageText.Line;
import dev.observatory.client.VillageText.Tone;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Finding;
import dev.observatory.model.VillageData.Marker;
import dev.observatory.model.VillageData.MarkerKind;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Span;
import dev.observatory.model.VillageData.Stats;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import dev.observatory.village.VillageWords;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VillageTextTest {
    private static final Point BELL = new Point(8.5, 64, 8.5);
    /** The vanilla adult villager schedule as the server sends it, midnight wrap folded. */
    private static final List<Span> VANILLA = List.of(new Span(10, Activity.IDLE), new Span(2000, Activity.WORK),
            new Span(9000, Activity.MEET), new Span(11000, Activity.IDLE), new Span(12000, Activity.REST));

    @Test
    void progressAndUnavailableStatesSayWhatIsHappening() {
        assertEquals("Pick a bell or select a villager", VillageText.title(null, false, false, Scope.VILLAGE));
        assertEquals("Asking the server to check this village…", VillageText.title(null, true, true, Scope.VILLAGE));
        assertEquals("Asking the server to check this villager…", VillageText.title(null, true, true, Scope.VILLAGER));
        assertTrue(VillageText.title(null, false, true, Scope.VILLAGE).contains("Rescan"));
        View routing = new View(Status.ROUTING, Scope.VILLAGE, BELL, 48, 70, "", 1, 0, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), Stats.NONE, List.of(), 0, 0);
        assertEquals("Planning routes… 70%", VillageText.title(routing, false, true, Scope.VILLAGE));
        assertNull(VillageText.summary(routing), "No route headline before routes are planned");
        View gone = View.message(Status.UNKNOWN, Scope.VILLAGE, BELL, "That bell isn't loaded.");
        assertEquals(new Line("That bell isn't loaded.", Tone.WARNING), VillageText.summary(gone));
    }

    @Test
    void theClockFollowsMinecraftsDay() {
        assertEquals("06:00", VillageWords.clock(0));
        assertEquals("06:00", VillageWords.clock(10));
        assertEquals("08:00", VillageWords.clock(2000));
        assertEquals("12:00", VillageWords.clock(6000));
        assertEquals("18:00", VillageWords.clock(12000));
        assertEquals("00:00", VillageWords.clock(18000));
        assertEquals("05:30", VillageWords.clock(23500));
        assertEquals("06:00", VillageWords.clock(24000), "A day wraps");
    }

    @Test
    void routesSayHowTheyEndAndShortOnesStandOut() {
        View view = village();
        assertEquals("Bell at 8 64 8 · 2 villagers · 2 beds", VillageText.title(view, false, true, Scope.VILLAGE));
        Line summary = VillageText.summary(view);
        assertEquals("Planned routes: 4 of 6 arrive · 1 falls short · 1 too far to plan", summary.text());
        assertEquals(Tone.SHORT, summary.tone());

        List<Line> lines = VillageText.details(view);
        assertEquals("1 villager can't walk to its bed.", lines.getFirst().text(), "Findings come first");
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("The farmer at 3 64 3 (selected)")));
        assertTrue(lines.stream().anyMatch(line -> line.text()
                        .equals("  Now work · idle 06:00, work 08:00, meet 15:00, idle 17:00, rest 18:00")),
                "The schedule reads as clock times");
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("  Bed 2 64 2: arrives") && line.tone() == Tone.GOOD));
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("  Bed 20 64 20: stops 7 blocks short in 2 searches")
                && line.tone() == Tone.SHORT));
        assertTrue(lines.stream().anyMatch(line -> line.text().startsWith("  Meeting bell 8 64 8: too far to plan")
                && line.tone() == Tone.WARNING));
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("  Day: bed → workstation arrives · workstation → bed arrives")),
                "Day routes follow the schedule's order");
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("  No workstation in the check.")),
                "An adult with no workstation says so");
        assertTrue(lines.stream().anyMatch(line -> line.text().contains("not recordings")),
                "Planned routes must not read as recordings");
    }

    @Test
    void theCheckedBoxIsNotAWanderLimit() {
        List<Line> lines = VillageText.details(village());
        assertTrue(lines.stream().anyMatch(line -> line.text()
                .equals("1,200 standing spots connect to the bell and the villagers within the checked 97×97 box; "
                        + "the nearest 2 are drawn.")));
        assertTrue(lines.stream().anyMatch(line -> line.text().equals("Walkable ground leaves the box at 1 marked spot.")));
        assertTrue(lines.stream().anyMatch(line -> line.text().contains("not how far villagers wander")),
                "The box must not read as a maximum wander distance");
        assertTrue(lines.stream().anyMatch(line -> line.text().startsWith("No walkable spot is close enough to use the bed at 20 64 20")
                && line.tone() == Tone.SHORT));
    }

    @Test
    void moddedVillagersAreShownAsUnsupported() {
        var modded = new Resident(UUID.randomUUID(), "", "somemod:alchemist", new Point(1, 64, 1), -1, -1, -1, -1,
                Activity.OTHER, VillageData.RESIDENT_UNSUPPORTED);
        View view = new View(Status.READY, Scope.VILLAGER, BELL, 48, 100, "", 1, 0, List.of(), List.of(modded), List.of(),
                List.of(), List.of(), List.of(), new Stats(1, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), List.of(), 0, 0);
        List<Line> lines = VillageText.details(view);
        assertTrue(lines.stream().anyMatch(line -> line.text().contains("Modded villager: its walking isn't planned")));
        assertFalse(lines.stream().anyMatch(line -> line.text().contains("No bed in the check")),
                "No vanilla expectations for a villager that isn't planned");
        assertEquals("No routes to plan: no villager here remembers a place in the check.", VillageText.summary(view).text());
    }

    @Test
    void stripsJoinNeighboursAlongXOnly() {
        var strips = TileStrips.of(List.of(new BlockPoint(2, 64, 0), new BlockPoint(0, 64, 0), new BlockPoint(1, 64, 0),
                new BlockPoint(1, 64, 0), new BlockPoint(4, 64, 0), new BlockPoint(1, 65, 0), new BlockPoint(1, 64, 1)));
        assertEquals(List.of(new TileStrips.Strip(0, 2, 64, 0), new TileStrips.Strip(4, 4, 64, 0),
                new TileStrips.Strip(1, 1, 64, 1), new TileStrips.Strip(1, 1, 65, 0)), strips);
        assertEquals(List.of(), TileStrips.of(List.of()));
    }

    /**
     * A farmer whose routes arrive, selected, and an unemployed villager whose bed route falls
     * short and whose bell is too far.
     */
    private static View village() {
        var farmer = new Resident(UUID.randomUUID(), "", "minecraft:farmer", new Point(3.5, 64, 3.5), 0, 2, 3, 0,
                Activity.WORK, VillageData.RESIDENT_SELECTED);
        var stuck = new Resident(UUID.randomUUID(), "", "minecraft:none", new Point(30.5, 64, 30.5), 1, -1, 3, 0,
                Activity.IDLE, 0);
        List<Poi> pois = List.of(
                new Poi(2, 64, 2, PoiKind.BED, "minecraft:home", 0, VillageData.POI_CLAIMED_HERE),
                new Poi(20, 64, 20, PoiKind.BED, "minecraft:home", 0, VillageData.POI_CLAIMED_HERE | VillageData.POI_UNREACHED),
                new Poi(5, 64, 2, PoiKind.JOB, "minecraft:farmer", 0, VillageData.POI_CLAIMED_HERE),
                new Poi(8, 64, 8, PoiKind.BELL, "minecraft:meeting", 30, VillageData.POI_CLICKED | VillageData.POI_CLAIMED_HERE));
        var path = List.of(new BlockPoint(3, 64, 3), new BlockPoint(2, 64, 3));
        List<Route> routes = List.of(
                new Route(0, null, Purpose.HOME, Outcome.REACHED, 0, 1, path),
                new Route(0, null, Purpose.WORK, Outcome.CLOSE, 1, 1, path),
                new Route(0, Purpose.HOME, Purpose.WORK, Outcome.REACHED, 0, 1, path),
                new Route(0, Purpose.WORK, Purpose.HOME, Outcome.REACHED, 0, 1, path),
                new Route(1, null, Purpose.HOME, Outcome.SHORT, 7, 2, path),
                new Route(1, null, Purpose.MEET, Outcome.TOO_FAR, 120, 0, List.of()));
        var stats = new Stats(2, 0, 0, 2, 0, 1, 0, 1, 3, 1, 1, 1, 0);
        return new View(Status.READY, Scope.VILLAGE, BELL, 48, 100, "Village check: 2 villagers, 6 planned routes.", 1, 0,
                List.of(VANILLA), List.of(farmer, stuck), pois, routes, path, List.of(new Marker(40, 64, 8, MarkerKind.EXIT)),
                stats, List.of(new Finding(VillageData.Level.WARNING, "1 villager can't walk to its bed.")), 1200, 0);
    }
}
