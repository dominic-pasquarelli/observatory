package dev.observatory.model;

import static org.junit.jupiter.api.Assertions.*;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.RouteHistory.Status;
import dev.observatory.model.RouteHistory.VisitCell;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouteHistoryTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final UUID RECORDED = new UUID(0, 1);
    private static final UUID OTHER = new UUID(0, 2);

    private final RouteHistory history = new RouteHistory();

    @Test void samplesOnlyTheChosenMobAndPreservesOriginalObservations() {
        history.start(OVERWORLD, 120, mob(RECORDED, 0, "minecraft:work"));
        List<RouteHistory.Sample> beginning = history.samples();
        history.accept(snapshot(130, OVERWORLD, mob(RECORDED, 1, "minecraft:work")));
        history.accept(snapshot(140, OVERWORLD, mob(OTHER, 10, "unknown"), mob(RECORDED, 2, "minecraft:rest")));
        history.accept(snapshot(140, OVERWORLD, mob(RECORDED, 6, "minecraft:meet")));

        assertEquals(2, history.samples().size());
        assertEquals(1, beginning.size());
        assertEquals(20, history.elapsedTicks());
        assertEquals(new RouteHistory.Sample(20, new Point(2, 64, 0), "minecraft:rest", true),
                history.samples().getLast());
        assertThrows(UnsupportedOperationException.class, () -> history.samples().clear());
    }

    @Test void missingOrUnavailableObservationBreaksTheNextLineOnce() {
        history.start(OVERWORLD, 0, mob(RECORDED, 0, "unknown"));
        history.accept(snapshot(5, OVERWORLD, mob(OTHER, 8, "unknown")));
        history.accept(snapshot(10, OVERWORLD));
        assertEquals(1, history.gaps());

        history.accept(snapshot(20, OVERWORLD, mob(RECORDED, 1, "unknown")));
        assertFalse(history.samples().getLast().connectedToPrevious());
        assertEquals(1, history.gaps());

        history.accept(snapshot(40, OVERWORLD, mob(RECORDED, 2, "unknown")));
        assertTrue(history.samples().getLast().connectedToPrevious());
        history.accept(Snapshot.message("expired", "Lease expired"));
        history.accept(snapshot(60, OVERWORLD, mob(RECORDED, 3, "unknown")));
        assertFalse(history.samples().getLast().connectedToPrevious());
        assertEquals(2, history.gaps());
    }

    @Test void displacementAndLongUnobservedIntervalsBreakLines() {
        history.start(OVERWORLD, 0, mob(RECORDED, 0, "unknown"));
        history.accept(snapshot(20, OVERWORLD, mob(RECORDED, 24, "unknown")));
        assertFalse(history.samples().getLast().connectedToPrevious());

        history.accept(snapshot(240, OVERWORLD, mob(RECORDED, 25, "unknown")));
        assertFalse(history.samples().getLast().connectedToPrevious());
        assertEquals(2, history.gaps());
    }

    @Test void changingDimensionsOrReversingGameTicksStopsWithoutAppending() {
        history.start(OVERWORLD, 0, mob(RECORDED, 0, "unknown"));
        history.accept(snapshot(20, NETHER, mob(RECORDED, 1, "unknown")));
        assertEquals(Status.STOPPED, history.status());
        assertEquals(OVERWORLD, history.dimension());
        assertEquals(1, history.samples().size());

        history.start(OVERWORLD, 100, mob(RECORDED, 2, "unknown"));
        history.accept(snapshot(120, OVERWORLD, mob(RECORDED, 3, "unknown")));
        history.accept(snapshot(119, OVERWORLD, mob(RECORDED, 6, "unknown")));
        history.accept(snapshot(140, OVERWORLD, mob(RECORDED, 7, "unknown")));
        assertEquals(Status.STOPPED, history.status());
        assertEquals(2, history.samples().size());
    }

    @Test void recordingStopsAtItsTickAndSampleBudget() {
        history.start(OVERWORLD, 200, mob(RECORDED, 0, "unknown"));
        for (int tick = 10; tick <= RouteHistory.MAX_TICKS + 100; tick += 10) {
            history.accept(snapshot(200 + tick, OVERWORLD, mob(RECORDED, tick / 20.0, "unknown")));
        }
        assertEquals(Status.LIMIT_REACHED, history.status());
        assertEquals(RouteHistory.MAX_TICKS, history.elapsedTicks());
        assertEquals(RouteHistory.MAX_SAMPLES, history.samples().size());
        assertEquals(RouteHistory.MAX_TICKS, history.samples().getLast().tick());
    }

    @Test void manualStopRetainsTheTraceAndClearDropsIt() {
        history.start(OVERWORLD, 100, mob(RECORDED, 0, "unknown"));
        history.stop();
        history.accept(snapshot(120, OVERWORLD, mob(RECORDED, 1, "unknown")));
        assertEquals(Status.STOPPED, history.status());
        assertEquals(RECORDED, history.target());
        assertEquals(1, history.samples().size());

        history.clear();
        assertEquals(Status.EMPTY, history.status());
        assertNull(history.target());
        assertTrue(history.samples().isEmpty());
        assertEquals(0, history.gaps());
    }

    @Test void heatmapCountsObservedBlocksThroughThePlaybackSampleWithoutConnectingGaps() {
        history.start(OVERWORLD, 0, mob(RECORDED, new Point(-0.1, 64.7, -1.1), "unknown"));
        history.accept(snapshot(20, OVERWORLD, mob(RECORDED, new Point(-0.9, 64.9, -1.8), "unknown")));
        history.accept(snapshot(40, OVERWORLD, mob(RECORDED, new Point(-0.2, 65.3, -1.3), "unknown")));
        history.accept(snapshot(60, OVERWORLD));
        history.accept(snapshot(80, OVERWORLD, mob(RECORDED, new Point(21, 64, -2), "unknown")));

        assertEquals(64.7, history.visitHeatmap(0).cells().getFirst().highestY());
        var prefix = history.visitHeatmap(1);
        assertEquals(List.of(new VisitCell(-1, 64, -2, 2, 64.9)), prefix.cells());
        assertEquals(2, prefix.sampleCount());
        assertEquals(2, prefix.peakSamples());
        assertSame(prefix, history.visitHeatmap(1));

        var latest = history.visitHeatmap(-1);
        assertEquals(List.of(new VisitCell(-1, 64, -2, 2, 64.9), new VisitCell(-1, 65, -2, 1, 65.3),
                new VisitCell(21, 64, -2, 1, 64)), latest.cells());
        assertEquals(4, latest.sampleCount());
        assertEquals(2, latest.peakSamples());
        assertSame(latest, history.visitHeatmap(Integer.MAX_VALUE));
        assertThrows(UnsupportedOperationException.class, () -> latest.cells().clear());
    }

    @Test void replacingARecordingInvalidatesTheCachedHeatmap() {
        history.start(OVERWORLD, 0, mob(RECORDED, 2, "unknown"));
        var previous = history.visitHeatmap(-1);
        history.accept(snapshot(20, OVERWORLD, mob(RECORDED, 3, "unknown")));
        assertSame(previous, history.visitHeatmap(0));

        history.start(OVERWORLD, 60, mob(OTHER, 9, "unknown"));
        assertEquals(List.of(new VisitCell(9, 64, 0, 1, 64)), history.visitHeatmap(-1).cells());
        history.clear();
        assertTrue(history.visitHeatmap(0).cells().isEmpty());
        assertEquals(0, history.visitHeatmap(0).peakSamples());
    }

    private static Snapshot snapshot(long tick, String dimension, MobView... mobs) {
        return new Snapshot(tick, 0, dimension, "ok", "", List.of(mobs), List.of(), null);
    }

    private static MobView mob(UUID id, double x, String activity) {
        return mob(id, new Point(x, 64, 0), activity);
    }

    private static MobView mob(UUID id, Point position, String activity) {
        return new MobView(id, 1, "Test villager", "", position, activity, 0, 0,
                false, false, List.of(), List.of(), 0, List.of(), List.of(), "minecraft:villager",
                "villager", "ground", "", null, 20, 20, null, null, null, null, null, null, null);
    }
}
