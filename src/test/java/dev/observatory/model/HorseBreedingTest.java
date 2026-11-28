package dev.observatory.model;

import dev.observatory.model.InspectionData.HorseView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HorseBreedingTest {
    private static final double DELTA = 1.0E-8;

    @Test void identicalParentsAwayFromTheBoundsHaveSymmetricPredictions() {
        HorseView horse = horse(22.5, 0.22, 0.7);
        var prediction = HorseBreeding.compare(horse, horse);

        assertPrediction(prediction.health(), 20.25, 24.75, 0.5);
        assertPrediction(prediction.speed(), 0.18625, 0.25375, 0.5);
        assertPrediction(prediction.jump(), 0.61, 0.79, 0.5);
    }

    @Test void distantParentsUseTheBetterParentsAttributeAsThreshold() {
        HorseView first = horse(20.0, 0.2, 0.5);
        HorseView second = horse(24.0, 0.24, 0.65);
        var prediction = HorseBreeding.compare(first, second);
        double upperTailWidth = 3 * 2.25 / 8.5;

        assertPrediction(prediction.health(), 17.75, 26.25, Math.pow(upperTailWidth, 3) / 6);
        assertEquals(prediction, HorseBreeding.compare(second, first));
    }

    @Test void reflectionChangesTheOddsNearEitherBound() {
        HorseView low = horse(16, 0.22, 0.7);
        HorseView high = horse(29, 0.22, 0.7);

        assertPrediction(HorseBreeding.compare(low, low).health(), 15.0, 18.25, 0.5 + 1.0 / 1296);
        assertPrediction(HorseBreeding.compare(high, high).health(), 26.75, 30.0, 0.5 - 1.0 / 1296);
    }

    @Test void breedingClampsInputsButTheComparisonStillUsesActualObservedStats() {
        HorseView low = horse(10, 0.22, 0.7);
        HorseView high = horse(40, 0.22, 0.7);

        assertPrediction(HorseBreeding.compare(low, low).health(), 15.0, 17.25, 1.0);
        assertPrediction(HorseBreeding.compare(high, high).health(), 27.75, 30.0, 0.0);
        assertPrediction(HorseBreeding.compare(low, high).health(), 15.0, 30.0, 0.0);
    }

    private static HorseView horse(double health, double speed, double jump) {
        return new HorseView(health, speed, jump, true, true, 100, false);
    }

    private static void assertPrediction(HorseBreeding.Prediction prediction,
            double minimum, double maximum, double chance) {
        assertEquals(minimum, prediction.minimum(), DELTA);
        assertEquals(maximum, prediction.maximum(), DELTA);
        assertEquals(chance, prediction.chanceAboveBetterParent(), DELTA);
    }
}
