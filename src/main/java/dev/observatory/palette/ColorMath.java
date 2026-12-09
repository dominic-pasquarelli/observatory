package dev.observatory.palette;

import java.util.Locale;
import java.util.OptionalInt;

/**
 * sRGB parsing and conversion to OKLab, a perceptual space where straight-line distance tracks how
 * different two colors look and straight-line interpolation gives even-looking gradients.
 * Colors are packed {@code 0xRRGGBB} integers; alpha is ignored.
 */
public final class ColorMath {
    private static final double[] LINEAR = new double[256];

    static {
        for (int value = 0; value < 256; value++) LINEAR[value] = decode(value / 255.0);
    }

    private ColorMath() {}

    /** A color in OKLab: lightness 0–1, and green–red and blue–yellow axes roughly ±0.4. */
    public record OkLab(double l, double a, double b) {
        public double chroma() { return Math.hypot(a, b); }

        /** Hue angle in radians; meaningless when chroma is near zero. */
        public double hue() { return Math.atan2(b, a); }

        public double distance(OkLab other) {
            double dl = l - other.l, da = a - other.a, db = b - other.b;
            return Math.sqrt(dl * dl + da * da + db * db);
        }

        public OkLab mix(OkLab other, double t) {
            return new OkLab(l + (other.l - l) * t, a + (other.a - a) * t, b + (other.b - b) * t);
        }

        static OkLab polar(double l, double chroma, double hue) {
            return new OkLab(l, chroma * Math.cos(hue), chroma * Math.sin(hue));
        }
    }

    /**
     * Reads {@code #RGB}, {@code #RRGGBB}, {@code 0xRRGGBB} or six bare hex digits. Three bare
     * digits are refused so that short words such as "bed" stay block searches.
     */
    public static OptionalInt parseHex(String text) {
        if (text == null) return OptionalInt.empty();
        String value = text.trim();
        boolean prefixed = false;
        if (value.startsWith("#")) {
            value = value.substring(1);
            prefixed = true;
        } else if (value.startsWith("0x") || value.startsWith("0X")) {
            value = value.substring(2);
            if (value.length() != 6) return OptionalInt.empty();
        }
        if (value.length() == 3 && prefixed) {
            if (!hexDigits(value)) return OptionalInt.empty();
            int r = Character.digit(value.charAt(0), 16), g = Character.digit(value.charAt(1), 16),
                    b = Character.digit(value.charAt(2), 16);
            return OptionalInt.of(r * 0x110000 | g * 0x1100 | b * 0x11);
        }
        if (value.length() != 6 || !hexDigits(value)) return OptionalInt.empty();
        return OptionalInt.of(Integer.parseInt(value, 16));
    }

    private static boolean hexDigits(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.digit(value.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    /** {@code #RRGGBB} in upper case. */
    public static String hex(int rgb) { return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF); }

    /** Linear-light value of one 0–255 sRGB channel. */
    public static double linear(int channel) { return LINEAR[channel & 0xFF]; }

    public static OkLab toOkLab(int rgb) {
        return fromLinear(linear(rgb >> 16), linear(rgb >> 8), linear(rgb));
    }

    public static OkLab fromLinear(double red, double green, double blue) {
        double l = Math.cbrt(0.4122214708 * red + 0.5363325363 * green + 0.0514459929 * blue);
        double m = Math.cbrt(0.2119034982 * red + 0.6806995451 * green + 0.1073969566 * blue);
        double s = Math.cbrt(0.0883024619 * red + 0.2817188376 * green + 0.6299787005 * blue);
        return new OkLab(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
    }

    /** Linear-light red, green and blue; values outside 0–1 mean the color is outside sRGB. */
    static double[] toLinear(OkLab color) {
        double l = color.l() + 0.3963377774 * color.a() + 0.2158037573 * color.b();
        double m = color.l() - 0.1055613458 * color.a() - 0.0638541728 * color.b();
        double s = color.l() - 0.0894841775 * color.a() - 1.2914855480 * color.b();
        l = l * l * l;
        m = m * m * m;
        s = s * s * s;
        return new double[] {
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s};
    }

    public static boolean inGamut(OkLab color) {
        for (double channel : toLinear(color)) {
            if (channel < -1e-4 || channel > 1 + 1e-4) return false;
        }
        return true;
    }

    /**
     * The nearest displayable sRGB color with the same lightness and hue: chroma is reduced until
     * every channel fits, so a rotated or interpolated color never shifts hue when clipped.
     */
    public static int toRgb(OkLab color) {
        double lightness = Math.max(0, Math.min(1, color.l()));
        OkLab target = new OkLab(lightness, color.a(), color.b());
        if (!inGamut(target)) {
            double low = 0, high = target.chroma(), hue = target.hue();
            for (int step = 0; step < 24; step++) {
                double middle = (low + high) / 2;
                if (inGamut(OkLab.polar(lightness, middle, hue))) low = middle;
                else high = middle;
            }
            target = OkLab.polar(lightness, low, hue);
        }
        double[] channels = toLinear(target);
        return encode(channels[0]) << 16 | encode(channels[1]) << 8 | encode(channels[2]);
    }

    /** Packs linear-light channels, clamping each to the displayable range. */
    public static int fromLinearRgb(double red, double green, double blue) {
        return encode(red) << 16 | encode(green) << 8 | encode(blue);
    }

    /**
     * OKLab distance between two sRGB colors, times 100 so that lightness reads on a 0–100 scale.
     * As a rough guide only, differences below about 2 are hard to tell apart side by side.
     */
    public static double deltaE(int first, int second) {
        return toOkLab(first).distance(toOkLab(second)) * 100;
    }

    private static double decode(double value) {
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static int encode(double linear) {
        double clamped = Math.max(0, Math.min(1, linear));
        double value = clamped <= 0.0031308 ? clamped * 12.92 : 1.055 * Math.pow(clamped, 1 / 2.4) - 0.055;
        return (int) Math.round(value * 255);
    }
}
