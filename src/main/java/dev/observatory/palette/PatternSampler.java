package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.SpriteSampler.PixelImage;
import dev.observatory.palette.SpriteSampler.PixelRect;
import java.util.function.IntBinaryOperator;

/**
 * Measures a {@link TexturePattern} from a rectangle of a block texture. Larger textures, such as a
 * 32× resource pack's, are first averaged down to cells of the same size a 16-pixel texture has, so
 * a pattern does not depend on texture resolution. Only the first frame of an animation is read.
 */
public final class PatternSampler {
    /** Cells along the shorter side of a full face. */
    public static final int GRID = 16;
    /** A cell counts when at least this much of it is opaque. */
    private static final double MIN_COVERAGE = 0.5;

    private PatternSampler() {}

    /**
     * @param tint {@code 0xRRGGBB} multiplied into each pixel, or {@code 0xFFFFFF} for none
     * @return {@link TexturePattern#UNKNOWN} when fewer than four cells are opaque
     */
    public static TexturePattern measure(PixelImage image, int frameWidth, int frameHeight, PixelRect rect, int tint) {
        if (frameWidth <= 0 || frameHeight <= 0) return TexturePattern.UNKNOWN;
        PixelRect area = rect.clamp(Math.min(frameWidth, image.width()), Math.min(frameHeight, image.height()));
        int width = area.right() - area.left(), height = area.bottom() - area.top();
        int cell = Math.max(1, Math.min(width, height) / GRID);
        int columns = width / cell, rows = height / cell;
        if (columns < 2 || rows < 2) return TexturePattern.UNKNOWN;
        OkLab[] cells = new OkLab[columns * rows];
        int tr = tint >> 16 & 0xFF, tg = tint >> 8 & 0xFF, tb = tint & 0xFF;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                double red = 0, green = 0, blue = 0, alpha = 0;
                for (int y = 0; y < cell; y++) {
                    for (int x = 0; x < cell; x++) {
                        int abgr = image.abgr(area.left() + column * cell + x, area.top() + row * cell + y);
                        double weight = (abgr >>> 24) / 255.0;
                        if (weight == 0) continue;
                        red += ColorMath.linear((abgr & 0xFF) * tr / 255) * weight;
                        green += ColorMath.linear((abgr >> 8 & 0xFF) * tg / 255) * weight;
                        blue += ColorMath.linear((abgr >> 16 & 0xFF) * tb / 255) * weight;
                        alpha += weight;
                    }
                }
                if (alpha >= MIN_COVERAGE * cell * cell) {
                    cells[row * columns + column] = ColorMath.fromLinear(red / alpha, green / alpha, blue / alpha);
                }
            }
        }
        return measure(cells, columns, rows);
    }

    /** The pattern of a grid of cells in row-major order; null cells are transparent. */
    static TexturePattern measure(OkLab[] cells, int columns, int rows) {
        // Plain arrays rather than boxed lists: this runs once per texture while the catalog builds.
        double[] lightness = new double[cells.length], a = new double[cells.length], b = new double[cells.length];
        int count = 0;
        double steps = 0;
        int pairs = 0;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                OkLab here = cells[row * columns + column];
                if (here == null) continue;
                lightness[count] = here.l();
                a[count] = here.a();
                b[count] = here.b();
                count++;
                OkLab right = column + 1 < columns ? cells[row * columns + column + 1] : null;
                OkLab below = row + 1 < rows ? cells[(row + 1) * columns + column] : null;
                if (right != null) {
                    steps += Math.abs(here.l() - right.l());
                    pairs++;
                }
                if (below != null) {
                    steps += Math.abs(here.l() - below.l());
                    pairs++;
                }
            }
        }
        if (count < 4) return TexturePattern.UNKNOWN;
        double chroma = Math.sqrt(square(deviation(a, count)) + square(deviation(b, count)));
        double diagonals = 0;
        if (columns == rows) {
            int size = columns;
            diagonals = Math.max(profile(cells, columns, rows, size, (x, y) -> (x + y) % size, size / 4),
                    profile(cells, columns, rows, size, (x, y) -> (x - y + size) % size, size / 4));
        }
        int blockWidth = Math.max(1, columns / 4), blockHeight = Math.max(1, rows / 4);
        int blocksAcross = (columns + blockWidth - 1) / blockWidth, blocksDown = (rows + blockHeight - 1) / blockHeight;
        double coarse = profile(cells, columns, rows, blocksAcross * blocksDown,
                (x, y) -> y / blockHeight * blocksAcross + x / blockWidth, (blockWidth * blockHeight + 1) / 2);
        return new TexturePattern(deviation(lightness, count), chroma, pairs == 0 ? 0 : steps / pairs,
                profile(cells, columns, rows, rows, (x, y) -> y, columns / 4),
                profile(cells, columns, rows, columns, (x, y) -> x, rows / 4), diagonals, coarse);
    }

    /**
     * The spread of the average lightness of each group of cells, such as each row. {@code group}
     * maps a cell to a group from 0 to {@code groups} − 1. Groups with fewer than {@code minimum}
     * opaque cells are left out.
     */
    private static double profile(OkLab[] cells, int columns, int rows, int groups, IntBinaryOperator group, int minimum) {
        double[] sums = new double[groups];
        int[] counts = new int[groups];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < columns; x++) {
                OkLab cell = cells[y * columns + x];
                if (cell == null) continue;
                int index = group.applyAsInt(x, y);
                sums[index] += cell.l();
                counts[index]++;
            }
        }
        double[] means = new double[groups];
        int kept = 0;
        for (int i = 0; i < groups; i++) if (counts[i] >= Math.max(1, minimum)) means[kept++] = sums[i] / counts[i];
        return deviation(means, kept);
    }

    /** Population standard deviation of the first {@code count} values. */
    private static double deviation(double[] values, int count) {
        if (count < 2) return 0;
        double mean = 0;
        for (int i = 0; i < count; i++) mean += values[i];
        mean /= count;
        double sum = 0;
        for (int i = 0; i < count; i++) sum += square(values[i] - mean);
        return Math.sqrt(sum / count);
    }

    private static double square(double value) { return value * value; }
}
