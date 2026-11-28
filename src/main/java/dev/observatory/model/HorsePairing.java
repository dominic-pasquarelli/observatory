package dev.observatory.model;

import dev.observatory.model.InspectionData.EnclosureAnimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

/** Ranks observed breeding pairs against a chosen foal trait. */
public final class HorsePairing {
    private static final int MAX_RECOMMENDATIONS = 3;

    public enum Goal { BALANCED, HEALTH, SPEED, JUMP }

    public record Pair(EnclosureAnimal first, EnclosureAnimal second, HorseBreeding.Comparison prediction) {
        public boolean ready() { return first.horse().loveTicks() > 0 && second.horse().loveTicks() > 0; }
    }

    private HorsePairing() {}

    public static List<Pair> rank(List<EnclosureAnimal> animals, Goal goal) {
        var unique = new TreeMap<UUID, EnclosureAnimal>();
        for (EnclosureAnimal animal : animals) {
            if (eligible(animal)) unique.putIfAbsent(animal.id(), animal);
        }
        List<EnclosureAnimal> horses = List.copyOf(unique.values());
        Comparator<Pair> order = Comparator.<Pair>comparingDouble(pair -> score(pair.prediction(), goal)).reversed()
                .thenComparing(Pair::ready, Comparator.reverseOrder())
                .thenComparing(pair -> pair.first().id())
                .thenComparing(pair -> pair.second().id());
        List<Pair> best = new ArrayList<>(MAX_RECOMMENDATIONS + 1);
        for (int i = 0; i < horses.size(); i++) {
            EnclosureAnimal first = horses.get(i);
            for (int j = i + 1; j < horses.size(); j++) {
                EnclosureAnimal second = horses.get(j);
                var pair = new Pair(first, second, HorseBreeding.compare(first.horse(), second.horse()));
                if (best.size() == MAX_RECOMMENDATIONS && order.compare(pair, best.getLast()) >= 0) continue;
                int index = Collections.binarySearch(best, pair, order);
                if (index >= 0) continue;
                best.add(~index, pair);
                if (best.size() > MAX_RECOMMENDATIONS) best.removeLast();
            }
        }
        return List.copyOf(best);
    }

    public static boolean eligible(EnclosureAnimal animal) {
        var horse = animal.horse();
        return horse != null && "minecraft:horse".equals(animal.type()) && animal.age() == 0
                && horse.tamed() && horse.fullHealth() && !horse.mounted();
    }

    private static double score(HorseBreeding.Comparison prediction, Goal goal) {
        return switch (goal) {
            case BALANCED -> HorseBreeding.balancedExpectation(prediction);
            case HEALTH -> prediction.health().expected();
            case SPEED -> prediction.speed().expected();
            case JUMP -> prediction.jump().expected();
        };
    }
}
