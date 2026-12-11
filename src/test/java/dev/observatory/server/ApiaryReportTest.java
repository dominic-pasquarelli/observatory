package dev.observatory.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.bees.ApiarySeed;
import dev.observatory.bees.BeeSimulation;
import dev.observatory.bees.Meadow;
import dev.observatory.flight.Airspace;
import dev.observatory.flight.FlightFlood;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Column;
import dev.observatory.model.ApiaryData.Finding;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The report keeps what is seen now apart from the model, and stays inside the protocol limits. */
class ApiaryReportTest {
    private static final int GROUND = 64;
    private static final int RADIUS = 24;

    @Test
    void seenNowComesBeforeTheModelAndHazardsAreMarked() {
        var meadow = new Meadow(RADIUS, GROUND, 16).put(0, GROUND, 0, Meadow.Block.HIVE)
                .put(3, GROUND, -3, Meadow.Block.WITHER_ROSE)
                .put(-4, GROUND, 2, Meadow.Block.CACTUS);
        for (int angle = 0; angle < 360; angle += 15) {
            double radians = Math.toRadians(angle);
            meadow.put((int) Math.round(7 * Math.cos(radians)), GROUND, (int) Math.round(7 * Math.sin(radians)),
                    Meadow.Block.FLOWER);
        }
        Airspace airspace = meadow.build();
        ApiarySeed seed = seed(false, 3);
        var reach = flood(airspace, seed);
        var result = BeeSimulation.run(airspace, seed, new BeeSimulation.Options(2, 2, 5, false, 2, 20, 160),
                Math::atan2, () -> false);
        View view = ApiaryReport.build(context(0), airspace, seed, reach, result);

        assertEquals(Status.READY, view.status());
        assertEquals(reach.reached(), view.reachCells());
        assertEquals(0, view.unknownCells());
        assertTrue(view.columns().size() <= InspectionLimits.MAX_APIARY_COLUMNS);
        assertTrue(view.columns().stream().anyMatch(Column::reachable));
        assertTrue(view.columns().stream().anyMatch(column -> column.heat() > 0), "Modelled bees spent time somewhere");
        for (Column column : view.columns()) {
            assertTrue(Math.abs(column.x()) <= RADIUS && Math.abs(column.z()) <= RADIUS, "Columns stay in the survey");
            assertTrue(column.heat() <= 15);
        }

        assertTrue(has(view, MarkerKind.WITHER_ROSE, 3, -3), "A reachable wither rose is marked");
        assertTrue(has(view, MarkerKind.CACTUS, -4, 2), "A reachable cactus is marked");
        assertTrue(view.markers().stream().anyMatch(marker -> marker.kind() == MarkerKind.FLOWER && marker.count() > 0),
                "Flowers carry how often modelled bees fed there");
        boolean seenObserved = false;
        for (Marker marker : view.markers()) {
            if (!marker.kind().modelled()) seenObserved = true;
            else assertFalse(seenObserved, "Modelled markers come first so a cap never hides them behind flowers");
        }

        boolean seenModelled = false;
        for (Finding finding : view.findings()) {
            if (finding.modelled()) seenModelled = true;
            else assertFalse(seenModelled, "Findings about what is there now come before model estimates");
        }
        assertTrue(view.findings().stream().anyMatch(finding -> !finding.modelled() && finding.text().contains("wither rose")));
        assertTrue(seenModelled, "A modelled run always reports a model finding");

        var stats = view.stats();
        assertEquals(2, stats.runs());
        assertEquals(3, stats.bees());
        assertEquals(stats.runs() * stats.bees(), stats.home() + stats.homeless() + stats.left() + stats.died());
        assertTrue(view.note().startsWith("Model: 2 runs of 2 days, 3 bees each"), view.note());
        assertTrue(view.trails().size() <= InspectionLimits.MAX_APIARY_TRAILS);
    }

    @Test
    void aBlockedFrontIsReportedWithoutAModel() {
        Airspace airspace = new Meadow(RADIUS, GROUND, 8).put(0, GROUND, 0, Meadow.Block.HIVE).build();
        ApiarySeed seed = seed(true, 0);
        View view = ApiaryReport.build(context(ApiaryData.HIVE_FRONT_BLOCKED), airspace, seed, flood(airspace, seed), null);
        assertEquals(ApiaryData.Stats.NONE, view.stats());
        assertTrue(view.findings().stream().anyMatch(finding -> !finding.modelled() && finding.text().contains("is blocked")));
        assertTrue(view.findings().stream().noneMatch(Finding::modelled), "No model ran, so nothing is an estimate");
        assertTrue(view.note().startsWith("No bees to model"), view.note());
        assertTrue(view.trails().isEmpty());
        assertTrue(view.columns().stream().allMatch(column -> column.heat() == 0));
    }

