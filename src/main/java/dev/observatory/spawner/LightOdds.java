package dev.observatory.spawner;

/**
 * The chance that a spawn position passes Minecraft 1.21.1's light rules, from light levels read on the server.
 *
 * <p>{@code Monster.isDarkEnoughToSpawn} rolls twice: it fails when sky light exceeds {@code nextInt(32)}, and it
 * needs the raw brightness at or below a sample of the dimension's {@code monster_spawn_light_level} provider.
 * Block light above the dimension's limit always fails. Walking monsters also check their walk-target value,
 * a float formula with no roll. Pure arithmetic over plain numbers.
 */
public final class LightOdds {
    private LightOdds() {}

    /** The chance the sky roll passes: the engine fails when {@code sky > nextInt(32)}. */
    public static double skyPass(int sky) {
        if (sky <= 0) return 1;
        if (sky >= 32) return 0;
        return (32.0 - sky) / 32.0;
    }

    /**
     * The chance {@code raw <= sample}, where {@code atLeast[k]} is the chance the provider samples {@code k} or
     * more. Levels past the table's end have chance 0. Brightness is never below 0.
     */
    public static double rawPass(int raw, double[] atLeast) {
        int level = Math.max(0, raw);
        return level < atLeast.length ? atLeast[level] : 0;
    }

    /**
     * The chance {@code isDarkEnoughToSpawn} passes. {@code raw} is the brightness the engine reads for this
     * weather: with the thunder darkening of 10 while it thunders, otherwise the level's current darkening.
     */
    public static double monsterLight(int sky, int block, int blockLimit, int raw, double[] atLeast) {
        if (blockLimit < 15 && block > blockLimit) return 0;
        return skyPass(sky) * rawPass(raw, atLeast);
    }

    /**
     * Whether a walking monster's own {@code checkSpawnRules} passes: its walk-target value
     * {@code 0.5 - lightValue} must not be negative. Computed in float in the engine's order, because the
     * rounding decides the boundary level.
     */
    public static boolean walkTargetPasses(int raw, float ambientLight) {
        float f = (float) raw / 15.0F;
        float f1 = f / (4.0F - 3.0F * f);
        float value = f1 + ambientLight * (1.0F - f1);
        float cost = value - 0.5F;
        return -cost >= 0.0F;
    }

    /** {@code atLeast} for a provider that samples every integer from min to max with the same chance. */
    public static double[] uniform(int min, int max) {
        if (max < min) throw new IllegalArgumentException("Empty light range");
        var atLeast = new double[Math.max(0, max) + 2];
        double count = max - min + 1.0;
        for (int k = 0; k < atLeast.length; k++) {
            atLeast[k] = k <= min ? 1 : k > max ? 0 : (max - k + 1) / count;
        }
        return atLeast;
    }

    /** {@code atLeast} built from sampled values, for providers whose distribution is not written out. */
    public static double[] sampled(int[] values) {
        if (values.length == 0) throw new IllegalArgumentException("No samples");
        int highest = 0;
        for (int value : values) highest = Math.max(highest, value);
        var counts = new int[highest + 2];
        // A sample below 0 is never at or above a brightness, so it only adds to the total.
        for (int value : values) if (value >= 0) counts[value]++;
        var atLeast = new double[highest + 2];
        int above = 0;
        for (int k = atLeast.length - 1; k >= 0; k--) {
            above += counts[k];
            atLeast[k] = (double) above / values.length;
        }
        return atLeast;
    }
}
