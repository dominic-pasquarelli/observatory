package dev.observatory.palette.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.WallPattern.Style;
import dev.observatory.palette.site.SiteLayout.Action;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SiteLayoutTest {
    private static final Entry SPRUCE = new Entry("minecraft:spruce_planks", 0x6B5030);
    private static final Entry DARK_OAK = new Entry("minecraft:dark_oak_planks", 0x432B14);
    private static final Entry POLISHED = new Entry("minecraft:polished_andesite", 0x848685);
    private static final Entry BIRCH = new Entry("minecraft:birch_planks", 0xC0AF79);
    private static final String OAK = "minecraft:oak_planks";
    private static final String SHAFT = "create:andesite_casing";

    /** A 9 by 9 oak deck at y 64 with a shaft block in its middle, a torch on one plank and air above. */
    private static SiteCapture deck(SiteBox box) {
        return SiteCapture.read(box, (x, y, z) -> {
            if (y != 64) return new SiteCapture.Reader.Block("minecraft:air", false);
            if (x == 4 && z == 4) return new SiteCapture.Reader.Block(SHAFT, true);
            return new SiteCapture.Reader.Block(OAK, true);
        });
    }

    private static StyleGuide guide() {
        return StyleGuide.empty("Ship").withMaterial(Role.BASE, new Material.Single(SPRUCE))
                .withMaterial(Role.TRIM, new Material.Single(DARK_OAK)).withMaterial(Role.ACCENT, new Material.Single(POLISHED));
    }

    private static SitePlan plan(SiteBox box) {
        return SitePlan.of("Deck", "world:minecraft:overworld", box, guide()).withKept(SHAFT, true);
    }

    @Test
    void keptShaftGetsAnAccentCollarAndTheDeckATrimEdge() {
        var box = new SiteBox(0, 64, 0, 8, 64, 8);
        var layout = SiteLayout.of(plan(box), deck(box));
        assertEquals(Action.KEEP, layout.action(box.index(4, 64, 4)));
        assertNull(layout.block(box.index(4, 64, 4)));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                assertEquals(Role.ACCENT, layout.role(box.index(4 + dx, 64, 4 + dz)));
                assertEquals(POLISHED, layout.block(box.index(4 + dx, 64, 4 + dz)));
            }
        }
        assertEquals(Role.TRIM, layout.role(box.index(0, 64, 3)));
        assertEquals(Role.TRIM, layout.role(box.index(8, 64, 8)));
        assertEquals(Role.BASE, layout.role(box.index(2, 64, 2)));
        assertEquals(SPRUCE, layout.block(box.index(2, 64, 2)));
        assertEquals(1, layout.kept());
        assertEquals(8, layout.count(Role.ACCENT));
        assertEquals(32, layout.count(Role.TRIM));
        assertEquals(80 - 8 - 32, layout.count(Role.BASE));
        assertEquals(80, layout.toPlace());
    }

    @Test
    void airAndOtherBlocksAreLeftUnlessPainted() {
        var box = new SiteBox(0, 64, 0, 8, 65, 8);
        var plan = plan(box);
        var capture = deck(box);
        var layout = SiteLayout.of(plan, capture);
        assertEquals(Action.LEAVE, layout.action(box.index(1, 65, 1)));
        var painted = SiteLayout.of(plan.painted(1, 65, 1, Paint.role(Role.DETAIL)), capture);
        assertEquals(Action.PLACE, painted.action(box.index(1, 65, 1)));
        // Detail has no material, so it falls back through accent.
        assertEquals(POLISHED, painted.block(box.index(1, 65, 1)));
    }

    @Test
    void paintOverridesKeepsAndRules() {
        var box = new SiteBox(0, 64, 0, 8, 64, 8);
        var plan = plan(box).painted(4, 64, 4, Paint.AUTO).painted(2, 64, 2, Paint.block(BIRCH)).painted(6, 64, 6, Paint.LEAVE);
        var layout = SiteLayout.of(plan, deck(box));
        assertEquals(Action.PLACE, layout.action(box.index(4, 64, 4)), "An auto-painted shaft is restyled");
        assertEquals(BIRCH, layout.block(box.index(2, 64, 2)));
        assertEquals(Action.LEAVE, layout.action(box.index(6, 64, 6)));
        // With the shaft no longer kept, nothing gets an accent.
        assertEquals(0, layout.count(Role.ACCENT));
    }

    @Test
    void checkerPresetAlternatesTheField() {
        var box = new SiteBox(0, 64, 0, 8, 64, 8);
        var guide = guide().withTrim(0).withRing(0).withPreset(Preset.CHECKER).withMaterial(Role.PATTERN, new Material.Single(BIRCH));
        var layout = SiteLayout.of(plan(box).withGuide(guide), deck(box));
        assertEquals(SPRUCE, layout.block(box.index(0, 64, 0)));
        assertEquals(BIRCH, layout.block(box.index(1, 64, 0)));
        assertEquals(BIRCH, layout.block(box.index(0, 64, 1)));
        assertEquals(SPRUCE, layout.block(box.index(1, 64, 1)));
    }

    @Test
    void partialBlendLeavesAboutTheRestAndRampsAcross() {
        var box = new SiteBox(0, 64, 0, 63, 64, 63);
        var capture = SiteCapture.read(box, (x, y, z) -> new SiteCapture.Reader.Block(OAK, true));
        var guide = guide().withTrim(0).withRing(0);
        var half = SiteLayout.of(SitePlan.of("Deck", "w", box, guide).withBlend(50), capture);
        double share = half.count(Role.BASE) / 4096.0;
        assertTrue(share > 0.45 && share < 0.55, "Half blend changed " + share);
        assertEquals(4096 - half.count(Role.BASE), half.blended());
        var ramp = SiteLayout.of(SitePlan.of("Deck", "w", box, guide).withBlend(100).withRamp(Ramp.EAST), capture);
        int west = 0, east = 0;
        for (int z = 0; z < 64; z++) {
            for (int x = 0; x < 8; x++) if (ramp.action(box.index(x, 64, z)) == Action.PLACE) west++;
            for (int x = 56; x < 64; x++) if (ramp.action(box.index(x, 64, z)) == Action.PLACE) east++;
        }
        assertTrue(west < 60 && east > 450, "Ramp west " + west + " east " + east);
    }

    @Test
    void gradientMaterialRunsAlongItsAxis() {
        var box = new SiteBox(0, 64, 0, 15, 64, 3);
        var capture = SiteCapture.read(box, (x, y, z) -> new SiteCapture.Reader.Block(OAK, true));
        var guide = StyleGuide.empty("Fade").withTrim(0).withRing(0)
                .withMaterial(Role.BASE, new Material.Gradient(List.of(BIRCH, SPRUCE, DARK_OAK), Style.BANDS, 1, SiteBox.Axis.X, false));
        var layout = SiteLayout.of(SitePlan.of("Fade", "w", box, guide), capture);
        assertEquals(BIRCH, layout.block(box.index(0, 64, 2)));
        assertEquals(SPRUCE, layout.block(box.index(8, 64, 2)));
        assertEquals(DARK_OAK, layout.block(box.index(15, 64, 2)));
    }

    @Test
    void noMaterialIsReportedNotGuessed() {
        var box = new SiteBox(0, 64, 0, 3, 64, 3);
        var capture = SiteCapture.read(box, (x, y, z) -> new SiteCapture.Reader.Block(OAK, true));
        var layout = SiteLayout.of(SitePlan.of("Empty", "w", box, StyleGuide.empty("Empty")), capture);
        assertEquals(16, layout.unmaterialed());
        assertNull(layout.buildPlan());
    }

    @Test
    void unloadedPositionsAreUnknown() {
        var box = new SiteBox(0, 64, 0, 3, 64, 3);
        var capture = SiteCapture.read(box, (x, y, z) -> x == 0 ? null : new SiteCapture.Reader.Block(OAK, true));
        var layout = SiteLayout.of(SitePlan.of("Deck", "w", box, guide()), capture);
        assertEquals(4, layout.unknown());
        assertEquals(Action.UNKNOWN, layout.action(box.index(0, 64, 0)));
    }

    @Test
    void buildPlanFollowsTheLayoutAndNothingElse() {
        var box = new SiteBox(0, 64, 0, 8, 64, 8);
        var layout = SiteLayout.of(plan(box), deck(box));
        BuildPlan build = layout.buildPlan();
        assertTrue(build.bounded());
        assertEquals(-1, build.wanted(4, 64, 4), "Kept block");
        assertEquals(-1, build.wanted(20, 64, 4), "Outside the box");
        assertEquals(-1, build.wanted(2, 65, 2), "Air above the deck");
        assertEquals(SPRUCE, build.entries().get(build.wanted(2, 64, 2)));
        assertEquals(DARK_OAK, build.entries().get(build.wanted(0, 64, 0)));
        // Weights follow what still needs placing.
        int trimIndex = build.entries().indexOf(DARK_OAK);
        assertEquals(32, build.weights().get(trimIndex));
    }

    @Test
    void matchedBlocksAreNotCountedAsToPlace() {
        var box = new SiteBox(0, 64, 0, 3, 64, 3);
        var capture = SiteCapture.read(box, (x, y, z) -> new SiteCapture.Reader.Block(SPRUCE.block(), true));
        var layout = SiteLayout.of(SitePlan.of("Deck", "w", box, StyleGuide.empty("S").withTrim(0)
                .withMaterial(Role.BASE, new Material.Single(SPRUCE))), capture);
        assertEquals(16, layout.matched());
        assertEquals(0, layout.toPlace());
        assertEquals(List.of(new SiteLayout.Need(SPRUCE, 16, 0)), layout.needs());
    }

    @Test
    void captureMustMatchThePlansBox() {
        var box = new SiteBox(0, 64, 0, 3, 64, 3);
        var other = new SiteBox(0, 64, 0, 4, 64, 3);
        assertThrows(IllegalArgumentException.class, () -> SiteLayout.of(plan(box), deck(other)));
    }

    @Test
    void mixMaterialKeepsItsShareOverALargeSurface() {
        var box = new SiteBox(0, 64, 0, 99, 64, 99);
        var capture = SiteCapture.read(box, (x, y, z) -> new SiteCapture.Reader.Block(OAK, true));
        var mix = new Material.Mix(List.of(SPRUCE, DARK_OAK), List.of(75, 25), Style.PATCHES, 7, 0.5);
        var layout = SiteLayout.of(SitePlan.of("Mix", "w", box, StyleGuide.empty("M").withTrim(0).withMaterial(Role.BASE, mix)), capture);
        int dark = layout.needs().stream().filter(n -> n.block().equals(DARK_OAK)).findFirst().orElseThrow().wanted();
        double share = dark / 10_000.0;
        assertTrue(share > 0.18 && share < 0.32, "Dark oak share " + share);
        assertEquals(Map.of(), Map.of());
    }
}
