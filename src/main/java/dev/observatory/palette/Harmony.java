package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;
import java.util.ArrayList;
import java.util.List;

/**
 * Color schemes built from one base color. Hue schemes turn the base around the OKLCh hue circle,
 * keeping its lightness and chroma; a color that does not fit in sRGB loses chroma, never hue.
 */
public enum Harmony {
    /** The base and the hue opposite it. */
    COMPLEMENTARY(0, 180),
    /** The base and its neighbors 30 degrees either side. */
    ANALOGOUS(0, -30, 30),
    /** Three hues a third of the circle apart. */
    TRIADIC(0, 120, 240),
    /** The base and the two hues beside its opposite. */
    SPLIT_COMPLEMENTARY(0, 150, 210),
    /** The same hue, darker and lighter. */
    TINTS_AND_SHADES();

    /** Below this OKLab chroma a color is so close to grey that its hue barely shows. */
    public static final double GREY_CHROMA = 0.02;
    private static final double[] LIGHTNESS_STEPS = {-0.30, -0.15, 0.15, 0.30};
    private final double[] turns;

    Harmony(double... degrees) { turns = degrees; }

    /** The scheme's colors, starting with the base itself. */
    public List<Integer> colors(int rgb) {
        int base = rgb & 0xFFFFFF;
        OkLab lab = ColorMath.toOkLab(base);
        var result = new ArrayList<Integer>();
        result.add(base);
        if (this == TINTS_AND_SHADES) {
            for (double step : LIGHTNESS_STEPS) {
                double lightness = lab.l() + step;
                if (lightness < 0.08 || lightness > 0.98) continue;
                result.add(ColorMath.toRgb(new OkLab(lightness, lab.a(), lab.b())));
            }
            return List.copyOf(result);
        }
        for (double degrees : turns) {
            if (degrees == 0) continue;
            result.add(ColorMath.toRgb(OkLab.polar(lab.l(), lab.chroma(), lab.hue() + Math.toRadians(degrees))));
        }
        return List.copyOf(result);
    }

    /** True when hue schemes would give near-identical greys; tints and shades still work. */
    public static boolean nearlyGrey(int rgb) { return ColorMath.toOkLab(rgb).chroma() < GREY_CHROMA; }
}
