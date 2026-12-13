package dev.observatory.client.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.BlockSwatch.FaceColor;
import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.Variation;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the player's own choices survive: shuffles, filter changes and other steps' swaps. */
class RefineStateTest {
    private static final Variation.Rules LOOSE =
            new Variation.Rules(Variation.Spread.BOLD, Variation.Material.ANY, Variation.Look.ANY);

    private static BlockSwatch block(String id, int rgb) {
        var color = new FaceColor(rgb, 0.01);
        return new BlockSwatch(id, color, color, color, EnumSet.of(Trait.ITEM, Trait.FULL_BLOCK));
    }

    /** Forty greys close enough together that any of them fits a bold mix around the middle. */
    private static SwatchIndex greys() {
        var blocks = new ArrayList<BlockSwatch>();
        for (int i = 0; i < 40; i++) {
            int grey = 90 + i * 2;
            blocks.add(block("test:grey_" + i, grey << 16 | grey << 8 | grey));
        }
        return new SwatchIndex(blocks);
    }

    private static List<String> ids(List<Match> matches) { return matches.stream().map(match -> match.swatch().block()).toList(); }

    private static VariationMix mix(SwatchIndex index, int count) {
        var mix = new VariationMix(() -> {});
        mix.setRules(LOOSE);
        mix.setCount(count);
        mix.refresh(index, ColorChoice.block(index.find("test:grey_20").orElseThrow(), "Grey"), SwatchFilter.DEFAULT);
        return mix;
    }

    @Test void shuffleReplacesEveryUnlockedBlockAndKeepsLockedOnesAndShares() {
        var mix = mix(greys(), 5);
        var before = ids(mix.members());
        assertEquals(5, before.size());
        mix.setShare(2, 7);
        assertTrue(mix.setLocked(2, true));
        var shares = mix.shares();

        assertTrue(mix.reroll());
        var after = ids(mix.members());
        assertEquals(before.getFirst(), after.getFirst(), "the base stays");
        assertEquals(before.get(2), after.get(2), "the locked block stays where it was");
        for (int i : new int[] {1, 3, 4}) assertFalse(after.contains(before.get(i)), "unlocked " + before.get(i) + " survived");
        assertEquals(5, new HashSet<>(after).size());
        assertEquals(shares, mix.shares());
    }

    @Test void lockedBlocksRefuseSwapAndTheBaseCannotBeLocked() {
        var mix = mix(greys(), 4);
        assertFalse(mix.setLocked(0, true));
        assertTrue(mix.setLocked(1, true));
        assertFalse(mix.swap(1));
        assertTrue(mix.swap(2));
        for (int i = 1; i < 4; i++) mix.setLocked(i, true);
        assertFalse(mix.reroll(), "nothing is left to shuffle");
    }

    @Test void aChosenBlockIsLockedAndSurvivesAFilterChange() {
        var index = greys();
        var mix = mix(index, 4);
        String pick = ids(mix.candidates(1)).stream().filter(id -> mix.position(id) < 0).findFirst().orElseThrow();
        assertTrue(mix.choose(1, pick));
        assertTrue(mix.locked(pick));
        mix.setShare(1, 3);

        mix.refresh(index, ColorChoice.block(index.find("test:grey_20").orElseThrow(), "Grey"), SwatchFilter.DEFAULT.withFlagsOn(false));
        assertTrue(ids(mix.members()).contains(pick));
        assertEquals(3, mix.percent(mix.position(pick)));
        assertEquals(100, mix.shares().stream().mapToInt(Integer::intValue).sum());
    }

    @Test void growingAndShrinkingKeepsTheBlocksAlreadyThere() {
        var mix = mix(greys(), 3);
        var before = ids(mix.members());
        mix.setCount(Variation.MAX_BLOCKS);
        assertEquals(Variation.MAX_BLOCKS, mix.members().size());
        assertEquals(before, ids(mix.members()).subList(0, 3));
        assertEquals(100, mix.shares().stream().mapToInt(Integer::intValue).sum());
        assertTrue(mix.shares().stream().allMatch(share -> share >= 1));

        assertTrue(mix.setLocked(5, true));
        String locked = ids(mix.members()).get(5);
        mix.setCount(3);
        assertEquals(3, mix.members().size());
        assertTrue(ids(mix.members()).contains(locked), "shrinking drops unlocked blocks first");
        assertEquals(100, mix.shares().stream().mapToInt(Integer::intValue).sum());
    }

    @Test void aSwappedGradientStepHoldsWhileOthersChange() {
        var index = greys();
        var plan = new GradientPlan(() -> {});
        var stops = List.of(0x5A5A5A, 0xA8A8A8);
        var before = ids(plan.refresh(index, stops, 6, SwatchFilter.DEFAULT, true).steps());
        assertTrue(plan.swap(2));
        var swapped = ids(plan.refresh(index, stops, 6, SwatchFilter.DEFAULT, true).steps());
        assertNotEquals(before.get(2), swapped.get(2));
        assertTrue(plan.pinned(2));
        assertEquals(6, new HashSet<>(swapped).size());

        assertTrue(plan.swap(4));
        var again = ids(plan.refresh(index, stops, 6, SwatchFilter.DEFAULT, true).steps());
        assertEquals(swapped.get(2), again.get(2));
        assertEquals(6, new HashSet<>(again).size());

        assertTrue(plan.release(2));
        assertFalse(plan.release(2));
        assertEquals(1, plan.pinCount());
    }

    @Test void changingTheStepCountDropsChoicesThatNoLongerNameAStep() {
        var index = greys();
        var plan = new GradientPlan(() -> {});
        var stops = List.of(0x5A5A5A, 0xA8A8A8);
        plan.refresh(index, stops, 6, SwatchFilter.DEFAULT, true);
        assertTrue(plan.swap(5));
        plan.refresh(index, stops, 4, SwatchFilter.DEFAULT, true);
        assertEquals(0, plan.pinCount());
    }

    @Test void aRoomListsEachRequiredBlockOnceAndPlansAroundIt() {
        var index = greys();
        var room = new RoomDesign(() -> {});
        var shelf = index.find("test:grey_3").orElseThrow();
        assertTrue(room.require(shelf));
        assertTrue(room.require(shelf), "naming it again asks for one more");
        assertEquals(1, room.required().size());
        assertEquals(2, room.required().getFirst().count());
        assertTrue(room.setCount(0, 14));
        var result = room.refresh(index, SwatchFilter.DEFAULT);
        assertEquals(3, result.surfaces().size());
        for (var surface : result.surfaces()) {
            assertFalse(ids(surface.blocks()).contains("test:grey_3"), surface.surface() + " reuses the required block");
        }
        var walls = ids(result.surface(RoomPlan.Surface.WALLS).blocks());
        room.next(RoomPlan.Surface.WALLS);
        assertNotEquals(walls, ids(room.refresh(index, SwatchFilter.DEFAULT).surface(RoomPlan.Surface.WALLS).blocks()));
        assertTrue(room.remove(0));
        assertFalse(room.remove(0));
    }
}
