package dev.observatory.palette;

import java.util.Arrays;
import java.util.List;

/**
 * Lays out a preview wall of blocks. Every layout is deterministic for a given seed, so a preview
 * does not flicker between frames and "Shuffle" is just a new seed.
 */
public final class WallPattern {
    public static final int MAX_SIZE = 64;
    /** Patch size in cells for {@link Style#PATCHES}. */
    private static final double PATCH_SCALE = 2.6;
    /** Patch size in cells for {@link Style#FADE}: larger, so patches read as separate spots. */
    private static final double FADE_SCALE = 3.4;
    /** How far the widest fade stirs neighboring shades together, as a part of the noise range. */
    private static final double FADE_JITTER = 0.34;

    public enum Style {
        /** Left to right, one column band per entry, as wide as its weight. */
        BANDS,
        /**
         * Like bands, but neighboring bands mix where they meet. With equal weights a cell only ever
         * takes the band it is in or a neighboring one.
         */
        BLEND,
        /** Each block placed at random, in proportion to its weight. */
        SCATTER,
        /**
         * Clumps of each block, in proportion to its weight. Neighbors in the list touch most, so
         * order the entries by lightness for patches that shade naturally.
         */
        PATCHES,
        /**
         * Patches that fade into their surroundings: like {@link #PATCHES}, but larger, and where two
         * shades meet their cells are stirred together over a band whose width is the layout's
         * {@code fade}. Order the entries with {@link Variation#fadeOrder} so the base lies between
         * its darker and lighter blocks.
         */
        FADE
    }

    private WallPattern() {}

    /**
     * @param weights one non-negative weight per entry, at least one of them positive
     * @return the entry index of each cell, row by row from the top-left corner
     */
    public static int[] layout(List<Integer> weights, int width, int height, Style style, long seed) {
        return layout(weights, width, height, style, seed, 0.5);
    }

    /**
     * @param fade for {@link Style#FADE}, how wide the band is where neighboring shades mix: 0 for
     *     crisp patch edges, 1 for the widest fade. Other styles ignore it.
     */
    public static int[] layout(List<Integer> weights, int width, int height, Style style, long seed, double fade) {
        if (!(fade >= 0 && fade <= 1)) throw new IllegalArgumentException("Fade must be 0 to 1");
        if (weights.isEmpty() || weights.stream().anyMatch(weight -> weight < 0)
                || weights.stream().mapToInt(Integer::intValue).sum() <= 0) {
            throw new IllegalArgumentException("Weights must be non-negative and not all zero");
        }
        if (width < 1 || height < 1 || width > MAX_SIZE || height > MAX_SIZE) {
            throw new IllegalArgumentException("Wall size must be 1 to " + MAX_SIZE);
        }
        return switch (style) {
            case BANDS -> bands(weights, width, height, (x, y) -> 0);
            case BLEND -> {
                double band = 1.0 / weights.size();
                yield bands(weights, width, height, (x, y) ->
                        ((smooth(x / 1.7, y / 1.7, seed) - 0.5) * 0.7 + (hash(x, y, seed ^ 0x5DEECE66DL) - 0.5) * 0.6) * band);
            }
            case SCATTER -> ranked(weights, width, height, (x, y) -> hash(x, y, seed));
            case PATCHES -> ranked(weights, width, height, (x, y) ->
                    smooth(x / PATCH_SCALE, y / PATCH_SCALE, seed) * 0.75
                            + smooth(x / (PATCH_SCALE / 2), y / (PATCH_SCALE / 2), seed + 1) * 0.25);
            case FADE -> ranked(weights, width, height, (x, y) ->
                    smooth(x / FADE_SCALE, y / FADE_SCALE, seed) * 0.85
                            + smooth(x / (FADE_SCALE / 2), y / (FADE_SCALE / 2), seed + 1) * 0.15
                            + (hash(x, y, seed ^ 0x2545F4914F6CDD1DL) - 0.5) * FADE_JITTER * fade);
        };
    }

    /**
     * Whole cell counts in proportion to the weights that add up to {@code cells}; leftover cells
     * go to the largest remainders, earlier entries first on a tie.
     */
    public static int[] shares(List<Integer> weights, int cells) {
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        int[] counts = new int[weights.size()];
        double[] remainders = new double[weights.size()];
        int given = 0;
        for (int i = 0; i < counts.length; i++) {
            double exact = (double) cells * weights.get(i) / total;
            counts[i] = (int) Math.floor(exact);
            remainders[i] = exact - counts[i];
            given += counts[i];
        }
        while (given < cells) {
            int best = 0;
            for (int i = 1; i < counts.length; i++) if (remainders[i] > remainders[best]) best = i;
            counts[best]++;
            remainders[best] = -1;
            given++;
        }
        return counts;
    }

    private interface Field { double at(int x, int y); }

    /** Each column belongs to the entry whose share of the width covers its middle, nudged by {@code offset}. */
    private static int[] bands(List<Integer> weights, int width, int height, Field offset) {
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        double[] ends = new double[weights.size()];
        double sum = 0;
        for (int i = 0; i < ends.length; i++) {
            sum += weights.get(i);
            ends[i] = sum / total;
        }
        int[] cells = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double position = Math.max(0, Math.min(0.999999, (x + 0.5) / width + offset.at(x, y)));
                int entry = 0;
                while (entry < ends.length - 1 && (position >= ends[entry] || weights.get(entry) == 0)) entry++;
                cells[y * width + x] = entry;
            }
        }
        return cells;
    }

    /** Ranks cells by a noise field and hands them out in order, so each entry gets exactly its share. */
    private static int[] ranked(List<Integer> weights, int width, int height, Field noise) {
        int size = width * height;
        Integer[] order = new Integer[size];
        double[] values = new double[size];
        for (int i = 0; i < size; i++) {
            order[i] = i;
            values[i] = noise.at(i % width, i / width);
        }
        Arrays.sort(order, (first, second) -> {
            int compared = Double.compare(values[first], values[second]);
            return compared != 0 ? compared : Integer.compare(first, second);
        });
        int[] counts = shares(weights, size);
        int[] cells = new int[size];
        int entry = 0, used = 0;
        for (int cell : order) {
            while (used >= counts[entry]) {
                entry++;
                used = 0;
            }
            cells[cell] = entry;
            used++;
        }
        return cells;
    }

    /** A repeatable pseudo-random value from 0 to 1 for one cell. */
    static double hash(int x, int y, long seed) {
        long value = seed * 0x9E3779B97F4A7C15L + x * 0xC2B2AE3D27D4EB4FL + y * 0x165667B19E3779F9L;
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (value >>> 11) * 0x1.0p-53;
    }

    /** Value noise: random values on a grid, smoothly interpolated between grid points. */
    static double smooth(double x, double y, long seed) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        double tx = fade(x - x0), ty = fade(y - y0);
        double top = lerp(hash(x0, y0, seed), hash(x0 + 1, y0, seed), tx);
        double bottom = lerp(hash(x0, y0 + 1, seed), hash(x0 + 1, y0 + 1, seed), tx);
        return lerp(top, bottom, ty);
    }

    private static double fade(double t) { return t * t * (3 - 2 * t); }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
