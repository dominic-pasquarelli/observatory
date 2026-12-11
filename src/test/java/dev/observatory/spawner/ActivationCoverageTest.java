package dev.observatory.spawner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.spawner.ActivationCoverage.Sphere;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Activation spheres: the strict range test, run-length slices against brute force, and the plan search. */
class ActivationCoverageTest {
    @Test
    void rangeIsStrictAndMeasuredFromTheBlockCentre() {
        var sphere = Sphere.ofBlock(0, 64, 0, 16);
        assertFalse(ActivationCoverage.active(sphere, 16.5, 64.5, 0.5), "Exactly 16 blocks away is outside");
        assertTrue(ActivationCoverage.active(sphere, 16.499, 64.5, 0.5));
        assertTrue(ActivationCoverage.active(Sphere.ofBlock(0, 64, 0, -1), 1e6, 0, -1e6), "Negative range: any distance");
        assertEquals(16, ActivationCoverage.distance(sphere, 0.5, 80.5, 0.5), 1e-12);
    }

    @Test
    void slicesMatchCheckingEveryColumn() {
        var random = new Random(17);
        for (int round = 0; round < 300; round++) {
            var spheres = new ArrayList<Sphere>();
            int count = 1 + random.nextInt(5);
            for (int i = 0; i < count; i++) {
                int range = random.nextInt(10) == 0 ? -1 : random.nextInt(20);
                spheres.add(Sphere.ofBlock(random.nextInt(41) - 20, 60 + random.nextInt(9), random.nextInt(41) - 20, range));
            }
            double feetY = 56 + random.nextInt(17) + (random.nextBoolean() ? 0 : random.nextDouble());
            var slice = ActivationCoverage.slice(spheres, feetY, 0, 0);
            int best = 0;
            for (int x = -50; x <= 50; x++) {
                for (int z = -50; z <= 50; z++) {
                    int expected = ActivationCoverage.count(spheres, x, feetY, z);
                    assertEquals(expected, slice.at(x, z), "Round " + round + " at " + x + ", " + z);
                    best = Math.max(best, expected);
                }
            }
            assertEquals(best, slice.best(), "Round " + round);
        }
    }

    @Test
    void planFindsWhereTwoFarmsOverlap() {
        // Two spawners 24 blocks apart with the usual 16-block range: a lens between them runs both.
        var spheres = List.of(Sphere.ofBlock(0, 40, 0, 16), Sphere.ofBlock(24, 40, 0, 16));
        var plan = ActivationCoverage.plan(spheres, 12.5, 40, 0.5, -64, 319);
        assertEquals(2, plan.best());
        assertEquals(2, plan.total());
        assertNotNull(plan.nearest());
        assertEquals(new ActivationCoverage.Spot(12, 40, 0, 2), plan.nearest());
        assertTrue(plan.lowestY() >= 40 - 16 && plan.highestY() <= 41 + 16 && plan.lowestY() < 40 && plan.highestY() > 41);
        for (int y = plan.lowestY(); y <= plan.highestY(); y++) {
            assertEquals(2, ActivationCoverage.slice(spheres, y, 12, 0).best(), "Y " + y + " lies in the reported range");
        }
        assertTrue(ActivationCoverage.slice(spheres, plan.lowestY() - 1, 12, 0).best() < 2);
        assertTrue(ActivationCoverage.slice(spheres, plan.highestY() + 1, 12, 0).best() < 2);
    }

    @Test
    void planSettlesForMostWhenAllCannotRun() {
        var spheres = List.of(Sphere.ofBlock(0, 0, 0, 16), Sphere.ofBlock(20, 0, 0, 16), Sphere.ofBlock(80, 0, 0, 16));
        var plan = ActivationCoverage.plan(spheres, 0, 0, 0, -64, 319);
        assertEquals(2, plan.best());
        assertEquals(3, plan.total());
        var spot = plan.nearest();
        assertEquals(2, ActivationCoverage.count(spheres, spot.x(), spot.y(), spot.z()));
    }

    @Test
    void hugeRangesAreClippedAndSaySo() {
        var plan = ActivationCoverage.plan(List.of(Sphere.ofBlock(0, 0, 0, 500)), 0, 0, 0, -64, 319);
        assertTrue(plan.limited());
        assertEquals(1, plan.best());
        assertEquals(-64, plan.lowestY(), "Build limits bound the search");
        assertEquals(ActivationCoverage.Plan.EMPTY, ActivationCoverage.plan(List.of(), 0, 0, 0, -64, 319));
    }
}
