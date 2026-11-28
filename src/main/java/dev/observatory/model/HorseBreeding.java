package dev.observatory.model;

import dev.observatory.model.InspectionData.HorseView;

/** Vanilla Java 1.21.1 offspring distribution, calculated without using a game random source. */
public final class HorseBreeding {
    private static final double CROSS_FACTOR = 0.15;
    private static final double MIN_HEALTH = 15.0;
    private static final double MAX_HEALTH = 30.0;
    private static final double MIN_SPEED = (float)(0.45F * 0.25);
    private static final double MAX_SPEED = (float)((0.45F + 0.3 + 0.3 + 0.3) * 0.25);
    private static final double MIN_JUMP = 0.4F;
    private static final double MAX_JUMP = (float)(0.4F + 0.2 + 0.2 + 0.2);

    public record Prediction(double minimum, double maximum, double chanceAboveBetterParent) {}
    public record Comparison(Prediction health, Prediction speed, Prediction jump) {}

    private HorseBreeding() {}

    public static Comparison compare(HorseView first, HorseView second) {
        return new Comparison(predict(first.baseHealth(), second.baseHealth(), MIN_HEALTH, MAX_HEALTH),
                predict(first.baseSpeed(), second.baseSpeed(), MIN_SPEED, MAX_SPEED),
                predict(first.baseJump(), second.baseJump(), MIN_JUMP, MAX_JUMP));
    }

    private static Prediction predict(double first, double second, double lower, double upper) {
        double threshold = Math.max(first, second);
        double extension = CROSS_FACTOR * (upper - lower);
        double rawMinimum = Math.clamp(Math.min(first, second), lower, upper) - extension;
        double rawMaximum = Math.clamp(threshold, lower, upper) + extension;
        double minimum = Math.max(lower, rawMinimum);
        double maximum = Math.min(upper, rawMaximum);
        if (threshold <= lower) return new Prediction(minimum, maximum, 1.0);
        if (threshold >= upper) return new Prediction(minimum, maximum, 0.0);

        // Reflection at either attribute bound maps two raw intervals above the threshold.
        // The CDF uses the continuous distribution of the mean of three uniform draws.
        double reflectedLowerTail = rawCdf(2 * lower - threshold, rawMinimum, rawMaximum);
        double withinAndAbove = rawCdf(2 * upper - threshold, rawMinimum, rawMaximum)
                - rawCdf(threshold, rawMinimum, rawMaximum);
        return new Prediction(minimum, maximum, Math.clamp(reflectedLowerTail + withinAndAbove, 0.0, 1.0));
    }

    private static double rawCdf(double position, double rawMinimum, double rawMaximum) {
        double sum = 3 * (position - rawMinimum) / (rawMaximum - rawMinimum);
        if (sum <= 0) return 0.0;
        if (sum >= 3) return 1.0;
        // Symmetry lets the lower-half polynomial handle both halves without cancellation.
        double lowerHalf = Math.min(sum, 3 - sum);
        double cdf = (cube(lowerHalf) - 3 * cube(Math.max(0, lowerHalf - 1))) / 6;
        return sum > 1.5 ? 1 - cdf : cdf;
    }

    private static double cube(double value) { return value * value * value; }
}
