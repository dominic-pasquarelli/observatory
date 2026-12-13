package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HsvTest {
    @Test void everyColorSurvivesTheRoundTrip() {
        for (int rgb = 0; rgb < 0x1000000; rgb += 0x010307) assertEquals(rgb, Hsv.of(rgb).rgb(), ColorMath.hex(rgb));
        assertEquals(0xFFFFFF, Hsv.of(0xFFFFFF).rgb());
    }

    @Test void primariesSitWhereAColorWheelPutsThem() {
        assertEquals(new Hsv(0, 1, 1), Hsv.of(0xFF0000));
        assertEquals(120, Hsv.of(0x00FF00).hue(), 1e-9);
        assertEquals(240, Hsv.of(0x0000FF).hue(), 1e-9);
        assertEquals(300, Hsv.of(0xFF00FF).hue(), 1e-9);
        assertEquals(0x00FFFF, new Hsv(180, 1, 1).rgb());
        assertEquals(0x808080, new Hsv(77, 0, 128 / 255.0).rgb());
    }

    @Test void valuesOutsideTheirRangeAreWrappedOrClamped() {
        assertEquals(new Hsv(10, 1, 0), new Hsv(370, 3, -1));
        assertEquals(350, new Hsv(-10, 0.5, 0.5).hue(), 1e-9);
    }

    @Test void draggingAChannelThroughGreyKeepsTheHue() {
        Hsv lavender = Hsv.of(0x8080A0);
        Hsv grey = lavender.withChannel(0, 0x80);
        assertEquals(0x808080, grey.rgb());
        assertEquals(240, grey.hue(), 1e-9, "the picker stays on blue when the color passes through grey");
        assertEquals(240, lavender.withValue(0).withChannel(16, 0).hue(), 1e-9);
        assertEquals(60, Hsv.of(0xFF8000).withChannel(8, 0xFF).hue(), 1e-9, "a real hue change is kept");
        assertEquals(0x00FF00, Hsv.of(0x00FF00).withChannel(16, 0).rgb());
        assertEquals(0x12AB34, Hsv.of(0x00AB34).withChannel(16, 0x12).rgb());
    }
}
