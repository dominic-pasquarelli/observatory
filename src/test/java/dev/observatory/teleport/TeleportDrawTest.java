package dev.observatory.teleport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Draw shares against the engine's own formulas replayed with a seeded random. */
class TeleportDrawTest {
    @Test
    void columnSharesMatchTheRandomTeleportFormulaAtAFractionalStart() {
        double x = 10.3;
        var draw = TeleportDraw.random(x, 64, 0);
        var random = new Random(5);
        int first = draw.firstColumnX(), last = draw.lastColumnX();
        assertEquals(-22, first, "10.3 - 32 floors to -22");
        assertEquals(42, last, "10.3 + 32 = 42.3 reaches into column 42");
        var counts = new long[last - first + 1];
        int draws = 4_000_000;
        for (int i = 0; i < draws; i++) {
            // EnderMan.teleport(): getX() + (nextDouble() - 0.5) * 64.0
            double drawn = x + (random.nextDouble() - 0.5) * 64.0;
            counts[(int) Math.floor(drawn) - first]++;
        }
        double total = 0;
        for (int column = first; column <= last; column++) {
            double share = draw.shareX(column, column + 1);
            total += share;
            assertEquals(share, (double) counts[column - first] / draws, 0.0004, "Column " + column);
        }
        assertEquals(1, total, 1e-12);
        // The two edge columns are partly covered: 0.7 and 0.3 of a full column.
        assertEquals(0.7 / 64, draw.shareX(first, first + 1), 1e-12);
        assertEquals(0.3 / 64, draw.shareX(last, last + 1), 1e-12);
    }

    @Test
    void heightsKeepTheStartFractionAndSpanTheEngineRange() {
        var draw = TeleportDraw.random(0, 70.25, 0);
        // y + nextInt(64) - 32
        assertEquals(38.25, draw.height(0));
        assertEquals(101.25, draw.height(63));
        assertEquals(38, draw.lowestBlock());
        assertEquals(101, draw.highestBlock());
        assertEquals(1.0 / 64, draw.heightShare());
    }

    @Test
    void chaseSquareSitsSixteenBlocksTowardTheTarget() {
        var random = new Random(9);
        // Mob at (0, 64, 0) with its middle 1.45 up; target eyes at (40, 65.62, 30).
        double x = 0, y = 64, middle = 65.45, z = 0, tx = 40, eye = 65.62, tz = 30;
        var draw = TeleportDraw.chase(x, y, middle, z, tx, eye, tz);
        assertNotNull(draw);
        double dx = x - tx, dy = middle - eye, dz = z - tz, length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx /= length;
        dy /= length;
        dz /= length;
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 0; i < 200_000; i++) {
            // EnderMan.teleportTowards
            double px = x + (random.nextDouble() - 0.5) * 8.0 - dx * 16.0;
            double py = y + (random.nextInt(16) - 8) - dy * 16.0;
            minX = Math.min(minX, px);
            maxX = Math.max(maxX, px);
            minY = Math.min(minY, py);
            maxY = Math.max(maxY, py);
        }
        assertEquals(draw.minX(), minX, 1e-3);
        assertEquals(draw.maxX(), maxX, 1e-3);
        assertEquals(draw.height(0), minY, 1e-9);
        assertEquals(draw.height(draw.offsets() - 1), maxY, 1e-9);
    }

    @Test
    void chaseAtTheTargetsOwnPositionHasNoDirection() {
        assertNull(TeleportDraw.chase(5, 64, 65.5, 5, 5, 65.5, 5));
    }

    @Test
    void stripsCoverTheColumnShareExactlyAtTheSquareEdge() {
        var draw = TeleportDraw.chase(0, 64, 65.45, 0, 0.0001, 65.45, -50);
        assertNotNull(draw);
        int edge = draw.firstColumnX();
        var strips = draw.stripsX(edge, new BodyCuts(0.3, true).toArray());
        assertEquals(draw.shareX(edge, edge + 1), strips.total(), 1e-12);
        for (int i = 0; i < strips.size(); i++) {
            double point = strips.points()[i];
            if (point < draw.minX()) assertEquals(0, strips.shares()[i], 1e-12, "Strip outside the square has no share");
        }
    }
}
