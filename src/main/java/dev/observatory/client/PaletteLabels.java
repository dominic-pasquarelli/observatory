package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.client.palette.PalettePanel.Fade;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.EffortFlags.Effort;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.RoomPlan.Surface;
import dev.observatory.palette.SwatchFilter.Pool;
import dev.observatory.palette.SwatchFilter.Texture;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Spread;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

/** Translated names for the Palette tab's modes, choices and block notes. */
final class PaletteLabels {
    private PaletteLabels() {}

    static Component modeName(Mode mode) {
        return Component.translatable("observatory_debug.palette.mode." + mode.name().toLowerCase(Locale.ROOT));
    }

    static Item modeIcon(Mode mode) {
        return switch (mode) {
            case MATCH -> Items.SPYGLASS;
            case GRADIENT -> Items.MAGENTA_DYE;
            case VARIATION -> Items.MOSSY_COBBLESTONE;
            case HARMONY -> Items.NOTE_BLOCK;
            case ROOM -> Items.OAK_DOOR;
            case PALETTES -> Items.CHEST;
        };
    }

    static String schemeName(Harmony harmony) {
        return Component.translatable("observatory_debug.palette.harmony." + harmony.name().toLowerCase(Locale.ROOT)).getString();
    }

    static Component faceLabel(Face face) {
        return Component.translatable("observatory_debug.palette.face." + face.name().toLowerCase(Locale.ROOT));
    }

    static Component poolLabel(Pool pool) {
        return Component.translatable("observatory_debug.palette.pool." + pool.name().toLowerCase(Locale.ROOT));
    }

    static Component textureLabel(Texture texture) {
        return Component.translatable("observatory_debug.palette.texture." + texture.name().toLowerCase(Locale.ROOT));
    }

    static Component materialLabel(Material material) {
        return Component.translatable("observatory_debug.palette.material." + material.name().toLowerCase(Locale.ROOT));
    }

    static Component lookLabel(Look look) {
        return Component.translatable("observatory_debug.palette.look." + look.name().toLowerCase(Locale.ROOT));
    }

    static Component fadeLabel(Fade fade) {
        return Component.translatable("observatory_debug.palette.fade." + fade.name().toLowerCase(Locale.ROOT));
    }

    static Component roomSchemeLabel(RoomPlan.Scheme scheme) {
        return Component.translatable("observatory_debug.palette.room.scheme." + scheme.name().toLowerCase(Locale.ROOT));
    }

    static Component perSurfaceLabel(int count) {
        return Component.translatable("observatory_debug.palette.room.per_surface.value", count);
    }

    static Component sizeLabel(String side, int value) {
        return Component.translatable("observatory_debug.palette.room." + side, value);
    }

    static String surfaceLabel(Surface surface) {
        return Component.translatable("observatory_debug.palette.room.surface." + surface.name().toLowerCase(Locale.ROOT)).getString();
    }

    static Component blocksLabel(int count) {
        return Component.translatable("observatory_debug.palette.mix.blocks.value", count);
    }

    static Component effortLabel(@Nullable Effort effort) {
        return Component.translatable("observatory_debug.palette.effort." + (effort == null ? "none" : effort.name().toLowerCase(Locale.ROOT)));
    }

    static Component spreadLabel(Spread spread) {
        return Component.translatable("observatory_debug.palette.spread." + spread.name().toLowerCase(Locale.ROOT));
    }

    static Component styleLabel(Style style) {
        return Component.translatable("observatory_debug.palette.pattern." + style.name().toLowerCase(Locale.ROOT));
    }

    /** Short notes about a block, such as its biome tint, for the second line of a row. */
    static String traits(@Nullable BlockSwatch swatch) {
        if (swatch == null) return "Not installed";
        var notes = new ArrayList<String>();
        if (swatch.has(Trait.TINTED)) notes.add("Biome tint");
        if (swatch.has(Trait.APPROXIMATE)) notes.add("Approximate");
        if (swatch.has(Trait.FALLS)) notes.add("Falls");
        if (swatch.has(Trait.LIGHT)) notes.add("Light");
        if (swatch.has(Trait.INFESTED)) notes.add("Infested");
        if (!swatch.has(Trait.ITEM)) notes.add("No item");
        else if (!swatch.has(Trait.FULL_BLOCK)) notes.add(swatch.has(Trait.CUBE) ? "See-through" : "Partial");
        return String.join(" · ", notes);
    }
}
