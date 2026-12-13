package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.HudLegend.Entry;
import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import java.util.List;
import org.junit.jupiter.api.Test;

class HudLegendTest {
    private static WorldOverlay overlay(WorldLayer layer, List<WorldTile> tiles, List<StructureBox> structures) {
        return new WorldOverlay(layer, new Point(0, 64, 0), 24, tiles, true, "", 1, 0, null, structures, null);
    }

    private static List<String> labels(HudLegend.Block block) { return block.entries().stream().map(Entry::label).toList(); }

    @Test void aWorldLegendNamesOnlyTheValuesInTheScanInLegendOrder() {
        var block = HudLegend.world(overlay(WorldLayer.HOSTILE_SPAWN,
                List.of(new WorldTile(0, 64, 0, 2), new WorldTile(1, 64, 0, 3), new WorldTile(2, 64, 0, 2)), List.of()));
        assertEquals("Hostile spawn", block.title());
        assertEquals(List.of("Candidate", "Too bright"), labels(block));
        assertEquals(OverlayRenderer.worldColor(WorldLayer.HOSTILE_SPAWN, 3), block.entries().getFirst().rgb());
    }

    @Test void lightLayersShowTheScaleAndUnknownOnlyWhenSampled() {
        var known = HudLegend.world(overlay(WorldLayer.BLOCK_LIGHT, List.of(new WorldTile(0, 64, 0, 7)), List.of()));
        assertEquals(List.of("0 · Dark", "8 · Medium", "15 · Bright"), labels(known));
        var unknown = HudLegend.world(overlay(WorldLayer.BLOCK_LIGHT, List.of(new WorldTile(0, 64, 0, 16)), List.of()));
        assertEquals("Unknown", labels(unknown).getLast());
    }

    @Test void structuresNameOnlyTheBoxKindsReturned() {
        var bounds = new BlockBounds(0, 60, 0, 8, 70, 8);
        var block = HudLegend.world(overlay(WorldLayer.STRUCTURES, List.of(),
                List.of(new StructureBox("minecraft:village_plains", bounds, false))));
        assertEquals(List.of("Structure bounds"), labels(block));
        assertTrue(HudLegend.world(overlay(WorldLayer.STRUCTURES, List.of(), List.of())).entries().isEmpty());
    }

    @Test void wanderLegendFollowsTheHeatLayerAndTheReachMarks() {
        assertEquals(List.of("Small route cost", "Large route cost"),
                labels(HudLegend.wander("Farmer", WanderClient.Layer.COST, false)));
        var odds = HudLegend.wander("Farmer", WanderClient.Layer.NEXT, true);
        assertEquals(4, odds.entries().size());
        assertTrue(odds.title().endsWith("Farmer"));
        assertTrue(HudLegend.wander("", WanderClient.Layer.OFF, false).entries().isEmpty());
        assertEquals(1, HudLegend.wander("", WanderClient.Layer.OFF, true).entries().size());
    }

    @Test void terrainNamesGateSurfacesOnlyForAGateComparison() {
        assertEquals(3, HudLegend.terrain(false).entries().size());
        assertTrue(labels(HudLegend.terrain(true)).contains("Added with gates open"));
    }
}
