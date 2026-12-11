package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.observatory.client.WanderClient.Layer;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WanderHeatTest {
    @Test
    void theScaleIsCentredOnAnEvenShareAndFullAtEightTimes() {
        assertEquals(0, WanderHeat.position(1), 1e-9);
        assertEquals(1, WanderHeat.position(8), 1e-9);
        assertEquals(1, WanderHeat.position(1000), 1e-9);
        assertEquals(-1, WanderHeat.position(0.125), 1e-9);
        assertEquals(-1, WanderHeat.position(0), 1e-9);
        assertEquals(1 / 3.0, WanderHeat.position(2), 1e-9);
    }

    @Test
    void aDeepColumnReadsSevenTimesItsLedgeNeighbour() {
        // A pillar top that catches seven draws and seven ledges that catch one each: 14 draws, none failing.
        int ledge = (int) Math.round(WanderData.ODDS_SCALE / 7.0);
        var cells = new java.util.ArrayList<Cell>();
        cells.add(new Cell(0, 70, 0, WanderData.ODDS_SCALE, 0, 0, WanderData.CELL_WALKABLE));
        for (int i = 1; i <= 7; i++) cells.add(new Cell(i, 64, 0, ledge, 0, 0, WanderData.CELL_WALKABLE));
        // Spots no pick lands on, such as a cost-only spot, don't count toward the even share.
        cells.add(new Cell(9, 64, 0, 0, 0, 8, WanderData.CELL_WALKABLE));
        var view = new View(Status.READY, 1, 1, new UUID(1, 1), "minecraft:cow", null, null, new Point(0, 64, 0), 24, 100,
                0.5F, 0, 0, 0, 0, 1, 0, cells, cells.size(), List.of());
        double even = WanderHeat.even(view, Layer.NEXT);
        assertEquals(1 / 8.0, even, 1e-9);
        assertEquals(4, WanderHeat.ratio(view, cells.get(0), Layer.NEXT, even), 1e-3);
        assertEquals(4 / 7.0, WanderHeat.ratio(view, cells.get(1), Layer.NEXT, even), 1e-3);
        assertEquals(0, WanderHeat.even(view, Layer.AREA), 1e-9);
    }
}
