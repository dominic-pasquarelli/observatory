package dev.observatory.model;

import dev.observatory.model.HorsePairing.Goal;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HorsePairingTest {
    @Test void goalsRankTheExpectedFoalRatherThanAChanceWithDifferentThresholds() {
        var sturdyFirst = horse(1, 28, 0.12, 0.4);
        var sturdySecond = horse(2, 26, 0.12, 0.4);
        var quickFirst = horse(3, 15, 0.31, 0.4);
        var quickSecond = horse(4, 15, 0.30, 0.4);
        var highFirst = horse(5, 15, 0.12, 0.98);
        var highSecond = horse(6, 15, 0.12, 0.95);
        var balancedFirst = horse(7, 23, 0.23, 0.72);
        var balancedSecond = horse(8, 22, 0.24, 0.72);
        var animals = List.of(sturdyFirst, sturdySecond, quickFirst, quickSecond,
                highFirst, highSecond, balancedFirst, balancedSecond);

        var health = HorsePairing.rank(animals, Goal.HEALTH).getFirst();
        assertEquals(List.of(sturdyFirst, sturdySecond), List.of(health.first(), health.second()));
        assertTrue(health.prediction().health().chanceAboveBetterParent()
                < HorseBreeding.compare(quickFirst.horse(), quickSecond.horse()).health().chanceAboveBetterParent());
        var speed = HorsePairing.rank(animals, Goal.SPEED).getFirst();
        assertEquals(List.of(quickFirst, quickSecond), List.of(speed.first(), speed.second()));
        var jump = HorsePairing.rank(animals, Goal.JUMP).getFirst();
        assertEquals(List.of(highFirst, highSecond), List.of(jump.first(), jump.second()));
        var balanced = HorsePairing.rank(animals, Goal.BALANCED).getFirst();
        assertEquals(List.of(balancedFirst, balancedSecond), List.of(balanced.first(), balanced.second()));
    }

    @Test void onlyEligibleAdultHorsesAppearAndAwaitingFoodIsDistinctFromReady() {
        var ready = animal(1, "minecraft:horse", 0, details(true, true, 80, false));
        var hungry = animal(2, "minecraft:horse", 0, details(true, true, 0, false));
        var animals = List.of(ready, hungry, hungry,
                animal(3, "minecraft:horse", -1, details(true, true, 80, false)),
                animal(4, "minecraft:horse", 1, details(true, true, 80, false)),
                animal(5, "minecraft:horse", 0, details(false, true, 80, false)),
                animal(6, "minecraft:horse", 0, details(true, false, 80, false)),
                animal(7, "minecraft:horse", 0, details(true, true, 80, true)),
                animal(8, "minecraft:donkey", 0, details(true, true, 80, false)),
                animal(9, "minecraft:cow", 0, null));

        var results = HorsePairing.rank(animals, Goal.SPEED);
        assertEquals(1, results.size());
        assertEquals(List.of(ready, hungry), List.of(results.getFirst().first(), results.getFirst().second()));
        assertFalse(results.getFirst().ready());
    }

    @Test void tiesFavorPairsInLoveAndAreBoundedAndIndependentOfInputOrder() {
        var first = animal(1, "minecraft:horse", 0, details(true, true, 0, false));
        var second = animal(2, "minecraft:horse", 0, details(true, true, 80, false));
        var third = animal(3, "minecraft:horse", 0, details(true, true, 80, false));
        var fourth = animal(4, "minecraft:horse", 0, details(true, true, 0, false));
        var input = List.of(first, second, third, fourth);
        var results = HorsePairing.rank(input, Goal.BALANCED);

        assertEquals(3, results.size());
        assertEquals(results, HorsePairing.rank(input.reversed(), Goal.BALANCED));
        assertEquals(List.of(second, third), List.of(results.getFirst().first(), results.getFirst().second()));
        assertTrue(results.getFirst().ready());
    }

    @Test void expectedFoalStrengthIncludesReflectionAtTheVanillaBounds() {
        var low = horse(1, 15, 0.22, 0.7).horse();
        var high = horse(2, 30, 0.22, 0.7).horse();
        assertEquals(15.609375, HorseBreeding.compare(low, low).health().expected(), 1.0E-10);
        assertEquals(29.390625, HorseBreeding.compare(high, high).health().expected(), 1.0E-10);
        assertEquals(22.5, HorseBreeding.compare(low, high).health().expected(), 1.0E-10);
    }

    private static HorseView details(boolean tamed, boolean fullHealth, int love, boolean mounted) {
        return new HorseView(22.5, 0.22, 0.7, tamed, fullHealth, love, mounted);
    }

    private static EnclosureAnimal horse(int id, double health, double speed, double jump) {
        return animal(id, "minecraft:horse", 0, new HorseView(health, speed, jump, true, true, 0, false));
    }

    private static EnclosureAnimal animal(int id, String type, int age, HorseView horse) {
        return new EnclosureAnimal(new UUID(0, id), id, "Animal " + id, type, new Point(id, 64, 1), age, horse);
    }
}
