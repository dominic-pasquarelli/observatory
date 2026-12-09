package dev.observatory.palette;

import static dev.observatory.palette.SwatchIndexTest.block;
import static dev.observatory.palette.SwatchIndexTest.ids;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.FaceColor;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.EffortFlags.Effort;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Rules;
import dev.observatory.palette.Variation.Spread;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EffortFlagsAndLookTest {
    private static final Rules ANY_LOOK = new Rules(Spread.MEDIUM, Material.ANY, Look.ANY);

    private static SwatchFilter flagged(Map<String, Effort> flags) {
        return SwatchFilter.DEFAULT.withFlags(new EffortFlags(flags));
    }

    private static BlockSwatch patterned(String id, int rgb, TexturePattern pattern) {
        var face = new FaceColor(rgb, 0.02, pattern);
        return new BlockSwatch(id, face, face, face, EnumSet.of(Trait.ITEM, Trait.FULL_BLOCK));
    }

    @Test void hiddenBlocksAreNeverSuggestedUntilFlagsAreTurnedOff() {
        var index = new SwatchIndex(List.of(block("test:gold", 0x808080, Trait.FULL_BLOCK),
                block("test:stone", 0x858585, Trait.FULL_BLOCK), block("test:white", 0xF0F0F0, Trait.FULL_BLOCK)));
        var filter = flagged(Map.of("test:gold", Effort.HIDE));
        assertEquals(List.of("test:stone", "test:white"), ids(index.nearest(0x808080, filter, 5, Set.of())));
        assertEquals(List.of("test:stone"), ids(index.within(ColorMath.toOkLab(0x808080), filter, 0.1, Set.of())));
        assertFalse(ids(Gradients.match(index, List.of(0x808080, 0xF0F0F0), 2, filter, false).steps()).contains("test:gold"));
        var mix = Variation.suggest(index, ColorChoice.hex(0x808080), 2, ANY_LOOK, filter, Set.of());
        assertEquals(List.of("test:stone"), ids(mix.members()));

        // Turning flags off restores the block without forgetting the flag.
        var off = filter.withFlagsOn(false);
        assertEquals("test:gold", index.nearest(0x808080, off, 1, Set.of()).getFirst().swatch().block());
        assertEquals(Effort.HIDE, off.flags().effort("test:gold"));
        assertNull(off.effort(index.find("test:gold").orElseThrow()));
    }

    @Test void avoidedBlocksRankAboutTenDeltaEFurtherButReportTheirTrueDistance() {
        int target = 0x808080;
        var index = new SwatchIndex(List.of(block("test:avoided_exact", target, Trait.FULL_BLOCK),
                block("test:near", 0x8A8A8A, Trait.FULL_BLOCK), block("test:far", 0xA6A6A6, Trait.FULL_BLOCK)));
        assertTrue(ColorMath.deltaE(target, 0x8A8A8A) < 10, "near is within the penalty");
        assertTrue(ColorMath.deltaE(target, 0xA6A6A6) > 10, "far is beyond the penalty");
        var matches = index.nearest(target, flagged(Map.of("test:avoided_exact", Effort.AVOID)), 3, Set.of());
        assertEquals(List.of("test:near", "test:avoided_exact", "test:far"), ids(matches));
        assertEquals(0, matches.get(1).deltaE(), 1e-9);
    }

    @Test void aGradientUsesAnAvoidedBlockOnlyWhenItIsFarBetter() {
        var index = new SwatchIndex(List.of(block("test:black", 0x000000, Trait.FULL_BLOCK),
                block("test:white_avoided", 0xFFFFFF, Trait.FULL_BLOCK), block("test:off_white", 0xF4F4F4, Trait.FULL_BLOCK),
                block("test:grey", 0x777777, Trait.FULL_BLOCK)));
        var filter = flagged(Map.of("test:white_avoided", Effort.AVOID));
        var result = Gradients.match(index, List.of(0x000000, 0xFFFFFF), 3, filter, true);
        assertEquals(List.of("test:black", "test:grey", "test:off_white"), ids(result.steps()));
        assertEquals(ColorMath.deltaE(0xFFFFFF, 0xF4F4F4), result.steps().get(2).deltaE(), 1e-6);
    }

    @Test void avoidedBlocksJoinAMixOnlyWhenNoUnflaggedBlockFits() {
        var index = new SwatchIndex(List.of(block("minecraft:stone", 0x808080, Trait.FULL_BLOCK),
                block("test:lighter_avoided", 0x949494, Trait.FULL_BLOCK), block("test:darker", 0x6E6E6E, Trait.FULL_BLOCK),
                block("test:a_hair_darker", 0x7D7D7D, Trait.FULL_BLOCK)));
        var stone = ColorChoice.block(index.find("minecraft:stone").orElseThrow(), "Stone");
        var filter = flagged(Map.of("test:lighter_avoided", Effort.AVOID));
        var three = Variation.suggest(index, stone, 3, ANY_LOOK, filter, Set.of());
        assertEquals(List.of("minecraft:stone", "test:darker", "test:a_hair_darker"), ids(three.members()));
        var four = Variation.suggest(index, stone, 4, ANY_LOOK, filter, Set.of());
        assertEquals("test:lighter_avoided", four.members().getLast().swatch().block());
        assertTrue(four.complete());
        // Without the flag, the lighter grey is as far from stone as the darker one and is chosen second.
        var unflagged = Variation.suggest(index, stone, 3, ANY_LOOK, SwatchFilter.DEFAULT, Set.of());
        assertTrue(ids(unflagged.members()).contains("test:lighter_avoided"));
    }

    @Test void similarLookKeepsTheBasesPatternAndAnyLookDoesNot() {
        var speckled = new TexturePattern(0.04, 0.01, 0.05, 0.004, 0.004, 0.005, 0.008);
        var speckledToo = new TexturePattern(0.05, 0.012, 0.055, 0.005, 0.006, 0.006, 0.01);
        var striped = new TexturePattern(0.08, 0.01, 0.06, 0.09, 0.004, 0.01, 0.012);
        assertTrue(speckled.alike(speckledToo));
        assertFalse(speckled.alike(striped));
        var base = patterned("minecraft:stone", 0x808080, speckled);
        var index = new SwatchIndex(List.of(base, patterned("test:planks", 0x6E6E6E, striped),
                patterned("test:gravel", 0x8A8A8A, speckledToo), patterned("test:unmeasured", 0x949494, TexturePattern.UNKNOWN)));
        var stone = ColorChoice.block(base, "Stone");
        var similar = Variation.suggest(index, stone, 4, ANY_LOOK.withLook(Look.SIMILAR), SwatchFilter.DEFAULT, Set.of());
        assertEquals(Set.of("minecraft:stone", "test:gravel", "test:unmeasured"), Set.copyOf(ids(similar.members())));
        assertFalse(similar.complete());
        var any = Variation.suggest(index, stone, 4, ANY_LOOK, SwatchFilter.DEFAULT, Set.of());
        assertTrue(ids(any.members()).contains("test:planks"));
        assertFalse(Variation.fits(base, index.find("test:planks").orElseThrow(), Rules.DEFAULT, Face.ALL));
    }

    @Test void flagsAreSortedCappedAndUnchangedEditsKeepTheSameObject() {
        var flags = EffortFlags.NONE.with("test:b", Effort.AVOID).with("test:a", Effort.HIDE);
        assertEquals(List.of("test:a", "test:b"), List.copyOf(flags.blocks().keySet()));
        assertSame(flags, flags.with("test:a", Effort.HIDE));
        assertSame(flags, flags.with("test:missing", null));
        assertNull(flags.with("test:a", null).effort("test:a"));
        var many = new HashMap<String, Effort>();
        for (int i = 0; i <= EffortFlags.MAX_BLOCKS; i++) many.put("test:b" + i, Effort.AVOID);
        assertEquals(EffortFlags.MAX_BLOCKS, new EffortFlags(many).size());
    }

    @Test void theStarterListOnlyFlagsVanillaBlocks() {
        assertEquals(Effort.AVOID, EffortFlags.STARTER.effort("minecraft:gold_block"));
        assertEquals(Effort.AVOID, EffortFlags.STARTER.effort("minecraft:lime_shulker_box"));
        assertEquals(Effort.HIDE, EffortFlags.STARTER.effort("minecraft:bedrock"));
        assertNull(EffortFlags.STARTER.effort("minecraft:stone"));
        assertTrue(EffortFlags.STARTER.blocks().keySet().stream().allMatch(block -> block.startsWith("minecraft:")));
    }
}
