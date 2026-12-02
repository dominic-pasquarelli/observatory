package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.RouteHistory;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import org.junit.jupiter.api.Test;

class RouteTextTest {
    @Test void sampleIndexFollowsTheLatestAndClampsStalePlayback() {
        assertEquals(4, RouteText.sampleIndex(-1, 5));
        assertEquals(2, RouteText.sampleIndex(2, 5));
        assertEquals(4, RouteText.sampleIndex(9, 5));
        assertEquals(-1, RouteText.sampleIndex(-1, 0));
    }

    @Test void recordingWithoutAFreshObservationOfItsTargetSaysItIsWaiting() {
        var route = new RouteHistory();
        MobView cow = TestMobs.mob(1, "Daisy").build();
        route.start(TestMobs.OVERWORLD, 0, cow);
        var other = TestMobs.mob(2, "Other").build();
        var present = text(new RouteText.Input(route, cow, true, true, -1, true, false, List.of(cow), ""));
        var absent = text(new RouteText.Input(route, cow, true, true, -1, true, false, List.of(other), ""));
        var stale = text(new RouteText.Input(route, cow, true, false, -1, true, false, List.of(cow), "Observation is stale."));
        assertFalse(present.contains("Waiting for a new observation of this mob."));
        assertTrue(absent.contains("Waiting for a new observation of this mob."));
        assertTrue(stale.contains("Waiting for a new observation of this mob."));
        assertEquals("Observation is stale.", stale.getLast());
    }

    @Test void gapIsMarkedOnTheSampleAfterABreak() {
        var route = new RouteHistory();
        MobView start = TestMobs.mob(1, "Daisy").build();
        route.start(TestMobs.OVERWORLD, 0, start);
        route.accept(TestMobs.snapshot(TestMobs.mob(2, "Other").build()));
        route.accept(new dev.observatory.model.InspectionData.Snapshot(140, 0, TestMobs.OVERWORLD, "ok", "",
                List.of(TestMobs.mob(1, "Daisy").at(2.5, 64, 0.5).build()), List.of(), null));
        var latest = text(new RouteText.Input(route, start, true, true, -1, true, false, List.of(start), ""));
        var first = text(new RouteText.Input(route, start, true, true, 0, true, false, List.of(start), ""));
        assertTrue(latest.contains("Gap before this position"));
        assertFalse(first.contains("Gap before this position"));
        assertTrue(first.stream().anyMatch(line -> line.startsWith("Sample 1 · ")));
    }

    @Test void emptyRouteSeparatesNoSelectionFromAnUnobservedOne() {
        var route = new RouteHistory();
        MobView cow = TestMobs.mob(1, "Daisy").build();
        var none = RouteText.details(new RouteText.Input(route, null, false, true, -1, true, false, List.of(), ""));
        var gone = RouteText.details(new RouteText.Input(route, null, true, true, -1, true, false, List.of(), ""));
        var seen = RouteText.details(new RouteText.Input(route, cow, true, true, -1, true, false, List.of(cow), ""));
        assertEquals("Select a mob from Nearby or with Inspect click.", none.getFirst().getString());
        assertEquals("observatory_debug.reason.unobserved",
                ((TranslatableContents) gone.getFirst().getContents()).getKey());
        assertEquals("Selected mob  Daisy", seen.getFirst().getString());
    }

    @Test void heatmapDescriptionOnlyWhenTheRouteOverlayIsOn() {
        var route = new RouteHistory();
        MobView cow = TestMobs.mob(1, "Daisy").build();
        route.start(TestMobs.OVERWORLD, 0, cow);
        assertTrue(text(new RouteText.Input(route, cow, true, true, -1, true, true, List.of(cow), "")).contains("Visit heatmap"));
        assertFalse(text(new RouteText.Input(route, cow, true, true, -1, false, true, List.of(cow), "")).contains("Visit heatmap"));
    }

    private static List<String> text(RouteText.Input input) {
        return RouteText.details(input).stream().map(Component::getString).toList();
    }
}
