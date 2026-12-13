package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import java.util.List;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class WorldLegendTextTest {
    private static final Snapshot WAITING = Snapshot.message("waiting", "Waiting for server data.");

    @Test void lightSummaryIgnoresUnknownReadings() {
        int[] counts = new int[WorldLegendText.VALUE_COUNT];
        assertEquals("No light readings available", WorldLegendText.lightSummary(counts));
        counts[16] = 9;
        assertEquals("No light readings available", WorldLegendText.lightSummary(counts));
        counts[7] = 2;
        assertEquals("Light level 7 · 0 dark cells", WorldLegendText.lightSummary(counts));
        counts[0] = 3;
        counts[15] = 1;
        assertEquals("Light range 0–15 · 3 dark cells", WorldLegendText.lightSummary(counts));
    }

    @Test void tileCountsSkipValuesOutsideTheLegend() {
        var world = overlay(WorldLayer.BLOCK_LIGHT, true, new WorldTile(0, 64, 0, 3), new WorldTile(1, 64, 0, -1),
                new WorldTile(2, 64, 0, 99), new WorldTile(3, 64, 0, 3));
        int[] counts = WorldLegendText.tileCounts(world);
        assertEquals(2, counts[3]);
        assertEquals(2, java.util.Arrays.stream(counts).sum());
    }

    @Test void clientViewOnlyExplainsWhyScansAreUnavailable() {
        var lines = text(new WorldLegendText.Input(true, "Install a compatible Observatory version on the server.",
                WAITING, WorldLayer.NONE, 0, WorldLayer.HOSTILE_SPAWN, 0, false, true, null));
        assertEquals(List.of("Install a compatible Observatory version on the server."), lines);
    }

    @Test void overlayForAnotherLayerIsNotShownAsTheActiveResult() {
        var world = overlay(WorldLayer.BLOCK_LIGHT, true, new WorldTile(0, 64, 0, 7));
        var lines = text(input(WorldLayer.SKY_LIGHT, WorldLayer.SKY_LIGHT, world, true));
        assertEquals("Sample unavailable. Run another scan.", lines.getFirst());
        assertFalse(lines.stream().anyMatch(line -> line.startsWith("Light level")));
    }

    @Test void staleResultHidesCountsButKeepsTheLegend() {
        var world = overlay(WorldLayer.CHUNKS, true, new WorldTile(0, 64, 0, 3));
        var fresh = text(input(WorldLayer.CHUNKS, WorldLayer.CHUNKS, world, true));
        var stale = text(input(WorldLayer.CHUNKS, WorldLayer.CHUNKS, world, false));
        assertTrue(fresh.contains("■ Entity ticking · 1"));
        assertTrue(stale.contains("■ Entity ticking"));
        assertFalse(stale.stream().anyMatch(line -> line.contains("chunks sampled")));
    }

    @Test void changedDraftAsksForAnotherScan() {
        var world = overlay(WorldLayer.HOSTILE_SPAWN, true, new WorldTile(0, 64, 0, 3));
        var lines = text(input(WorldLayer.HOSTILE_SPAWN, WorldLayer.BLOCK_LIGHT, world, true));
        assertTrue(lines.contains("Scan again to apply the selected layer or Y offset."));
        assertTrue(lines.contains("Hostile spawn"), "The legend follows the active result, not the draft");
    }

    @Test void completeOverlayWithOnlyANoteStopsAfterTheNote() {
        var world = new WorldOverlay(WorldLayer.HOSTILE_SPAWN, new Point(0, 64, 0), 24, List.of(), true,
                "Spawning is disabled by a game rule.");
        var lines = text(input(WorldLayer.HOSTILE_SPAWN, WorldLayer.HOSTILE_SPAWN, world, true));
        assertEquals(2, lines.size());
        assertEquals("Spawning is disabled by a game rule.", lines.getLast());
    }

    @Test void golemDraftNamesTheVillagerOrAsksForOne() {
        var none = text(new WorldLegendText.Input(false, "", snapshot(null), WorldLayer.NONE, 0,
                WorldLayer.GOLEM_SPAWN, 0, false, true, null));
        var chosen = text(new WorldLegendText.Input(false, "", snapshot(null), WorldLayer.NONE, 0,
                WorldLayer.GOLEM_SPAWN, 0, false, true, "Clerk"));
        assertTrue(none.contains("Select a nearby villager to enable this scan."));
        assertTrue(chosen.contains("Y offset is relative to Clerk's feet."));
    }

    @Test void spawnerDraftSaysWhichSpawnerIsChecked() {
        var nearest = text(new WorldLegendText.Input(false, "", snapshot(null), WorldLayer.NONE, 0,
                WorldLayer.SPAWNER, 0, false, true, null, null, SpawnerClient.Heights.ALL, null));
        assertTrue(nearest.contains("Checks the nearest loaded monster spawner, or the one you click in Inspect mode."));
        assertFalse(nearest.stream().anyMatch(line -> line.contains("Y offset")),
                "The spawner check covers every feet height, so it has no Y offset: " + nearest);

        var target = new dev.observatory.model.InspectionData.BlockPoint(-12, 31, 208);
        var chosen = text(new WorldLegendText.Input(false, "", snapshot(null), WorldLayer.NONE, 0,
                WorldLayer.SPAWNER, 0, false, true, null, target, SpawnerClient.Heights.ALL, null));
        assertTrue(chosen.stream().anyMatch(line -> line.startsWith("Checking the spawner you chose at -12, 31, 208.")), "" + chosen);
        assertFalse(chosen.stream().anyMatch(line -> line.contains("nearest loaded")),
                "A chosen spawner is never described as the nearest: " + chosen);

        var pending = text(new WorldLegendText.Input(false, "", snapshot(null), WorldLayer.SPAWNER, 0,
                WorldLayer.SPAWNER, 0, true, true, null, target, SpawnerClient.Heights.ALL, null));
        assertEquals("Scanning Mob spawner at -12, 31, 208…", pending.getFirst());
    }

    @Test void serverErrorMessageReplacesTheSampleSummary() {
        var failed = new Snapshot(0, 0, TestMobs.OVERWORLD, "denied", "Ask a server operator.", List.of(), List.of(), null);
        var lines = text(new WorldLegendText.Input(false, "", failed, WorldLayer.HOSTILE_SPAWN, 0,
                WorldLayer.HOSTILE_SPAWN, 0, false, true, null));
        assertEquals("Ask a server operator.", lines.getFirst());
    }

    @Test void spawnerAndFarmLayersNameTheSameValueDifferently() {
        assertEquals("Blocked by an entity", WorldLegendText.farmTileLabel(WorldLayer.SPAWNER, 5));
        assertEquals("Outside monument spawn area", WorldLegendText.farmTileLabel(WorldLayer.GUARDIAN_SPAWN, 5));
        assertEquals("Outside outpost spawn area", WorldLegendText.farmTileLabel(WorldLayer.PILLAGER_SPAWN, 5));
        assertEquals("Unknown", WorldLegendText.farmTileLabel(WorldLayer.PASSIVE_SPAWN, 42));
    }

    private static WorldLegendText.Input input(WorldLayer active, WorldLayer draft, WorldOverlay world, boolean fresh) {
        return new WorldLegendText.Input(false, "", snapshot(world), active, 0, draft, 0, false, fresh, null);
    }

    private static Snapshot snapshot(WorldOverlay world) {
        return new Snapshot(100, 6000, TestMobs.OVERWORLD, "ok", "", List.of(), List.of(), null, world);
    }

    private static WorldOverlay overlay(WorldLayer layer, boolean complete, WorldTile... tiles) {
        return new WorldOverlay(layer, new Point(0, 64, 0), 24, List.of(tiles), complete, "", 1, 100);
    }

    private static List<String> text(WorldLegendText.Input input) {
        return WorldLegendText.details(input).stream().map(Component::getString).toList();
    }
}
