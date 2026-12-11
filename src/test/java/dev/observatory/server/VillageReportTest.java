package dev.observatory.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Finding;
import dev.observatory.model.VillageData.Level;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Findings name what the check saw and planned, in the villagers' own terms, within the protocol limits. */
class VillageReportTest {
    private static final Point ANCHOR = new Point(0.5, 64.5, 0.5);
    private static final List<Poi> POIS = List.of(
            new Poi(0, 64, 0, PoiKind.BELL, "minecraft:meeting", 30, VillageData.POI_CLICKED),
            new Poi(5, 64, 5, PoiKind.BED, "minecraft:home", 0, VillageData.POI_CLAIMED_HERE),
            new Poi(-6, 64, 2, PoiKind.JOB, "minecraft:farmer", 0, VillageData.POI_CLAIMED_HERE),
            new Poi(9, 64, -9, PoiKind.BED, "minecraft:home", 1, VillageData.POI_UNREACHED));

    @Test
    void aShortRouteNamesTheVillagerWhereItStopsAndWhatItCosts() {
        var residents = List.of(farmer(), nitwit());
        var routes = List.of(
                route(0, null, Purpose.HOME, Outcome.REACHED, 1),
                route(0, null, Purpose.WORK, Outcome.SHORT, 7),
                route(0, Purpose.HOME, Purpose.WORK, Outcome.SHORT, 7),
                route(1, null, Purpose.MEET, Outcome.CLOSE, 5));
        View view = VillageReport.build(context(residents, routes, 0, true));
        assertEquals(Status.READY, view.status());
        List<String> lines = view.findings().stream().map(Finding::text).toList();
        assertTrue(lines.getFirst().startsWith("1 villager can't walk to its workstation: the route from the farmer at 1 64 1"
                + " stops 7 blocks short at 3 64 3."), lines.getFirst());
        assertTrue(lines.getFirst().contains("gives its workstation up after 60 seconds"), lines.getFirst());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("1 route between places through the day falls short:"
                + " from bed to workstation")), lines.toString());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("1 free bed has no standing spot")), lines.toString());
        assertTrue(lines.stream().noneMatch(line -> line.contains("no workstation")),
                "A nitwit never takes a workstation, so it isn't counted as missing one: " + lines);
        assertTrue(lines.stream().anyMatch(line -> line.equals("1 villager has no bed; 1 free bed is in the check.")),
                lines.toString());
        assertEquals(1, view.stats().reached());
        assertEquals(1, view.stats().close());
        assertEquals(2, view.stats().fellShort());
        assertEquals(2, view.stats().beds());
        assertEquals(1, view.stats().freeBeds());
    }

    @Test
    void exitsAreNeverCalledAWanderLimit() {
        View view = VillageReport.build(context(List.of(farmer()), List.of(route(0, null, Purpose.HOME, Outcome.REACHED, 0)),
                12, true));
        String exits = view.findings().stream().map(Finding::text).filter(line -> line.startsWith("Walkable ground"))
                .findFirst().orElseThrow();
        assertEquals("Walkable ground leaves the checked 97×97 box in 12 places (marked). Villagers can walk on from there;"
                + " the box is not how far they wander.", exits);
    }

    @Test
    void farPlacesUnknownChunksAndUnfinishedAreasAreSaidPlainly() {
        var routes = List.of(route(0, null, Purpose.HOME, Outcome.TOO_FAR, 170), route(0, null, Purpose.WORK, Outcome.UNKNOWN, 0));
        View view = VillageReport.build(context(List.of(farmer()), routes, 0, false));
        List<String> lines = view.findings().stream().map(Finding::text).toList();
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("1 place is too far to walk straight to, such as the bed of"
                + " the farmer at 1 64 1.")), lines.toString());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("The walk area passed 65,536 standing spots")), lines.toString());
        assertTrue(lines.stream().noneMatch(line -> line.startsWith("Every planned route arrives")),
                "No all-clear while a route's answer is unknown or unplanned");
    }

    @Test
    void anAllClearOnlyWhenEveryRouteArrives() {
        var routes = List.of(route(0, null, Purpose.HOME, Outcome.REACHED, 0), route(0, null, Purpose.WORK, Outcome.CLOSE, 1));
        View view = VillageReport.build(context(List.of(farmer()), routes, 12, true));
        List<Level> levels = view.findings().stream().map(Finding::level).toList();
        Finding clear = view.findings().stream().filter(finding -> finding.text().startsWith("Every planned route arrives"))
                .findFirst().orElseThrow();
        assertEquals(Level.GOOD, clear.level());
        assertEquals(Level.NOTE, levels.getLast(), "Where ground leaves the box is context, not a warning");
        assertEquals(levels.stream().sorted().toList(), levels, "Warnings first, then the all-clear, then notes");
    }

    @Test
    void warningsComeFirst() {
        var routes = List.of(route(0, null, Purpose.HOME, Outcome.SHORT, 5));
        View view = VillageReport.build(context(List.of(farmer()), routes, 12, true));
        assertEquals(Level.WARNING, view.findings().getFirst().level());
        assertTrue(view.findings().getFirst().text().startsWith("1 villager can't walk to its bed"));
        assertEquals(Level.NOTE, view.findings().getLast().level());
    }

    @Test
    void findingsStayInsideTheProtocol() {
        var residents = new ArrayList<Resident>();
        var routes = new ArrayList<Route>();
        for (int index = 0; index < InspectionLimits.MAX_VILLAGE_RESIDENTS; index++) {
            residents.add(new Resident(new UUID(0, index), "N".repeat(300), "minecraft:" + "x".repeat(300), new Point(index, 64, 0),
                    -1, -1, -1, -1, Activity.OTHER, index % 2 == 0 ? VillageData.RESIDENT_UNSUPPORTED : 0));
            for (Purpose purpose : Purpose.values()) routes.add(route(index, null, purpose, Outcome.SHORT, 9));
        }
        View view = VillageReport.build(context(residents, routes, 999, false));
        assertTrue(view.findings().size() <= InspectionLimits.MAX_VILLAGE_FINDINGS);
        for (Finding finding : view.findings()) assertTrue(finding.text().length() <= InspectionLimits.MAX_TEXT);
        assertTrue(view.note().length() <= InspectionLimits.MAX_TEXT);
    }

    private static Resident farmer() {
        return new Resident(new UUID(1, 1), "", "minecraft:farmer", new Point(1.5, 64, 1.5), 1, 2, 0, 0, Activity.WORK, 0);
    }

    private static Resident nitwit() {
        return new Resident(new UUID(1, 2), "", "minecraft:nitwit", new Point(-3.5, 64, 4.5), -1, -1, 0, 0, Activity.IDLE, 0);
    }

    private static Route route(int resident, Purpose from, Purpose to, Outcome outcome, int gap) {
        var nodes = outcome == Outcome.NO_ROUTE ? List.<BlockPoint>of()
                : List.of(new BlockPoint(1, 64, 1), new BlockPoint(2, 64, 2), new BlockPoint(3, 64, 3));
        return new Route(resident, from, to, outcome, gap, 1, nodes);
    }

    private static VillageReport.Context context(List<Resident> residents, List<Route> routes, int exits, boolean complete) {
        var cells = List.of(new BlockPoint(0, 64, 1), new BlockPoint(1, 64, 1));
        return new VillageReport.Context(Scope.VILLAGE, ANCHOR, 48, List.of(), residents, POIS, routes, cells, List.of(),
                cells.size(), exits, complete, false, 0, List.of());
    }
}
