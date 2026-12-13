package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SharesTest {
    private static int sum(List<Integer> shares) { return shares.stream().mapToInt(Integer::intValue).sum(); }

    @Test void aNewMixGivesTheBaseTwiceEachOtherBlock() {
        assertEquals(List.of(40, 20, 20, 20), Shares.starting(4));
        assertEquals(List.of(100), Shares.starting(1));
        assertEquals(100, sum(Shares.starting(12)));
    }

    @Test void aBlockCanGoFarBelowTheOldTwentyPercentFloor() {
        // The reported limit: with four blocks, no share could go under 20%.
        List<Integer> shares = Shares.set(Shares.starting(4), 3, 3);
        assertEquals(3, shares.get(3));
        assertEquals(100, sum(shares));
        // The others keep their 2:1:1 proportions.
        assertEquals(List.of(49, 24, 24, 3), shares);
    }

    @Test void settingOneShareNeverStarvesAnother() {
        List<Integer> shares = Shares.set(List.of(40, 20, 20, 20), 0, 100);
        assertEquals(List.of(97, 1, 1, 1), shares);
        assertEquals(List.of(1, 33, 33, 33), Shares.set(List.of(40, 20, 20, 20), 0, -5));
    }

    @Test void movingBetweenTwoBlocksLeavesTheRestAlone() {
        assertEquals(List.of(40, 27, 13, 20), Shares.move(List.of(40, 20, 20, 20), 2, 1, 7));
        // The giver keeps the minimum.
        assertEquals(List.of(40, 39, 1, 20), Shares.move(List.of(40, 20, 20, 20), 2, 1, 50));
    }

    @Test void addingAndRemovingBlocksKeepsTheTotal() {
        List<Integer> five = Shares.add(List.of(40, 20, 20, 20));
        assertEquals(5, five.size());
        assertEquals(20, five.getLast());
        assertEquals(100, sum(five));
        List<Integer> three = Shares.remove(List.of(40, 20, 20, 20), 1);
        assertEquals(List.of(50, 25, 25), three);
    }

    @Test void everyEditKeepsTheTotalAndTheMinimum() {
        var random = new Random(11);
        List<Integer> shares = Shares.starting(6);
        for (int i = 0; i < 2000; i++) {
            shares = switch (random.nextInt(4)) {
                case 0 -> Shares.set(shares, random.nextInt(shares.size()), random.nextInt(140) - 20);
                case 1 -> Shares.move(shares, random.nextInt(shares.size()), random.nextInt(shares.size()), random.nextInt(60));
                case 2 -> shares.size() < 12 ? Shares.add(shares) : shares;
                default -> shares.size() > 2 ? Shares.remove(shares, random.nextInt(shares.size())) : shares;
            };
            assertEquals(100, sum(shares), shares.toString());
            for (int share : shares) assertTrue(share >= Shares.MINIMUM, shares.toString());
        }
    }

    @Test void refusesPartsThatMakeNoSense() {
        assertThrows(IllegalArgumentException.class, () -> Shares.ofParts(List.of(1, 0)));
        var many = new ArrayList<Integer>();
        for (int i = 0; i < 101; i++) many.add(1);
        assertThrows(IllegalArgumentException.class, () -> Shares.ofParts(many));
    }
}
