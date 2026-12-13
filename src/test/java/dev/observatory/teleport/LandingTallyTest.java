package dev.observatory.teleport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.teleport.LandingTally.Key;
import dev.observatory.teleport.LandingTally.Outcome;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LandingTallyTest {
    @Test
    void sixtyFourTriesFailTogetherAsOftenAsASimulatedProjectileHit() {
        var tally = new LandingTally();
        tally.add(Outcome.LANDED, new Key(0, 0, 0), 0.06);
        tally.add(Outcome.NO_FLOOR, null, 0.94);
        var random = new Random(17);
        int hits = 200_000, allMissed = 0;
        for (int hit = 0; hit < hits; hit++) {
            boolean landed = false;
            // EnderMan.hurt: for (int i = 0; i < 64; i++) if (teleport()) return false;
            for (int i = 0; i < 64 && !landed; i++) landed = random.nextDouble() < 0.06;
            if (!landed) allMissed++;
        }
        assertEquals(tally.allFail(64, false), (double) allMissed / hits, 0.002);
    }

    @Test
    void unknownDrawsBoundTheProjectileOdds() {
        var tally = new LandingTally();
        tally.add(Outcome.LANDED, new Key(0, 0, 0), 0.01);
        tally.add(Outcome.UNKNOWN, null, 0.02);
        tally.add(Outcome.NO_FLOOR, null, 0.97);
        assertEquals(Math.pow(0.99, 64), tally.allFail(64, false), 1e-12);
        assertEquals(Math.pow(0.97, 64), tally.allFail(64, true), 1e-12);
        assertEquals(1, tally.counted(), 1e-12);
    }

    @Test
    void spotsKeepLandedAndFailedSharesApartWithTheFailureKind() {
        var tally = new LandingTally();
        var key = new Key(3, 70, -2);
        tally.add(Outcome.LANDED, key, 0.1);
        tally.add(Outcome.BLOCKED, key, 0.05);
        tally.add(Outcome.LIQUID, key, 0.02);
        tally.add(Outcome.NO_FLOOR, key, 0.5);
        var spot = tally.spots().get(key);
        assertEquals(0.1, spot.landed(), 1e-12);
        assertEquals(0.07, spot.failed(), 1e-12);
        assertEquals(LandingTally.FAILED_BLOCKED | LandingTally.FAILED_LIQUID, spot.failures());
        assertTrue(tally.spots().size() == 1, "Draws without a landing block aren't kept as spots");
        assertEquals(0.5, tally.total(Outcome.NO_FLOOR), 1e-12);
    }
}
