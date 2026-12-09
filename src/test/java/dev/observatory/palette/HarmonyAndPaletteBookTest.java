package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.PaletteBook.Entry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HarmonyAndPaletteBookTest {
    private static double hueGap(OkLab first, OkLab second) {
        double gap = Math.abs(first.hue() - second.hue()) % (2 * Math.PI);
        return Math.toDegrees(Math.min(gap, 2 * Math.PI - gap));
    }

    @Test void hueSchemesTurnTheHueAndKeepLightness() {
        int base = 0xB04030;
        OkLab lab = ColorMath.toOkLab(base);
        List<Integer> complement = Harmony.COMPLEMENTARY.colors(base);
        assertEquals(base, complement.getFirst());
        OkLab opposite = ColorMath.toOkLab(complement.get(1));
        assertEquals(180, hueGap(lab, opposite), 2);
        assertEquals(lab.l(), opposite.l(), 0.01);
        List<Integer> triad = Harmony.TRIADIC.colors(base);
        assertEquals(3, triad.size());
        assertEquals(120, hueGap(lab, ColorMath.toOkLab(triad.get(1))), 2);
        assertEquals(120, hueGap(lab, ColorMath.toOkLab(triad.get(2))), 2);
    }

    @Test void greyHasNoHueToTurnButStillHasShades() {
        assertTrue(Harmony.nearlyGrey(0x808080));
        assertFalse(Harmony.nearlyGrey(0xB04030));
        List<Integer> shades = Harmony.TINTS_AND_SHADES.colors(0x808080);
        assertEquals(5, shades.size());
        for (int i = 2; i < shades.size(); i++) {
            assertTrue(ColorMath.toOkLab(shades.get(i)).l() > ColorMath.toOkLab(shades.get(i - 1)).l());
        }
        // Near white there is no room to go lighter, so only darker shades are offered.
        List<Integer> nearWhite = Harmony.TINTS_AND_SHADES.colors(0xF4F4F4);
        assertEquals(3, nearWhite.size());
    }

    @Test void addingSkipsDuplicatesAndStopsAtTheLimit() {
        var book = PaletteBook.empty().add(new Entry("minecraft:stone", 0x7E7E7E));
        assertSame(book, book.add(new Entry("minecraft:stone", 0x000000)));
        var many = new ArrayList<Entry>();
        for (int i = 0; i < PaletteBook.MAX_ENTRIES + 10; i++) many.add(new Entry("test:b" + i, i));
        var full = book.addAll(many);
        assertEquals(PaletteBook.MAX_ENTRIES, full.current().entries().size());
        assertTrue(full.current().full());
        assertSame(full, full.add(new Entry("test:late", 1)));
        assertEquals("minecraft:stone", full.current().entries().getFirst().block());
    }

    @Test void movingAndRemovingStayInsideTheList() {
        var book = PaletteBook.empty().addAll(List.of(new Entry("a:a", 1), new Entry("a:b", 2), new Entry("a:c", 3)));
        assertEquals(List.of("a:b", "a:c", "a:a"), blocks(book.move(0, 9)));
        assertEquals(List.of("a:c", "a:a", "a:b"), blocks(book.move(2, -5)));
        assertSame(book, book.move(0, -1));
        assertSame(book, book.remove(3));
        assertEquals(List.of("a:a", "a:c"), blocks(book.remove(1)));
    }

    @Test void namesStayReadableAndDistinct() {
        assertEquals("Palette", PaletteBook.cleanName(" \t\u0007 "));
        assertEquals("Roofs", PaletteBook.cleanName("  Ro\u0000ofs\n"));
        assertEquals(PaletteBook.MAX_NAME_LENGTH, PaletteBook.cleanName("x".repeat(80)).length());
        var book = PaletteBook.empty().rename("Roofs").create();
        assertEquals("Palette 2", book.current().name());
        assertEquals("Roofs 2", book.rename("Roofs").current().name());
        var longName = "y".repeat(PaletteBook.MAX_NAME_LENGTH);
        var clash = PaletteBook.empty().rename(longName).create().rename(longName);
        assertEquals(PaletteBook.MAX_NAME_LENGTH, clash.current().name().length());
        assertTrue(clash.current().name().endsWith(" 2"));
    }

    @Test void deletingTheLastPaletteLeavesOneEmptyPalette() {
        var book = PaletteBook.empty().add(new Entry("a:a", 1)).create().select(0);
        assertEquals(1, book.delete().palettes().size());
        assertEquals("Palette 2", book.delete().current().name());
        var last = book.delete().delete();
        assertEquals(1, last.palettes().size());
        assertTrue(last.current().entries().isEmpty());
    }

    @Test void refusesMorePalettesThanTheLimit() {
        var book = PaletteBook.empty();
        for (int i = 0; i < PaletteBook.MAX_PALETTES + 3; i++) book = book.create();
        assertEquals(PaletteBook.MAX_PALETTES, book.palettes().size());
        assertEquals(PaletteBook.MAX_PALETTES, new PaletteBook(List.copyOf(book.palettes()), 99).active() + 1);
    }

    private static List<String> blocks(PaletteBook book) {
        return book.current().entries().stream().map(Entry::block).toList();
    }
}
