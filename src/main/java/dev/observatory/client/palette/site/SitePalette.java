package dev.observatory.client.palette.site;

import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.site.Material;
import dev.observatory.palette.site.SiteBox;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Turns what the Palette tab shows into a material for a site role: Variation's mix, Gradient's
 * blocks, or the block selected or searched for in any other mode. The site keeps a copy, so later
 * changes in the Palette tab don't change a role until it is taken again.
 */
public final class SitePalette {
    private SitePalette() {}

    /** What taking from the Palette tab would give now, for a button's tooltip. */
    public static String offer() {
        return switch (PalettePanel.mode()) {
            case VARIATION -> PalettePanel.mix().members().isEmpty() ? "nothing yet: make a mix in Palette → Variation"
                    : "Variation's mix of " + PalettePanel.mix().members().size();
            case GRADIENT -> PalettePanel.gradient().result() == null ? "nothing yet: make a gradient in Palette → Gradient"
                    : "Gradient's " + PalettePanel.gradient().result().steps().size() + " steps";
            default -> {
                Entry block = block();
                yield block == null ? "nothing yet: select a block in the Palette tab" : BlockColorCatalog.name(block.block());
            }
        };
    }

    /** The Palette tab's current mix, gradient or block as a material; null when it shows none. */
    public static @Nullable Material take(SiteBox.Axis gradientAxis, boolean reversed) {
        return switch (PalettePanel.mode()) {
            case VARIATION -> mix();
            case GRADIENT -> gradient(gradientAxis, reversed);
            default -> {
                Entry block = block();
                yield block == null ? null : new Material.Single(block);
            }
        };
    }

    /** The block selected in the Palette tab, or the block its search stands for. */
    public static @Nullable Entry block() {
        String id = PalettePanel.highlighted();
        if (id == null && PalettePanel.source().block() != null) id = PalettePanel.source().block();
        if (id == null) return null;
        var swatch = BlockColorCatalog.index().find(id);
        int rgb = swatch.map(s -> s.color(PalettePanel.filter().face())).orElse(PalettePanel.source().rgb());
        return new Entry(id, rgb);
    }

    private static @Nullable Material mix() {
        var mix = PalettePanel.mix();
        if (mix.members().isEmpty()) return null;
        var entries = new ArrayList<Entry>();
        for (Match match : mix.members()) entries.add(new Entry(match.swatch().block(), match.shownColor()));
        return new Material.Mix(entries, mix.shares(), PalettePanel.wallStyle(Mode.VARIATION), PalettePanel.wallSeed(),
                PalettePanel.fade().amount());
    }

    private static @Nullable Material gradient(SiteBox.Axis axis, boolean reversed) {
        var result = PalettePanel.gradient().result();
        if (result == null || result.steps().isEmpty()) return null;
        List<Entry> steps = result.steps().stream().map(match -> new Entry(match.swatch().block(), match.shownColor())).toList();
        return new Material.Gradient(steps, PalettePanel.wallStyle(Mode.GRADIENT), PalettePanel.wallSeed(), axis, reversed);
    }
}
