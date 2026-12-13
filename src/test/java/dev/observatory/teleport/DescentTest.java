package dev.observatory.teleport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.teleport.Descent.Fail;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Columns built by hand, each one a case where the engine's two downward searches disagree or stop early. */
class DescentTest {
    private static final int MIN_Y = -64;

    /** A column of air with the given blocks; anything not listed is passable. */
    private static Descent.Column column(Map<Integer, Byte> blocks) {
        return y -> blocks.getOrDefault(y, Descent.PASSABLE);
    }

    private static Map<Integer, Byte> floorAt(int y) {
        var blocks = new HashMap<Integer, Byte>();
        blocks.put(y, Descent.SOLID);
        return blocks;
    }

    @Test
    void aDrawInTheAirFallsToTheFloorAndKeepsItsFraction() {
        var result = Descent.of(column(floorAt(10)), 20.75, MIN_Y);
        assertTrue(result.landed());
        // Feet start in block 20, the floor is block 10: the feet end in block 11, nine blocks down.
        assertEquals(9, result.steps());
    }

    @Test
    void aDrawStandingOnTheFloorDoesNotMove() {
        var result = Descent.of(column(floorAt(10)), 11.0, MIN_Y);
        assertTrue(result.landed());
        assertEquals(0, result.steps());
    }

    @Test
    void aDrawInsideACaveCeilingDropsThroughTheCaveToItsFloor() {
        // Ceiling at 30..32, cave air 21..29, floor at 20. The draw is inside the ceiling block 31.
        var blocks = floorAt(20);
        for (int y = 30; y <= 32; y++) blocks.put(y, Descent.SOLID);
        var result = Descent.of(column(blocks), 31.4, MIN_Y);
        assertTrue(result.landed(), "The first search stops on the ceiling block, so the draw passes");
        // The second search checks the block below the feet: 30 is solid, so the feet stay in block 31.
        assertEquals(0, result.steps());
        // A draw in the bottom ceiling block falls through the cave instead.
        var low = Descent.of(column(blocks), 30.4, MIN_Y);
        assertTrue(low.landed());
        assertEquals(9, low.steps(), "From block 30 down to block 21, standing on the cave floor at 20");
    }

    @Test
    void aWaterloggedFirstBlockFailsEvenOverADryFloor() {
        var blocks = floorAt(10);
        blocks.put(11, Descent.SOLID_WATER);
        var result = Descent.of(column(blocks), 15.0, MIN_Y);
        assertEquals(Fail.WATER_FLOOR, result.fail());
    }

    @Test
    void aWaterloggedBlockBelowADryFirstBlockDoesNotMatter() {
        var blocks = floorAt(11);
        blocks.put(10, Descent.SOLID_WATER);
        var result = Descent.of(column(blocks), 15.0, MIN_Y);
        assertTrue(result.landed());
        assertEquals(3, result.steps());
    }

    @Test
    void anEmptyColumnHasNoFloor() {
        assertEquals(Fail.NO_FLOOR, Descent.of(column(Map.of()), 0.5, MIN_Y).fail());
    }

    @Test
    void aSolidBlockAtTheBottomStillCountsForTheFirstSearchButNotTheSecond() {
        // The first search stops at the lowest build height and accepts a solid block there. The second
        // search never looks below it, so the feet can't come to rest in the bottom block.
        var blocks = floorAt(MIN_Y);
        var result = Descent.of(column(blocks), MIN_Y + 0.2, MIN_Y);
        assertEquals(Fail.NO_FLOOR, result.fail());
        var above = Descent.of(column(blocks), MIN_Y + 3.2, MIN_Y);
        assertTrue(above.landed());
        assertEquals(2, above.steps());
    }

    @Test
    void anUnreadBlockOnEitherSearchIsUnknown() {
        var blocks = floorAt(10);
        blocks.put(5, Descent.UNKNOWN);
        assertEquals(Fail.UNKNOWN, Descent.of(column(blocks), 7.5, MIN_Y).fail(), "First search reaches it");
        var below = new HashMap<Integer, Byte>();
        below.put(12, Descent.SOLID);
        below.put(9, Descent.UNKNOWN);
        // The first search stops on 12 from inside it; the second walks down 11, 10 and reads 9.
        assertEquals(Fail.UNKNOWN, Descent.of(column(below), 12.5, MIN_Y).fail());
        assertFalse(Descent.of(column(below), 12.5, MIN_Y).landed());
    }

    @Test
    void negativeFractionalHeightsFloorDown() {
        var result = Descent.of(column(floorAt(-11)), -9.5, MIN_Y);
        // floor(-9.5) is block -10, right above the floor at -11.
        assertTrue(result.landed());
        assertEquals(0, result.steps());
    }
}
