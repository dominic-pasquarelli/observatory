package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import java.util.List;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

class TileIndexTest {
    @Test void cellLayersMatchTheExactColumnOnly() {
        var tile = new WorldTile(-3, 70, 5, 2);
        var index = TileIndex.of(overlay(WorldLayer.HOSTILE_SPAWN, tile, new WorldTile(-2, 70, 5, 3)));
        assertSame(tile, index.at(-3, 5));
        assertNull(index.at(-3, 6));
        assertNull(index.at(5, -3), "x and z must not be interchangeable");
        assertEquals(70, index.sampleY());
    }

    @Test void chunkLayersCoverTheWholeChunkIncludingNegativeCoordinates() {
        var west = new WorldTile(-16, 64, -32, 3);
        var east = new WorldTile(0, 64, -32, 1);
        var index = TileIndex.of(overlay(WorldLayer.CHUNKS, west, east));
        assertSame(west, index.at(-1, -17));
        assertSame(west, index.at(-16, -32));
        assertSame(east, index.at(0, -17));
        assertSame(east, index.at(15, -32));
        assertNull(index.at(-1, -33));
    }

    @Test void packedKeysKeepDistantColumnsApart() {
        assertNotEquals(TileIndex.key(1, -1), TileIndex.key(-1, 1));
        assertNotEquals(TileIndex.key(0, -1), TileIndex.key(-1, 0));
        assertNotEquals(TileIndex.key(30_000_000, 0), TileIndex.key(0, 30_000_000));
    }

    @Test void everyTileLayerHasALabelForEveryValue() {
        for (WorldLayer layer : WorldLayer.values()) {
            for (int value = 0; value < WorldLegendText.VALUE_COUNT; value++) {
                String label = WorldLegendText.tileLabel(layer, value);
                if (label.isBlank()) throw new AssertionError(layer + " " + value);
            }
        }
        assertEquals("Level 0", WorldLegendText.tileLabel(WorldLayer.SKY_LIGHT, 0));
        assertEquals("Unknown", WorldLegendText.tileLabel(WorldLayer.BLOCK_LIGHT, 16));
        assertEquals("Slime chunk", WorldLegendText.tileLabel(WorldLayer.SLIME_CHUNKS, 2));
    }

    @Test void chunkReadoutNamesTheChunkAndCellReadoutTheBlock() {
        var chunk = (TranslatableContents) WorldLegendText.readout(WorldLayer.CHUNKS, new WorldTile(-16, 64, 32, 2)).getContents();
        assertEquals("observatory_debug.hud.chunk", chunk.getKey());
        assertEquals(List.of("Chunk status", "Block ticking", -1, 2), List.of(chunk.getArgs()));

        var cell = (TranslatableContents) WorldLegendText.readout(WorldLayer.BLOCK_LIGHT, new WorldTile(-3, 70, 5, 9)).getContents();
        assertEquals("observatory_debug.hud.cell", cell.getKey());
        assertEquals(List.of("Block light", "Level 9", "-3, 70, 5"), List.of(cell.getArgs()));
    }

    private static WorldOverlay overlay(WorldLayer layer, WorldTile... tiles) {
        return new WorldOverlay(layer, new Point(0, 64, 0), 24, List.of(tiles), true, "", 1, 0);
    }
}
