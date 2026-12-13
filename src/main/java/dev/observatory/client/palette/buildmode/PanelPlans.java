package dev.observatory.client.palette.buildmode;

import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Build plans taken from what the Palette tab shows now. */
public final class PanelPlans {
    private PanelPlans() {}

    /** True for the modes a plan can be taken from. */
    public static boolean offers(Mode mode) { return mode == Mode.VARIATION || mode == Mode.GRADIENT; }

    /** The current mix or gradient as a plan, or null when the mode has none or it has no blocks. */
    public static @Nullable BuildPlan current() {
        return switch (PalettePanel.mode()) {
            case VARIATION -> mix();
            case GRADIENT -> gradient();
            default -> null;
        };
    }

    private static @Nullable BuildPlan mix() {
        var mix = PalettePanel.mix();
        if (mix.members().isEmpty()) return null;
        var entries = new ArrayList<BuildPlan.Entry>();
        for (Match match : mix.members()) entries.add(new BuildPlan.Entry(match.swatch().block(), match.shownColor()));
        return BuildPlan.mix("Mix for " + PalettePanel.source().label(), entries, mix.shares(), PalettePanel.wallStyle(Mode.VARIATION),
                PalettePanel.wallSeed(), PalettePanel.fade().amount());
    }

    private static @Nullable BuildPlan gradient() {
        var result = PalettePanel.gradient().result();
        if (result == null || result.steps().isEmpty()) return null;
        List<BuildPlan.Entry> steps = result.steps().stream()
                .map(match -> new BuildPlan.Entry(match.swatch().block(), match.shownColor())).toList();
        var stops = PalettePanel.stops();
        String name = "Gradient " + stops.getFirst().label() + " → " + stops.getLast().label();
        return BuildPlan.gradient(name, steps, PalettePanel.wallStyle(Mode.GRADIENT), PalettePanel.wallSeed(), BuildMode.span());
    }
}
