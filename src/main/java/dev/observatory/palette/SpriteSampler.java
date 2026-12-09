package dev.observatory.palette;

/**
 * Averages a rectangle of a block texture. Animated textures are stored as a strip of equal frames;
 * every frame contributes equally, so a texture that cycles through colors reports its average over
 * the cycle.
 */
public final class SpriteSampler {
    /** Samples per frame rectangle before larger textures are read on a coarser grid. */
    static final int MAX_SAMPLES_PER_FRAME = 1024;
    /** Frames beyond this many are skipped evenly rather than read. */
    static final int MAX_FRAMES = 32;

    private SpriteSampler() {}

    /** Pixels in the game's native byte order: {@code 0xAABBGGRR}. */
    public interface PixelImage {
        int width();
        int height();
        int abgr(int x, int y);
    }

    /** A pixel rectangle within one frame; {@code right} and {@code bottom} are exclusive. */
    public record PixelRect(int left, int top, int right, int bottom) {
        public static PixelRect whole(int width, int height) { return new PixelRect(0, 0, width, height); }

        /** The pixels a quad's texture coordinates cover, given as 0–1 fractions of the frame. */
        public static PixelRect fromFractions(double u0, double v0, double u1, double v1, int width, int height) {
            int left = (int) Math.floor(Math.min(u0, u1) * width + 1e-6);
            int right = (int) Math.ceil(Math.max(u0, u1) * width - 1e-6);
            int top = (int) Math.floor(Math.min(v0, v1) * height + 1e-6);
            int bottom = (int) Math.ceil(Math.max(v0, v1) * height - 1e-6);
            return new PixelRect(left, top, right, bottom).clamp(width, height);
        }

        PixelRect clamp(int width, int height) {
            int l = Math.max(0, Math.min(width, left)), t = Math.max(0, Math.min(height, top));
            int r = Math.max(l, Math.min(width, right)), b = Math.max(t, Math.min(height, bottom));
            // A quad thinner than a pixel still shows the pixel it lies on.
            if (r == l && l < width) r = l + 1;
            else if (r == l && l > 0) l = r - 1;
            if (b == t && t < height) b = t + 1;
            else if (b == t && t > 0) t = b - 1;
            return new PixelRect(l, t, r, b);
        }

        int area() { return Math.max(0, right - left) * Math.max(0, bottom - top); }
    }

    /**
     * @param color the alpha-weighted average of the sampled pixels
     * @param samples how many pixels were read, transparent ones included
     */
    public record Sample(ColorAccumulator color, int samples) {
        /** Fraction of the area that is opaque, from 0 to 1. */
        public double coverage() { return samples == 0 ? 0 : color.weight() / samples; }
    }

    /**
     * @param frameWidth one frame's width; the image may hold several frames side by side or stacked
     * @param tint {@code 0xRRGGBB} multiplied into each pixel as the game does for biome-colored faces,
     *     or {@code 0xFFFFFF} for none
     */
    public static Sample sample(PixelImage image, int frameWidth, int frameHeight, PixelRect rect, int tint) {
        var color = new ColorAccumulator();
        if (frameWidth <= 0 || frameHeight <= 0) return new Sample(color, 0);
        PixelRect area = rect.clamp(frameWidth, frameHeight);
        if (area.area() == 0) return new Sample(color, 0);
        int columns = Math.max(1, image.width() / frameWidth), rows = Math.max(1, image.height() / frameHeight);
        int frames = columns * rows;
        int frameStep = Math.max(1, (frames + MAX_FRAMES - 1) / MAX_FRAMES);
        int stride = Math.max(1, (int) Math.ceil(Math.sqrt(area.area() / (double) MAX_SAMPLES_PER_FRAME)));
        int tr = tint >> 16 & 0xFF, tg = tint >> 8 & 0xFF, tb = tint & 0xFF;
        int samples = 0;
        for (int frame = 0; frame < frames; frame += frameStep) {
            int originX = frame % columns * frameWidth, originY = frame / columns * frameHeight;
            for (int y = area.top(); y < area.bottom(); y += stride) {
                for (int x = area.left(); x < area.right(); x += stride) {
                    int px = originX + x, py = originY + y;
                    if (px >= image.width() || py >= image.height()) continue;
                    int abgr = image.abgr(px, py);
                    samples++;
                    int alpha = abgr >>> 24;
                    if (alpha == 0) continue;
                    int r = (abgr & 0xFF) * tr / 255, g = (abgr >> 8 & 0xFF) * tg / 255, b = (abgr >> 16 & 0xFF) * tb / 255;
                    color.add(r << 16 | g << 8 | b, alpha / 255.0);
                }
            }
        }
        return new Sample(color, samples);
    }
}
