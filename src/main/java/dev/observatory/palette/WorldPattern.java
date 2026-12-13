package dev.observatory.palette;

import dev.observatory.palette.WallPattern.Style;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Which entry of a mix or gradient belongs at a block in the world. The answer depends only on the
 * block's coordinates, so a surface comes out the same whatever order its blocks are placed in, and
 * a build can be continued later. Mixes use three-dimensional noise, so walls, floors and slopes
 * all show patches of the same size as the preview wall; gradients follow a {@link GradientSpan}.
 */
public final class WorldPattern implements BlockPattern {
    /** Noise samples taken to find each entry's share of the noise range. */
    private static final int SAMPLE_SIDE = 24, SAMPLE_SPACING = 3;

    private final Style style;
    private final long seed;
    private final double fade;
    private final int entries;
    /** For mixes: the noise value below which each entry but the last is chosen. */
    private final double[] thresholds;
    /** For gradients: where the steps lie, or null until a start is set. */
    private final GradientSpan span;

    private WorldPattern(Style style, long seed, double fade, int entries, double[] thresholds, GradientSpan span) {
        this.style = style;
        this.seed = seed;
        this.fade = fade;
        this.entries = entries;
        this.thresholds = thresholds;
        this.span = span;
    }

    /**
     * A mix laid out like {@link WallPattern#layout}, in proportion to {@code weights}.
     *
     * @param style {@link Style#SCATTER}, {@link Style#PATCHES} or {@link Style#FADE}
     */
    public static WorldPattern mix(List<Integer> weights, Style style, long seed, double fade) {
        Objects.requireNonNull(style, "style");
        if (style == Style.BANDS || style == Style.BLEND) throw new IllegalArgumentException("A mix cannot use " + style);
        if (!(fade >= 0 && fade <= 1)) throw new IllegalArgumentException("Fade must be 0 to 1");
        if (weights.isEmpty() || weights.stream().anyMatch(weight -> weight < 0)
                || weights.stream().mapToInt(Integer::intValue).sum() <= 0) {
            throw new IllegalArgumentException("Weights must be non-negative and not all zero");
        }
        var pattern = new WorldPattern(style, seed, fade, weights.size(), new double[0], null);
        double[] samples = new double[SAMPLE_SIDE * SAMPLE_SIDE * SAMPLE_SIDE];
        int n = 0;
        for (int x = 0; x < SAMPLE_SIDE; x++) {
            for (int y = 0; y < SAMPLE_SIDE; y++) {
                for (int z = 0; z < SAMPLE_SIDE; z++) {
                    samples[n++] = pattern.noise(x * SAMPLE_SPACING, y * SAMPLE_SPACING, z * SAMPLE_SPACING);
                }
            }
        }
        Arrays.sort(samples);
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        double[] thresholds = new double[weights.size() - 1];
        int cumulative = 0;
        for (int i = 0; i < thresholds.length; i++) {
            cumulative += weights.get(i);
            int at = (int) Math.round((double) cumulative / total * samples.length);
            thresholds[i] = at >= samples.length ? Double.POSITIVE_INFINITY : samples[at];
        }
        return new WorldPattern(style, seed, fade, weights.size(), thresholds, null);
    }

    /**
     * A gradient of {@code steps} entries, the first at the span's start.
     *
     * @param style {@link Style#BANDS} for clean steps or {@link Style#BLEND} for steps whose edges mix
     * @param span where the steps lie, or null while the start has not been set
     */
    public static WorldPattern gradient(int steps, Style style, long seed, GradientSpan span) {
        Objects.requireNonNull(style, "style");
        if (style != Style.BANDS && style != Style.BLEND) throw new IllegalArgumentException("A gradient cannot use " + style);
        if (steps < 1) throw new IllegalArgumentException("A gradient needs at least one step");
        return new WorldPattern(style, seed, 0, steps, null, span);
    }

    @Override public boolean gradient() { return thresholds == null; }

    @Override public int entries() { return entries; }

    public Style style() { return style; }

    public long seed() { return seed; }

    /** Null for a mix, or for a gradient whose start has not been set. */
    public GradientSpan span() { return span; }

    /** True when every block has an entry; false for a gradient without a span. */
    @Override public boolean ready() { return !gradient() || span != null; }

    /** The entry for the block at these coordinates, or -1 when the pattern is not {@link #ready()}. */
    @Override public int at(int x, int y, int z) {
        if (gradient()) {
            if (span == null) return -1;
            double position = span.position(x, y, z, entries);
            if (style == Style.BLEND) {
                position += (PatternNoise.smooth(x / 1.7, y / 1.7, z / 1.7, seed) - 0.5) * 0.7
                        + (PatternNoise.hash(x, y, z, seed ^ 0x5DEECE66DL) - 0.5) * 0.6;
            }
            return Math.max(0, Math.min(entries - 1, (int) Math.floor(position)));
        }
        double value = noise(x, y, z);
        for (int i = 0; i < thresholds.length; i++) if (value < thresholds[i]) return i;
        return entries - 1;
    }

    private double noise(int x, int y, int z) {
        return switch (style) {
            case SCATTER -> PatternNoise.hash(x, y, z, seed);
            case PATCHES -> {
                double scale = WallPattern.PATCH_SCALE, half = scale / 2;
                yield PatternNoise.smooth(x / scale, y / scale, z / scale, seed) * 0.75
                        + PatternNoise.smooth(x / half, y / half, z / half, seed + 1) * 0.25;
            }
            case FADE -> {
                double scale = WallPattern.FADE_SCALE, half = scale / 2;
                yield PatternNoise.smooth(x / scale, y / scale, z / scale, seed) * 0.85
                        + PatternNoise.smooth(x / half, y / half, z / half, seed + 1) * 0.15
                        + (PatternNoise.hash(x, y, z, seed ^ 0x2545F4914F6CDD1DL) - 0.5) * WallPattern.FADE_JITTER * fade;
            }
            case BANDS, BLEND -> throw new IllegalStateException("Not a mix style: " + style);
        };
    }
}
