package dev.observatory.spawner;

/**
 * What a spawner's attempt odds mean for output, following Minecraft 1.21.1 {@code BaseSpawner.serverTick}.
 *
 * <p>When the timer reaches 0 the spawner makes {@code attempts} tries in one tick. If at least one mob spawns,
 * the timer resets to {@code minDelay + nextInt(maxDelay - minDelay)}; if none does, the timer stays at 0 and the
 * spawner tries again on the next tick. Low odds therefore mostly mean fewer mobs per cycle, not fewer cycles.
 * This ignores the nearby-mob limit, which ends a cycle early once enough mobs of the kind are near.
 */
public record SpawnRate(double perCycle, double ticksPerCycle, double perMinute) {
    public static final SpawnRate NONE = new SpawnRate(0, Double.POSITIVE_INFINITY, 0);

    /** The expected rate for each attempt passing with chance {@code pass}, independently. */
    public static SpawnRate of(double pass, int attempts, int minDelay, int maxDelay) {
        if (!(pass > 0) || attempts <= 0) return NONE;
        double p = Math.min(1, pass);
        double anySpawn = 1 - Math.pow(1 - p, attempts);
        double perCycle = attempts * p / anySpawn;
        double ticks = meanDelay(minDelay, maxDelay) + 1 / anySpawn;
        return new SpawnRate(perCycle, ticks, perCycle / ticks * 1200);
    }

    /** The mean timer reset: {@code minDelay} when the range is empty, else uniform over [min, max - 1]. */
    public static double meanDelay(int minDelay, int maxDelay) {
        return maxDelay <= minDelay ? minDelay : minDelay + (maxDelay - minDelay - 1) / 2.0;
    }
}
