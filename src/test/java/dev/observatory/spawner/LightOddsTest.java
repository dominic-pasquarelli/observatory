package dev.observatory.spawner;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Light chances against the engine's two rolls; the walk-target rule's boundary level. */
class LightOddsTest {
    private static final double[] OVERWORLD = LightOdds.uniform(0, 7);

    @Test
    void rollsMatchARepeatedDarkCheck() {
        var random = new Random(3);
        for (int sky = 0; sky <= 15; sky += 5) {
            for (int raw = 0; raw <= 8; raw += 2) {
                int passed = 0, draws = 400_000;
                for (int i = 0; i < draws; i++) {
                    // Monster.isDarkEnoughToSpawn with block light 0 and the overworld's uniform 0..7 sample.
                    if (sky > random.nextInt(32)) continue;
                    if (raw <= random.nextInt(8)) passed++;
                }
                assertEquals(LightOdds.monsterLight(sky, 0, 0, raw, OVERWORLD), (double) passed / draws, 0.003,
                        "Sky " + sky + ", raw " + raw);
            }
        }
    }

    @Test
    void blockLightOverTheLimitAlwaysFails() {
        assertEquals(0, LightOdds.monsterLight(0, 1, 0, 1, OVERWORLD));
        assertEquals(7.0 / 8, LightOdds.monsterLight(0, 1, 15, 1, OVERWORLD), 1e-12,
                "A limit of 15 means block light is not checked, as in the Nether");
        assertEquals(1, LightOdds.monsterLight(0, 0, 0, 0, OVERWORLD));
        assertEquals(0, LightOdds.monsterLight(0, 0, 0, 8, OVERWORLD));
    }

    @Test
    void walkingMonstersNeedBrightnessElevenOrLess() {
        // Exact arithmetic would allow 12; the engine's float rounding puts that level just over 0.5.
        for (float ambient : new float[] {0.0F, 0.1F}) {
            for (int raw = 0; raw <= 11; raw++) assertTrue(LightOdds.walkTargetPasses(raw, ambient), "Raw " + raw);
            for (int raw = 12; raw <= 15; raw++) assertFalse(LightOdds.walkTargetPasses(raw, ambient), "Raw " + raw);
        }
    }

    @Test
    void sampledTablesMatchWrittenOutOnes() {
        var values = new int[8 * 1000];
        for (int i = 0; i < values.length; i++) values[i] = i % 8;
        assertArrayEquals(OVERWORLD, LightOdds.sampled(values), 1e-12);
        assertArrayEquals(new double[] {1, 1, 1, 1, 1, 1, 1, 1, 0}, LightOdds.uniform(7, 7), 1e-12);
        assertEquals(0.5, LightOdds.sampled(new int[] {-1, 3})[0], 1e-12, "A negative sample never passes");
    }
}