    @Test
    void aFlowerFieldStaysWithinTheMarkerLimit() {
        var meadow = new Meadow(40, GROUND, 6).put(0, GROUND, 0, Meadow.Block.HIVE);
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) if (x != 0 || z != 0) meadow.put(x, GROUND, z, Meadow.Block.FLOWER);
        }
        Airspace airspace = meadow.build();
        ApiarySeed seed = seed(false, 0);
        var context = new ApiaryReport.Context(new Point(0.5, GROUND + 0.5, 0.5), 40, List.of(hive(0)), List.of(),
                new int[] {0}, List.of(), false, 0);
        View view = ApiaryReport.build(context, airspace, seed, flood(airspace, seed), null);
        assertEquals(InspectionLimits.MAX_APIARY_MARKERS, view.markers().size());
        assertTrue(view.note().contains("more flowers aren't marked"), view.note());
        // The nearest flowers are kept when there are too many to mark.
        Marker last = view.markers().get(view.markers().size() - 1);
        assertTrue(Math.abs(last.x()) + Math.abs(last.z()) < 40, "Kept flowers are the near ones");
    }

    @Test
    void onlyFlowersBeesCanReachAreMarked() {
        var meadow = new Meadow(RADIUS, GROUND, 8).put(0, GROUND, 0, Meadow.Block.HIVE)
                .put(3, GROUND, -3, Meadow.Block.FLOWER);
        // A flower sealed in stone on every side and above it.
        for (int x = 9; x <= 11; x++) {
            for (int y = GROUND; y <= GROUND + 1; y++) {
                for (int z = 9; z <= 11; z++) meadow.put(x, y, z, Meadow.Block.STONE);
            }
        }
        meadow.put(10, GROUND, 10, Meadow.Block.FLOWER);
        Airspace airspace = meadow.build();
        ApiarySeed seed = seed(false, 0);
        View view = ApiaryReport.build(context(0), airspace, seed, flood(airspace, seed), null);
        assertTrue(has(view, MarkerKind.FLOWER, 3, -3), "A reachable flower is marked");
        assertFalse(has(view, MarkerKind.FLOWER, 10, 10), "A sealed flower isn't counted as one bees can reach");
    }

    @Test
    void heatHalvesPerStep() {
        assertEquals(0, ApiaryReport.heat(0, 100));
        assertEquals(15, ApiaryReport.heat(1024, 1024));
        assertEquals(14, ApiaryReport.heat(512, 1024));
        assertEquals(13, ApiaryReport.heat(256, 1024));
        assertEquals(1, ApiaryReport.heat(1, 1L << 40), "Any time at all stays visible");
    }

    private static boolean has(View view, MarkerKind kind, int x, int z) {
        return view.markers().stream().anyMatch(marker -> marker.kind() == kind && marker.x() == x && marker.z() == z);
    }

    private static ApiarySeed seed(boolean frontBlocked, int bees) {
        var occupants = new ArrayList<ApiarySeed.Occupant>();
        for (int index = 0; index < bees; index++) occupants.add(new ApiarySeed.Occupant(false, 500 + index * 30, 600, 10));
        var hive = new ApiarySeed.Hive(0, GROUND, 0, 0, -1, frontBlocked, false, occupants, null);
        return new ApiarySeed(List.of(hive), List.of(),
                new ApiarySeed.World(0, false, Meadow.daylightNights(), false, true));
    }

    private static FlightFlood.Reach flood(Airspace airspace, ApiarySeed seed) {
        var hive = seed.hives().get(0);
        int front = airspace.index(hive.x() + hive.frontX(), hive.y(), hive.z() + hive.frontZ());
        int[] starts = !hive.frontBlocked() && airspace.acceptedAt(front) ? new int[] {front} : new int[0];
        return FlightFlood.flood(airspace, starts, airspace.cellCount());
    }

    private static ApiaryData.Hive hive(int flags) {
        return new ApiaryData.Hive(0, GROUND, 0, 2, 3, 0, 0, ApiaryData.HIVE_CLICKED | flags);
    }

    private static ApiaryReport.Context context(int flags) {
        return new ApiaryReport.Context(new Point(0.5, GROUND + 0.5, 0.5), RADIUS, List.of(hive(flags)), List.of(),
                new int[] {0}, List.of(), false, 0);
    }
}
