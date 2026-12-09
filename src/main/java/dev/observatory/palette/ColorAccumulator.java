package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;

/**
 * Weighted average of sRGB samples, taken in linear light so that a checkerboard of black and white
 * averages to the grey it looks like from a distance. Also tracks how far samples spread from that
 * average in OKLab, which separates plain textures from busy ones of the same overall color.
 */
public final class ColorAccumulator {
    private double weight, red, green, blue;
    private double labL, labA, labB, labSquares;

    /** Adds one sRGB sample; {@code weight} is usually the pixel's alpha from 0 to 1. */
    public void add(int rgb, double weight) {
        if (!(weight > 0)) return;
        double r = ColorMath.linear(rgb >> 16), g = ColorMath.linear(rgb >> 8), b = ColorMath.linear(rgb);
        OkLab lab = ColorMath.fromLinear(r, g, b);
        this.weight += weight;
        red += r * weight;
        green += g * weight;
        blue += b * weight;
        labL += lab.l() * weight;
        labA += lab.a() * weight;
        labB += lab.b() * weight;
        labSquares += (lab.l() * lab.l() + lab.a() * lab.a() + lab.b() * lab.b()) * weight;
    }

    /** Adds another accumulator's samples with their weights multiplied by {@code scale}. */
    public void addAll(ColorAccumulator other, double scale) {
        if (!(scale > 0) || other.weight == 0) return;
        weight += other.weight * scale;
        red += other.red * scale;
        green += other.green * scale;
        blue += other.blue * scale;
        labL += other.labL * scale;
        labA += other.labA * scale;
        labB += other.labB * scale;
        labSquares += other.labSquares * scale;
    }

    public boolean isEmpty() { return weight <= 0; }

    public double weight() { return weight; }

    /** The average color, or black when nothing was added. */
    public int rgb() {
        if (isEmpty()) return 0;
        return ColorMath.fromLinearRgb(red / weight, green / weight, blue / weight);
    }

    /**
     * Root-mean-square OKLab distance of the samples from their mean. Measured on vanilla 1.21.1
     * textures: about 0.003 for concrete, 0.04 for stone and wool, 0.08 for oak planks and bricks, and
     * 0.1 or more for cobblestone, diorite and ores.
     */
    public double variation() {
        if (isEmpty()) return 0;
        double l = labL / weight, a = labA / weight, b = labB / weight;
        double spread = labSquares / weight - (l * l + a * a + b * b);
        return spread > 0 ? Math.sqrt(spread) : 0;
    }
}
