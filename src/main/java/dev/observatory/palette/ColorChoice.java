package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import java.util.Objects;

/**
 * A chosen color: a typed hex value, a block from the catalog, or a placed block whose biome tint
 * was read where it stands.
 *
 * @param label what the player sees, such as {@code #A2834F} or a block name
 * @param rgb the typed color; for a block, its all-faces color
 * @param swatch the block's colors, or null for a typed color
 */
public record ColorChoice(String label, int rgb, BlockSwatch swatch) {
    public ColorChoice {
        Objects.requireNonNull(label, "label");
        rgb &= 0xFFFFFF;
    }

    public static ColorChoice hex(int rgb) { return new ColorChoice(ColorMath.hex(rgb), rgb, null); }

    public static ColorChoice block(BlockSwatch swatch, String label) {
        return new ColorChoice(label, swatch.all().rgb(), swatch);
    }

    /** The color compared against blocks: the chosen face of a block, or the typed color. */
    public int color(Face face) { return swatch == null ? rgb : swatch.color(face); }

    /** The block's registry ID, or null for a typed color. */
    public String block() { return swatch == null ? null : swatch.block(); }
}
