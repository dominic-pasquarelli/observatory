package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.SpriteSampler.PixelImage;
import dev.observatory.palette.SpriteSampler.PixelRect;
import java.util.Random;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

class PatternSamplerTest {
    private record Image(int width, int height, IntBinaryOperator pixel) implements PixelImage {
        @Override public int abgr(int x, int y) { return pixel.applyAsInt(x, y); }
    }

    /** An opaque grey of the given 0–255 level, in the game's ABGR order. */
    private static int grey(int level) { return 0xFF000000 | level << 16 | level << 8 | level; }

    private static TexturePattern measure(int size, IntBinaryOperator pixel) {
        return PatternSampler.measure(new Image(size, size, pixel), size, size, PixelRect.whole(size, size), 0xFFFFFF);
    }

    private static final TexturePattern FLAT = measure(16, (x, y) -> grey(128));
    private static final TexturePattern NOISE = measure(16, (x, y) -> grey(118 + new Random(x * 31L + y).nextInt(21)));

    @Test void aFlatTextureHasNoPattern() {
        assertEquals(0, FLAT.contrast(), 1e-9);
        assertEquals(0, FLAT.detail(), 1e-9);
        assertEquals(0, FLAT.rows() + FLAT.columns() + FLAT.diagonals() + FLAT.coarse(), 1e-9);
    }

    @Test void stripesShowUpInTheirOwnDirectionOnly() {
        var rows = measure(16, (x, y) -> grey(y / 2 % 2 == 0 ? 90 : 170));
        var columns = measure(16, (x, y) -> grey(x / 2 % 2 == 0 ? 90 : 170));
        var diagonals = measure(16, (x, y) -> grey((x + y) / 2 % 2 == 0 ? 90 : 170));
        assertTrue(rows.rows() > 0.1 && rows.columns() < 1e-9, rows.toString());
        assertTrue(columns.columns() > 0.1 && columns.rows() < 1e-9, columns.toString());
        assertTrue(diagonals.diagonals() > 0.1 && diagonals.rows() < 0.05 && diagonals.columns() < 0.05, diagonals.toString());
        assertFalse(rows.alike(columns), "Horizontal and vertical boards look different");
    }

    @Test void evenNoiseHasFineDetailButNoArrangement() {
        assertTrue(NOISE.detail() > 0.02, NOISE.toString());
        assertTrue(NOISE.rows() < NOISE.contrast() / 2 && NOISE.coarse() < NOISE.contrast() / 2, NOISE.toString());
        assertTrue(NOISE.alike(measure(16, (x, y) -> grey(116 + new Random(x * 7L + y * 131).nextInt(21)))),
                "Two noises of the same strength look alike");
    }

    @Test void aGridIsNotAlikeToPlainNoise() {
        var grid = measure(16, (x, y) -> x % 8 == 0 || y % 8 == 0 ? grey(70) : grey(118 + new Random(x * 31L + y).nextInt(21)));
        assertFalse(grid.alike(NOISE), grid + " vs " + NOISE);
        assertTrue(grid.coarse() > NOISE.coarse());
    }

    @Test void aLargerTextureOfTheSameDesignMeasuresTheSame() {
        var small = measure(16, (x, y) -> grey(y / 2 % 2 == 0 ? 90 : 170));
        var large = measure(64, (x, y) -> grey(y / 8 % 2 == 0 ? 90 : 170));
        assertEquals(small.rows(), large.rows(), 1e-9);
        assertEquals(small.detail(), large.detail(), 1e-9);
    }

    @Test void transparentCellsAreLeftOutAndTooLittleIsUnknown() {
        var cutout = measure(16, (x, y) -> x < 8 ? grey(128) : 0);
        assertEquals(0, cutout.contrast(), 1e-9);
        var speck = PatternSampler.measure(new Image(16, 16, (x, y) -> x == 0 && y == 0 ? grey(128) : 0),
                16, 16, PixelRect.whole(16, 16), 0xFFFFFF);
        assertFalse(speck.known());
        assertTrue(speck.alike(FLAT), "An unknown pattern never excludes a block");
    }

    @Test void facesAverageByWeight() {
        var accumulator = new TexturePattern.Accumulator();
        accumulator.add(new TexturePattern(0.1, 0, 0, 0, 0, 0, 0), 3);
        accumulator.add(new TexturePattern(0.2, 0, 0, 0, 0, 0, 0), 1);
        accumulator.add(TexturePattern.UNKNOWN, 5);
        assertEquals(0.125, accumulator.pattern().contrast(), 1e-9);
        assertFalse(new TexturePattern.Accumulator().pattern().known());
    }
}
