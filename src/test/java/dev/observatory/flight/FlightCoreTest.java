package dev.observatory.flight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class FlightCoreTest {
    /** Open air in a box, with stone below y = 0 and optional stone cells. */
    private static Airspace box(int size, int... stone) {
        var builder = new Airspace.Builder(0, -1, 0, size, size + 1, size, -64, 320);
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                builder.set(x, -1, z, -1, Airspace.SOLID | Airspace.COLLIDES);
                for (int y = 0; y < size; y++) builder.set(x, y, z, 0, Airspace.AIR | (y == 0 ? Airspace.WALKABLE : 0));
            }
        }
        for (int index = 0; index < stone.length; index += 3) {
            builder.set(stone[index], stone[index + 1], stone[index + 2], -1, Airspace.SOLID | Airspace.COLLIDES);
        }
        return builder.build();
    }

    private static boolean allows(Airspace space, int x, int y, int z, int dx, int dy, int dz) {
        int allowed = FlightMoves.allowed(space, x, y, z);
        for (int move = 0; move < FlightMoves.COUNT; move++) {
            if (FlightMoves.dx(move) == dx && FlightMoves.dy(move) == dy && FlightMoves.dz(move) == dz) {
                return (allowed & (1 << move)) != 0;
            }
        }
        throw new AssertionError("No such move");
    }

    @Test
    void diagonalsNeedTheCellsTheyCutThrough() {
        Airspace open = box(5);
        assertTrue(allows(open, 2, 2, 2, 1, 1, 1));
        assertTrue(allows(open, 2, 2, 2, 1, 0, 1));
        // One stone straight beside an edge move blocks it; a corner move needs its whole cube.
        Airspace wall = box(5, 3, 2, 2);
        assertFalse(allows(wall, 2, 2, 2, 1, 0, 1));
        assertTrue(allows(wall, 2, 2, 2, 0, 0, 1));
        Airspace edge = box(5, 3, 3, 2);
        assertTrue(allows(edge, 2, 2, 2, 1, 0, 1));
        assertFalse(allows(edge, 2, 2, 2, 1, 1, 1));
    }

    @Test
    void searchGoesAroundAWallAndReportsPartialRoutes() {
        // A wall across x = 5 for z = 0..5, open from z = 6. (A longer wall can defeat the search:
        // the engine overwrites a node's walked distance on every visit, so a long detour in open air
        // runs past the follow range. The engine parity GameTest covers that case.)
        int[] stone = new int[3 * 6 * 10];
        int count = 0;
        for (int z = 0; z < 6; z++) {
            for (int y = 0; y < 10; y++) {
                stone[count++] = 5;
                stone[count++] = y;
                stone[count++] = z;
            }
        }
        Airspace space = box(10, stone);
        var search = new FlightSearch(space);
        var path = search.find(2, 1, 2, 8, 1, 2, 0, 768, 48);
        assertNotNull(path);
        assertTrue(path.reached());
        assertEquals(8, path.lastX());
        boolean around = false;
        for (int index = 0; index < path.size(); index++) {
            if (path.x(index) == 5) around |= path.z(index) >= 6;
            assertTrue(space.accepted(path.x(index), path.y(index), path.z(index)));
        }
        assertTrue(around, "The route crosses the wall line only through the gap");

        // A target inside stone can't be reached: the route ends at the closest node found.
        var blocked = search.find(2, 1, 2, 5, 1, 2, 0, 768, 48);
        assertFalse(blocked.reached());
        assertEquals(4, blocked.lastX());

        // The same search twice gives the same route.
        assertTrue(search.find(2, 1, 2, 8, 1, 2, 0, 768, 48).sameAs(path));
    }

    @Test
    void searchStopsAtItsNodeBudget() {
        Airspace space = box(16);
        var path = new FlightSearch(space).find(0, 1, 0, 15, 1, 15, 0, 3, 48);
        assertFalse(path.reached());
        assertTrue(path.size() < 5);
    }

    @Test
    void floodCountsUnknownEdges() {
        var builder = new Airspace.Builder(0, 0, 0, 3, 3, 3, -64, 320);
        builder.set(1, 1, 1, 0, Airspace.AIR);
        builder.set(1, 1, 2, 0, Airspace.AIR);
        Airspace space = builder.build();
        var reach = FlightFlood.flood(space, new int[] {space.index(1, 1, 1)}, 100);
        assertEquals(2, reach.reached());
        assertTrue(reach.incomplete());
    }

    @Test
    void hoverTargetsRestJustAboveTheGround() {
        Airspace space = box(24);
        var targets = new RandomTargets(space, Math::atan2);
        var random = new SplittableRandom(7);
        RandomTargets.Rng rng = new RandomTargets.Rng() {
            @Override public int nextInt(int bound) { return random.nextInt(bound); }
            @Override public float nextFloat() { return (float) random.nextDouble(); }
            @Override public double nextDouble() { return random.nextDouble(); }
        };
        RandomTargets.Mover mob = new RandomTargets.Mover() {
            @Override public double x() { return 12.5; }
            @Override public double y() { return 1; }
            @Override public double z() { return 12.5; }
            @Override public boolean stableDestination(Airspace s, int x, int y, int z) {
                return s.known(x, y - 1, z) && !s.has(x, y - 1, z, Airspace.AIR);
            }
            @Override public double walkTargetValue(Airspace s, int x, int y, int z) { return s.has(x, y, z, Airspace.AIR) ? 10 : 0; }
        };
        int found = 0;
        for (int attempt = 0; attempt < 200; attempt++) {
            var target = targets.hover(rng, mob, 8, 7, 0, 1, (float) (Math.PI / 2), 3, 1);
            if (target == null) continue;
            found++;
            // Only cells resting on the ground are stable, so every target is the first air cell.
            assertEquals(0, target.y());
            // Within a quarter turn of south (+z).
            assertTrue(target.z() >= 12, "target " + target);
            assertTrue(Math.abs(target.x() - 12) <= 8 && Math.abs(target.z() - 12) <= 8);
        }
        // Each try lands on the one stable level about one time in fifteen, and ten tries are made.
        assertTrue(found > 50, "found " + found);
    }

    @Test
    void moveUpToAboveSolidStopsUnderAnOverhang() {
        Airspace space = box(6, 2, 0, 2, 2, 3, 2);
        var targets = new RandomTargets(space, Math::atan2);
        // Up out of the stone at y 0, then up to three more cells until the stone at y 3 stops it.
        assertEquals(2, targets.moveUpToAboveSolid(new RandomTargets.Cell(2, 0, 2), 3).y());
        assertEquals(new RandomTargets.Cell(3, 3, 3), targets.moveUpToAboveSolid(new RandomTargets.Cell(3, 3, 3), 3));
    }
}
