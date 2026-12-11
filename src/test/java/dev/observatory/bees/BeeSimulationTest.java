package dev.observatory.bees;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.bees.BeeSimulation.Activity;
import dev.observatory.bees.BeeSimulation.EventKind;
import dev.observatory.bees.BeeSimulation.Harm;
import dev.observatory.flight.Airspace;
import dev.observatory.flight.RandomTargets.Cell;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BeeSimulationTest {
    private static final int GROUND = 64;

    private static ApiarySeed.Hive hive(int x, int z, boolean frontBlocked, int bees) {
        List<ApiarySeed.Occupant> occupants = new ArrayList<>();
        for (int index = 0; index < bees; index++) occupants.add(new ApiarySeed.Occupant(false, 500 + index * 30, 600, 10));
        return new ApiarySeed.Hive(x, GROUND, z, 0, -1, frontBlocked, false, occupants, null);
    }

    private static ApiarySeed seed(List<ApiarySeed.Hive> hives, List<ApiarySeed.Bee> bees, boolean witherHurts) {
        return new ApiarySeed(hives, bees, new ApiarySeed.World(0, false, Meadow.daylightNights(), false, witherHurts));
    }

    private static BeeSimulation.Result simulate(Airspace space, ApiarySeed seed, int days, int runs) {
        return BeeSimulation.run(space, seed, new BeeSimulation.Options(days, runs, 11, false, 2, 20, 160), Math::atan2, () -> false);
    }

    /** A ring of flowers at a distance from the origin. */
    private static Meadow flowersAt(Meadow meadow, int distance) {
        for (int angle = 0; angle < 360; angle += 6) {
            double radians = Math.toRadians(angle);
            meadow.put((int) Math.round(distance * Math.cos(radians)), GROUND, (int) Math.round(distance * Math.sin(radians)), Meadow.Block.FLOWER);
        }
        return meadow;
    }

    @Test
    void flowerSearchFollowsTheEngineOrder() {
        Airspace space = new Meadow(8, GROUND, 6)
                .put(3, GROUND, 0, Meadow.Block.FLOWER)
                .put(0, GROUND, 2, Meadow.Block.FLOWER)
                .put(4, GROUND, 3, Meadow.Block.FLOWER)
                .build();
        // From one block above the flowers' level, the search starts one level down and rings outward.
        assertEquals(new Cell(0, GROUND, 2), FlowerSearch.search(space, 0, GROUND + 1, 0));
        // (4, 3) is 5 blocks out: not closer than five.
        assertNull(FlowerSearch.search(space, 0, GROUND, -4));
    }

    @Test
    void nearbyFlowersKeepBeesHomeAndMakeHoney() {
        Airspace space = flowersAt(new Meadow(40, GROUND, 24).put(0, GROUND, 0, Meadow.Block.HIVE), 6).build();
        var result = simulate(space, seed(List.of(hive(0, 0, false, 3)), List.of(), true), 2, 2);
        assertTrue(result.totals().honeyDeliveries() > 0, "Bees bring nectar home");
        assertTrue(result.totals().pollinations() > 0);
        assertEquals(0, result.count(EventKind.DIED));
        assertTrue(result.totals().endHome() >= result.totals().endHomeless(), "Most bees still have a home");
    }

    @Test
    void flowersJustPastThirtyTwoBlocksLureBeesAwayFromHome() {
        // Bees rarely wander past about 30 blocks: past 22 they aim home, and the first flower within
        // five blocks catches them. Flowers starting just past the 32-block limit are found from there,
        // and a bee pollinating one forgets its hive. A band starting at 30 holds them on the near side.
        Airspace near = flowerBand(30, 35);
        Airspace far = flowerBand(32, 37);
        var nearResult = simulate(near, seed(List.of(hive(0, 0, false, 3)), List.of(), true), 2, 4);
        var farResult = simulate(far, seed(List.of(hive(0, 0, false, 3)), List.of(), true), 2, 4);
        int nearLost = nearResult.count(EventKind.FORGOT_HIVE);
        int farLost = farResult.count(EventKind.FORGOT_HIVE);
        assertTrue(farLost > 3 * nearLost + 3, "flowers from 32 blocks: " + farLost + " losses vs " + nearLost + " from 30");
        assertTrue(farResult.count(EventKind.FORGOT_HIVE, Activity.POLLINATE) + farResult.count(EventKind.FORGOT_HIVE, Activity.GO_TO_FLOWER) > 0,
                "Losses happen while chasing flowers");
        assertTrue(farResult.totals().beyondForgetTicks() > nearResult.totals().beyondForgetTicks());
    }

    private static Airspace flowerBand(int from, int to) {
        Meadow meadow = new Meadow(48, GROUND, 24).put(0, GROUND, 0, Meadow.Block.HIVE);
        for (int distance = from; distance <= to; distance++) flowersAt(meadow, distance);
        return meadow.build();
    }

    @Test
    void aBlockedFrontKeepsEveryBeeInside() {
        Airspace space = flowersAt(new Meadow(20, GROUND, 16).put(0, GROUND, 0, Meadow.Block.HIVE), 5).build();
        var result = simulate(space, seed(List.of(hive(0, 0, true, 3)), List.of(), true), 1, 1);
        assertEquals(0, result.totals().outsideTicks());
        assertTrue(result.totals().trappedTicks() > 0);
        assertEquals(3, result.totals().endHome());
    }

    @Test
    void witherRosesKillOnlyOffPeaceful() {
        Meadow meadow = new Meadow(24, GROUND, 16).put(0, GROUND, 0, Meadow.Block.HIVE);
        for (int x = -3; x <= 3; x++) for (int z = -5; z <= -3; z++) meadow.put(x, GROUND, z, Meadow.Block.WITHER_ROSE);
        Airspace space = meadow.build();
        var hurting = simulate(space, seed(List.of(hive(0, 0, false, 3)), List.of(), true), 2, 2);
        var peaceful = simulate(space, seed(List.of(hive(0, 0, false, 3)), List.of(), false), 2, 2);
        assertTrue(hurting.deaths()[Harm.WITHER.ordinal()] > 0, "Bees pollinating wither roses die");
        assertEquals(0, peaceful.deaths()[Harm.WITHER.ordinal()]);
        // Hits stop pollination, so wither roses never yield honey off peaceful.
        assertEquals(0, hurting.totals().honeyDeliveries());
    }

    @Test
    void aFullHiveStrandsTheExtraBeeAtNight() {
        Airspace space = flowersAt(new Meadow(30, GROUND, 16).put(0, GROUND, 0, Meadow.Block.HIVE), 6).build();
        var bees = new ArrayList<ApiarySeed.Bee>();
        for (int index = 0; index < 4; index++) bees.add(new ApiarySeed.Bee(2.5 + index, GROUND + 1, 3.5, 0, false, null, false, 10));
        var result = simulate(space, seed(List.of(hive(0, 0, false, 0)), bees, true), 1, 2);
        assertTrue(result.totals().nightOutsideTicks() > 0, "One bee spends the night outside");
        assertTrue(result.count(EventKind.HIVE_FULL) > 0 || result.totals().homelessTicks() > 0);
    }

    @Test
    void theSameSeedGivesTheSameResult() {
        Airspace space = flowersAt(new Meadow(30, GROUND, 16).put(0, GROUND, 0, Meadow.Block.HIVE), 10).build();
        var seed = seed(List.of(hive(0, 0, false, 3)), List.of(), true);
        var first = simulate(space, seed, 1, 1);
        var second = simulate(space, seed, 1, 1);
        assertArrayEquals(first.dwell(), second.dwell());
        assertEquals(first.events(), second.events());
    }
}
