package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.ColorMath.OkLab;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class ColorMathTest {
    @Test void acceptsTheUsualHexSpellings() {
        assertEquals(OptionalInt.of(0xAABBCC), ColorMath.parseHex("#abc"));
        assertEquals(OptionalInt.of(0xA1B2C3), ColorMath.parseHex("#A1B2C3"));
        assertEquals(OptionalInt.of(0xA1B2C3), ColorMath.parseHex("a1b2c3"));
        assertEquals(OptionalInt.of(0xA1B2C3), ColorMath.parseHex("0xA1B2C3"));
        assertEquals(OptionalInt.of(0xA1B2C3), ColorMath.parseHex("  #a1b2c3 "));
        assertEquals("#00FF7F", ColorMath.hex(0xFF00FF7F));
    }

    @Test void leavesShortWordsAndMalformedInputAsSearches() {
        // "bed" and "fad" are valid hex digits; without a # they are block searches.
        for (String text : new String[] {"bed", "fad", "#abcd", "#ggg000", "0x123", "", "# 123456", "#", "oak planks"}) {
            assertEquals(OptionalInt.empty(), ColorMath.parseHex(text), text);
        }
        assertEquals(OptionalInt.empty(), ColorMath.parseHex(null));
    }

    @Test void matchesPublishedOkLabReferenceValues() {
        // Björn Ottosson's reference: sRGB red is (0.627955, 0.224863, 0.125846).
        OkLab red = ColorMath.toOkLab(0xFF0000);
        assertEquals(0.627955, red.l(), 1e-4);
        assertEquals(0.224863, red.a(), 1e-4);
        assertEquals(0.125846, red.b(), 1e-4);
        OkLab white = ColorMath.toOkLab(0xFFFFFF);
        assertEquals(1.0, white.l(), 1e-4);
        assertEquals(0.0, white.chroma(), 1e-4);
    }

    @Test void everySRgbColorSurvivesARoundTrip() {
        for (int r = 0; r < 256; r += 15) {
            for (int g = 0; g < 256; g += 15) {
                for (int b = 0; b < 256; b += 15) {
                    int rgb = r << 16 | g << 8 | b;
                    assertEquals(rgb, ColorMath.toRgb(ColorMath.toOkLab(rgb)), ColorMath.hex(rgb));
                }
            }
        }
    }

    @Test void clippingAnOutOfGamutColorKeepsItsHueAndLightness() {
        OkLab vivid = OkLab.polar(0.7, 0.4, Math.toRadians(200));
        assertTrue(!ColorMath.inGamut(vivid));
        OkLab clipped = ColorMath.toOkLab(ColorMath.toRgb(vivid));
        assertEquals(0.7, clipped.l(), 0.01);
        assertEquals(vivid.hue(), clipped.hue(), 0.05);
        assertTrue(clipped.chroma() < vivid.chroma());
    }

    @Test void deltaEIsZeroForTheSameColorAndSymmetric() {
        assertEquals(0, ColorMath.deltaE(0x336699, 0x336699), 1e-9);
        assertEquals(ColorMath.deltaE(0x336699, 0xCC9933), ColorMath.deltaE(0xCC9933, 0x336699), 1e-9);
        assertTrue(ColorMath.deltaE(0x000000, 0xFFFFFF) > 99);
    }
}
