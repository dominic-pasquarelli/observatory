package dev.observatory.palette;

import static dev.observatory.palette.SwatchIndexTest.block;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.RoomPlan.Required;
import dev.observatory.palette.RoomPlan.Scheme;
import dev.observatory.palette.RoomPlan.Size;
import dev.observatory.palette.RoomPlan.Surface;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RoomPlanTest {
    /** A grey ramp and a brown ramp, each block with the same color on every face. */
    private static SwatchIndex index() {
        var blocks = new ArrayList<BlockSwatch>();
        for (int i = 0; i < 24; i++) {
            int grey = 20 + i * 10;
            blocks.add(block("test:grey_" + i, grey << 16 | grey << 8 | grey, Trait.FULL_BLOCK));
            blocks.add(block("test:brown_" + i, (30 + i * 9) << 16 | (20 + i * 7) << 8 | (10 + i * 4), Trait.FULL_BLOCK));
        }
        blocks.add(block("test:bookshelf", 0x6B5430, Trait.FULL_BLOCK));
        blocks.add(block("test:quartz", 0xECE6DF, Trait.FULL_BLOCK));
        return new SwatchIndex(blocks);
    }

    private static RoomPlan.Result plan(SwatchIndex index, String required, Scheme scheme, int perSurface) {
        var needed = List.of(new Required(index.find(required).orElseThrow(), 12));
        return RoomPlan.plan(index, needed, Size.DEFAULT, scheme, perSurface,
                new Variation.Rules(Variation.Spread.BOLD, Variation.Material.ANY, Variation.Look.ANY), SwatchFilter.DEFAULT, Map.of());
    }

    private static double lightness(int rgb) { return ColorMath.toOkLab(rgb).l(); }

    @Test void theFloorIsDarkerThanTheWallsAndTheCeilingLighter() {
        for (String required : List.of("test:bookshelf", "test:quartz")) {
            for (Scheme scheme : Scheme.values()) {
                var result = plan(index(), required, scheme, 1);
                double walls = lightness(result.surface(Surface.WALLS).target());
                assertTrue(lightness(result.surface(Surface.FLOOR).target()) < walls - 0.1, required + " " + scheme);
                assertTrue(lightness(result.surface(Surface.CEILING).target()) > walls + 0.05, required + " " + scheme);
            }
        }
    }

    @Test void wallsKeepAwayFromTheRequiredBlocksLightness() {
        // Dark bookshelves get lighter walls; pale quartz gets darker ones.
        var dark = plan(index(), "test:bookshelf", Scheme.MATCHING, 1);
        assertTrue(lightness(dark.surface(Surface.WALLS).target()) > lightness(dark.anchor()) + 0.15);
        var pale = plan(index(), "test:quartz", Scheme.MATCHING, 1);
        assertTrue(lightness(pale.surface(Surface.WALLS).target()) < lightness(pale.anchor()) - 0.15);
    }

    @Test void neutralSurfacesAreNearlyGreyAndContrastTurnsTheWallsHue() {
        var neutral = plan(index(), "test:bookshelf", Scheme.NEUTRAL, 1);
        for (var surface : neutral.surfaces()) assertTrue(ColorMath.toOkLab(surface.target()).chroma() < 0.012);
        var contrast = plan(index(), "test:bookshelf", Scheme.CONTRAST, 1);
        double anchorHue = ColorMath.toOkLab(contrast.anchor()).hue();
        double wallHue = ColorMath.toOkLab(contrast.surface(Surface.WALLS).target()).hue();
        double turn = Math.abs(Math.toDegrees(wallHue - anchorHue));
        assertEquals(180, Math.min(turn, 360 - turn) > 90 ? 180 : 0);
    }

    @Test void noBlockIsUsedTwiceAndRequiredBlocksAreLeftOut() {
        var result = plan(index(), "test:bookshelf", Scheme.MATCHING, 3);
        var seen = new HashSet<String>();
        for (var surface : result.surfaces()) {
            assertFalse(surface.blocks().isEmpty());
            for (var match : surface.blocks()) {
                assertTrue(seen.add(match.swatch().block()), "repeated " + match.swatch().block());
                assertFalse(match.swatch().block().equals("test:bookshelf"));
            }
        }
        assertEquals(seen.size(), RoomPlan.blocks(result).size());
    }

    @Test void countsCoverEachSurfaceExactly() {
        var result = plan(index(), "test:bookshelf", Scheme.MATCHING, 3);
        // 7 by 9 and 4 high: walls 2 * (7 + 9) * 4, floor and ceiling 7 * 9.
        assertEquals(128, result.surface(Surface.WALLS).area());
        assertEquals(63, result.surface(Surface.FLOOR).area());
        for (var surface : result.surfaces()) {
            assertEquals(surface.area(), surface.counts().stream().mapToInt(Integer::intValue).sum());
            assertEquals(100, surface.shares().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test void skippingASurfaceOffersItsNextBaseAndLeavesItsTargetAlone() {
        var index = index();
        var needed = List.of(new Required(index.find("test:bookshelf").orElseThrow(), 4));
        var rules = Variation.Rules.DEFAULT;
        var first = RoomPlan.plan(index, needed, Size.DEFAULT, Scheme.MATCHING, 1, rules, SwatchFilter.DEFAULT, Map.of());
        var next = RoomPlan.plan(index, needed, Size.DEFAULT, Scheme.MATCHING, 1, rules, SwatchFilter.DEFAULT, Map.of(Surface.WALLS, 1));
        assertEquals(first.surface(Surface.WALLS).target(), next.surface(Surface.WALLS).target());
        assertFalse(first.surface(Surface.WALLS).blocks().getFirst().swatch().block()
                .equals(next.surface(Surface.WALLS).blocks().getFirst().swatch().block()));
        assertTrue(next.surface(Surface.WALLS).blocks().getFirst().deltaE() >= first.surface(Surface.WALLS).blocks().getFirst().deltaE());
    }

    @Test void anEmptyRoomStillGetsAPlanAndAnEmptyIndexGetsNone() {
        var result = RoomPlan.plan(index(), List.of(), Size.DEFAULT, Scheme.MATCHING, 2, Variation.Rules.DEFAULT, SwatchFilter.DEFAULT, Map.of());
        assertEquals(RoomPlan.EMPTY_ANCHOR, result.anchor());
        assertFalse(result.surface(Surface.WALLS).blocks().isEmpty());
        var none = RoomPlan.plan(SwatchIndex.EMPTY, List.of(), Size.DEFAULT, Scheme.MATCHING, 2, Variation.Rules.DEFAULT, SwatchFilter.DEFAULT, Map.of());
        for (var surface : none.surfaces()) assertTrue(surface.blocks().isEmpty());
    }

    @Test void refusesSizesAndCountsOutsideTheLimits() {
        assertThrows(IllegalArgumentException.class, () -> new Size(1, 5, 3));
        assertThrows(IllegalArgumentException.class, () -> new Size(5, 5, RoomPlan.MAX_HEIGHT + 1));
        assertEquals(new Size(RoomPlan.MAX_SIDE, 9, RoomPlan.MIN_HEIGHT), Size.DEFAULT.withWidth(500).withHeight(0));
        var swatch = index().find("test:quartz").orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> new Required(swatch, 0));
    }
}
