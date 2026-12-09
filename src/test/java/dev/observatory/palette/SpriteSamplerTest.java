package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.SpriteSampler.PixelRect;
import dev.observatory.palette.SwatchBuilder.Side;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

class SpriteSamplerTest {
    /** Builds an image from a function returning {@code 0xAARRGGBB}, stored in the game's ABGR order. */
    static SpriteSampler.PixelImage image(int width, int height, IntBinaryOperator argb) {
        return new SpriteSampler.PixelImage() {
            @Override public int width() { return width; }
            @Override public int height() { return height; }
            @Override public int abgr(int x, int y) {
                int value = argb.applyAsInt(x, y);
                return value & 0xFF00FF00 | (value & 0xFF) << 16 | value >> 16 & 0xFF;
            }
        };
    }

    static SpriteSampler.Sample whole(SpriteSampler.PixelImage image, int frame) {
        return SpriteSampler.sample(image, frame, frame, PixelRect.whole(frame, frame), 0xFFFFFF);
    }

    @Test void averagesInLinearLightLikeTheEyeSeesFromAfar() {
        var checker = image(16, 16, (x, y) -> (x + y) % 2 == 0 ? 0xFF000000 : 0xFFFFFFFF);
        var sample = whole(checker, 16);
        // Half black and half white light is linear 0.5, which sRGB writes as 188, not 128.
        assertEquals(0xBCBCBC, sample.color().rgb());
        assertTrue(sample.color().variation() > SwatchFilter.EVEN_VARIATION);
    }

    @Test void readsTheGameByteOrder() {
        var red = image(4, 4, (x, y) -> 0xFFFF0000);
        assertEquals(0xFF0000, whole(red, 4).color().rgb());
        assertEquals(0, whole(red, 4).color().variation(), 1e-9);
    }

    @Test void ignoresTransparentPixelsButCountsThemAsUncovered() {
        var halfGlass = image(16, 16, (x, y) -> x < 8 ? 0xFF2050A0 : 0x00FFFFFF);
        var sample = whole(halfGlass, 16);
        assertEquals(0x2050A0, sample.color().rgb());
        assertEquals(0.5, sample.coverage(), 1e-9);

        var empty = whole(image(16, 16, (x, y) -> 0), 16);
        assertTrue(empty.color().isEmpty());
        assertEquals(0, empty.coverage());
    }

    @Test void weighsEveryFrameOfAnAnimatedStrip() {
        var strip = image(16, 32, (x, y) -> y < 16 ? 0xFFFF0000 : 0xFF0000FF);
        var sample = whole(strip, 16);
        var expected = new ColorAccumulator();
        expected.add(0xFF0000, 1);
        expected.add(0x0000FF, 1);
        assertEquals(expected.rgb(), sample.color().rgb());
    }

    @Test void readsOnlyTheRectangleAQuadUses() {
        var split = image(16, 16, (x, y) -> y < 8 ? 0xFF00FF00 : 0xFF804020);
        var bottomHalf = SpriteSampler.sample(split, 16, 16, PixelRect.fromFractions(0, 0.5, 1, 1, 16, 16), 0xFFFFFF);
        assertEquals(0x804020, bottomHalf.color().rgb());
    }

    @Test void aSliverThinnerThanAPixelStillReadsOnePixel() {
        var rect = PixelRect.fromFractions(0.5, 0.5, 0.501, 0.501, 16, 16);
        assertEquals(1, rect.area());
        assertEquals(new PixelRect(15, 0, 16, 1), new PixelRect(20, -3, 20, -3).clamp(16, 16));
    }

    @Test void multipliesTheTintLikeTheGameDoes() {
        var grey = image(4, 4, (x, y) -> 0xFF808080);
        var tinted = SpriteSampler.sample(grey, 4, 4, PixelRect.whole(4, 4), 0x00FF00);
        assertEquals(0x008000, tinted.color().rgb());
    }

    @Test void readsLargeTexturesOnACoarserGrid() {
        var large = image(512, 512, (x, y) -> 0xFF336699);
        var sample = whole(large, 512);
        assertTrue(sample.samples() <= SpriteSampler.MAX_SAMPLES_PER_FRAME, "read " + sample.samples());
        assertEquals(0x336699, sample.color().rgb());
    }

    @Test void aMostlyTransparentOverlayCountsOnlyForThePartItPaints() {
        var builder = new SwatchBuilder();
        var dirt = whole(image(16, 16, (x, y) -> 0xFF866043), 16);
        var overlay = whole(image(16, 16, (x, y) -> y < 3 ? 0xFF5A9B3A : 0), 16);
        builder.add(Side.HORIZONTAL, dirt, 1);
        builder.add(Side.HORIZONTAL, overlay, 1);
        BlockSwatch swatch = builder.build("test:side", Set.of(Trait.ITEM));
        double toDirt = ColorMath.deltaE(swatch.sides().rgb(), 0x866043);
        double toGrass = ColorMath.deltaE(swatch.sides().rgb(), 0x5A9B3A);
        assertTrue(toDirt < toGrass, "an overlay painting 3 of 16 rows should not dominate the face");
        // No upward face was added, so the top falls back to the whole block.
        assertEquals(swatch.all(), swatch.top());
    }

    @Test void aBlockWithNoOpaquePixelHasNoSwatch() {
        var builder = new SwatchBuilder();
        builder.add(Side.UP, whole(image(16, 16, (x, y) -> 0), 16), 1);
        assertNull(builder.build("test:barrier", Set.of()));
    }
}
