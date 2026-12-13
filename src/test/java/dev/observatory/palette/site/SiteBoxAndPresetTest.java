package dev.observatory.palette.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SiteBoxAndPresetTest {
    @Test
    void boxIndexesEveryBlockOnce() {
        var box = SiteBox.between(5, 70, -3, 2, 68, 1);
        assertEquals(new SiteBox(2, 68, -3, 5, 70, 1), box);
        var seen = new boolean[box.volume()];
        for (int y = 68; y <= 70; y++) {
            for (int z = -3; z <= 1; z++) {
                for (int x = 2; x <= 5; x++) {
                    int i = box.index(x, y, z);
                    assertFalse(seen[i]);
                    seen[i] = true;
                    assertEquals(x, box.x(i));
                    assertEquals(y, box.y(i));
                    assertEquals(z, box.z(i));
                }
            }
        }
        assertEquals(-1, box.index(6, 70, 1));
    }

    @Test
    void boxRefusesTooLargeSites() {
        assertThrows(IllegalArgumentException.class, () -> new SiteBox(0, 0, 0, 128, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SiteBox(0, 0, 0, 127, 15, 127));
        assertNotNull(SiteBox.problem(0, 0, 0, 127, 15, 127));
        assertNull(SiteBox.problem(0, 0, 0, 127, 7, 127));
        assertEquals(SiteBox.Axis.Y, new SiteBox(0, 0, 0, 9, 0, 9).thinnest());
        assertEquals(SiteBox.Axis.X, new SiteBox(0, 0, 0, 0, 5, 9).thinnest());
    }

    @Test
    void packedPositionsRoundTripIncludingShipPlots() {
        int[][] points = {{0, 0, 0}, {-1, -64, -1}, {20_000_123, 300, -19_999_877}, {-30_000_000, 2047, 29_999_999}};
        for (int[] p : points) {
            long packed = SiteBox.pack(p[0], p[1], p[2]);
            assertEquals(p[0], SiteBox.unpackX(packed));
            assertEquals(p[1], SiteBox.unpackY(packed));
            assertEquals(p[2], SiteBox.unpackZ(packed));
        }
    }

    @Test
    void presetsAlternateAsNamed() {
        assertFalse(Preset.CHECKER.alternate(0, 0, 1));
        assertTrue(Preset.CHECKER.alternate(1, 0, 1));
        assertTrue(Preset.CHECKER.alternate(2, 0, 2));
        assertFalse(Preset.CHECKER.alternate(-1, -1, 1));
        assertTrue(Preset.STRIPES.alternate(1, 99, 1));
        assertFalse(Preset.STRIPES.alternate(2, 99, 1));
        // Grid lines every third block around 2 by 2 squares.
        assertTrue(Preset.GRID.alternate(2, 0, 2));
        assertTrue(Preset.GRID.alternate(0, 5, 2));
        assertFalse(Preset.GRID.alternate(1, 1, 2));
        // Running bond: the second row is shifted by half a brick.
        assertEquals(Preset.BRICK.alternate(0, 0, 1), Preset.BRICK.alternate(1, 0, 1));
        assertTrue(Preset.BRICK.alternate(0, 0, 1) != Preset.BRICK.alternate(2, 0, 1));
        for (Preset preset : Preset.values()) {
            int alternates = 0;
            for (int u = 0; u < 48; u++) for (int v = 0; v < 48; v++) if (preset.alternate(u, v, 2)) alternates++;
            if (preset == Preset.NONE) assertEquals(0, alternates);
            else assertTrue(alternates > 300 && alternates < 1900, preset + " alternates " + alternates);
        }
    }

    @Test
    void rampRunsFromNothingToFull() {
        var box = new SiteBox(0, 0, 0, 10, 0, 0);
        assertEquals(0, Ramp.EAST.at(box, 0, 0, 0));
        assertEquals(1, Ramp.EAST.at(box, 10, 0, 0));
        assertEquals(1, Ramp.WEST.at(box, 0, 0, 0));
        assertEquals(1, Ramp.EVEN.at(box, 5, 0, 0));
        assertEquals(1, Ramp.UP.at(box, 5, 0, 0), "A flat box has no height to ramp over");
    }

    @Test
    void guideFallsBackThroughRoles() {
        var spruce = new Material.Single(new dev.observatory.palette.BuildPlan.Entry("minecraft:spruce_planks", 0));
        var guide = StyleGuide.empty("G").withMaterial(Role.BASE, spruce);
        assertEquals(spruce, guide.material(Role.DETAIL));
        assertNull(StyleGuide.empty("G").material(Role.TRIM));
        assertEquals(StyleGuide.MAX_TRIM, guide.withTrim(99).trim());
    }
}
