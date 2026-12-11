package dev.observatory.spawner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** The rate formula against a tick-by-tick replay of the spawner's timer and retries. */
class SpawnRateTest {
    @Test
    void replayedTimerMatchesTheFormula() {
        var random = new Random(5);
        for (double pass : new double[] {1.0, 0.6, 0.25, 0.05}) {
            int attempts = 4, minDelay = 200, maxDelay = 800;
            long ticks = 4_000_000, spawned = 0;
            int timer = 0;
            for (long tick = 0; tick < ticks; tick++) {
                if (timer > 0) {
                    timer--;
                    continue;
                }
                int now = 0;
                for (int i = 0; i < attempts; i++) if (random.nextDouble() < pass) now++;
                // BaseSpawner.serverTick resets the timer only after a spawn; otherwise it tries again next tick.
                if (now > 0) timer = minDelay + random.nextInt(maxDelay - minDelay);
                spawned += now;
            }
            double perMinute = spawned * 1200.0 / ticks;
            var rate = SpawnRate.of(pass, attempts, minDelay, maxDelay);
            assertEquals(rate.perMinute(), perMinute, rate.perMinute() * 0.02, "Pass " + pass);
        }
    }

    @Test
    void lowOddsMostlyShrinkEachCycle() {
        var full = SpawnRate.of(1, 4, 200, 800);
        assertEquals(4, full.perCycle(), 1e-12);
        assertEquals(500.5, full.ticksPerCycle(), 1e-12);
        var thin = SpawnRate.of(0.05, 4, 200, 800);
        assertEquals(0.2 / (1 - Math.pow(0.95, 4)), thin.perCycle(), 1e-12);
        assertEquals(SpawnRate.NONE, SpawnRate.of(0, 4, 200, 800));
        assertEquals(SpawnRate.NONE, SpawnRate.of(0.5, 0, 200, 800));
        assertEquals(20, SpawnRate.meanDelay(20, 20));
        assertEquals(20, SpawnRate.meanDelay(20, 10), "An empty range resets to the minimum");
    }
}
