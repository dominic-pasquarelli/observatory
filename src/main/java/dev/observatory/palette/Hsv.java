package dev.observatory.palette;

/**
 * A color as hue, saturation and value, the way color pickers present it. Kept apart from the packed
 * RGB value so that a picker remembers its hue while saturation or value is zero.
 *
 * @param hue 0 to 360 degrees, red at 0
 * @param saturation 0 for grey to 1 for the pure hue
 * @param value 0 for black to 1 for full brightness
 */
public record Hsv(double hue, double saturation, double value) {
    public Hsv {
        hue = ((hue % 360) + 360) % 360;
        saturation = clamp(saturation);
        value = clamp(value);
    }

    private static double clamp(double value) { return Double.isNaN(value) ? 0 : Math.max(0, Math.min(1, value)); }

    /** A packed {@code 0xRRGGBB} color's hue, saturation and value; greys have hue 0. */
    public static Hsv of(int rgb) {
        double r = (rgb >> 16 & 0xFF) / 255.0, g = (rgb >> 8 & 0xFF) / 255.0, b = (rgb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), range = max - min;
        double hue = range == 0 ? 0
                : max == r ? 60 * (((g - b) / range) % 6)
                : max == g ? 60 * ((b - r) / range + 2)
                : 60 * ((r - g) / range + 4);
        return new Hsv(hue, max == 0 ? 0 : range / max, max);
    }

    /** The packed {@code 0xRRGGBB} color, each channel rounded to the nearest of 256 steps. */
    public int rgb() {
        double chroma = value * saturation;
        double sector = hue / 60;
        double second = chroma * (1 - Math.abs(sector % 2 - 1));
        double r, g, b;
        switch ((int) sector) {
            case 0 -> { r = chroma; g = second; b = 0; }
            case 1 -> { r = second; g = chroma; b = 0; }
            case 2 -> { r = 0; g = chroma; b = second; }
            case 3 -> { r = 0; g = second; b = chroma; }
            case 4 -> { r = second; g = 0; b = chroma; }
            default -> { r = chroma; g = 0; b = second; }
        }
        double m = value - chroma;
        return channel(r + m) << 16 | channel(g + m) << 8 | channel(b + m);
    }

    private static int channel(double value) { return (int) Math.round(clamp(value) * 255); }

    public Hsv withHue(double value) { return new Hsv(value, saturation, this.value); }

    public Hsv withSaturation(double value) { return new Hsv(hue, value, this.value); }

    public Hsv withValue(double value) { return new Hsv(hue, saturation, value); }

    /**
     * This color with one RGB channel changed, keeping the hue when the result is grey or black, so
     * dragging a channel through grey does not lose the picker's place on the hue bar.
     *
     * @param shift 16 for red, 8 for green, 0 for blue
     */
    public Hsv withChannel(int shift, int amount) {
        int rgb = rgb() & ~(0xFF << shift) | (Math.max(0, Math.min(255, amount)) << shift);
        Hsv next = of(rgb);
        return next.saturation == 0 || next.value == 0 ? new Hsv(hue, next.saturation, next.value) : next;
    }
}
