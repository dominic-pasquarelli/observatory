package dev.observatory.client;

import dev.observatory.palette.BlockSwatch;
import org.jetbrains.annotations.Nullable;

/**
 * One block in the Palette tab's results, or one ideal color heading a group of blocks.
 *
 * @param key identity that survives a refresh, so the selection stays put
 * @param block registry ID, or empty for a color with no block
 * @param shown the block's color for the chosen face, or the color itself
 * @param deltaE distance from what the block stands for, or NaN when it does not apply
 * @param target the ideal color this block stands for, or -1 for none
 * @param prefix short text before the name in list rows, such as a step number
 * @param chooses true when a click chooses the block as the source or stop, as in a name search
 * @param badge short text drawn on the tile, such as a mix share
 * @param tintScale see {@link dev.observatory.client.palette.BlockTiles#draw}
 */
record PaletteResult(String key, String block, @Nullable BlockSwatch swatch, int shown, double deltaE, int target,
        String prefix, boolean chooses, String badge, @Nullable float[] tintScale) {
    static PaletteResult match(String key, BlockSwatch swatch, int shown, double deltaE, int target, String prefix) {
        return new PaletteResult(key, swatch.block(), swatch, shown, deltaE, target, prefix, false, "", null);
    }

    static PaletteResult named(BlockSwatch swatch, int shown) {
        return new PaletteResult("name:" + swatch.block(), swatch.block(), swatch, shown, Double.NaN, -1, "", true, "", null);
    }

    /** A plain color tile that starts a group, such as one harmony color before its blocks. */
    static PaletteResult color(String key, int rgb) {
        return new PaletteResult(key, "", null, rgb, Double.NaN, -1, "", false, "", null);
    }

    boolean isBlock() { return !block.isEmpty(); }

    PaletteResult withBadge(String value) {
        return new PaletteResult(key, block, swatch, shown, deltaE, target, prefix, chooses, value, tintScale);
    }
}
