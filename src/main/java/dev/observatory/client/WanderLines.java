package dev.observatory.client;

import dev.observatory.client.WanderText.Line;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** The wander check as panel lines: {@link WanderText} colored, with a legend for the world tiles. */
final class WanderLines {
    private WanderLines() {}

    /** The title, findings and legend; empty when nothing is held or asked for. */
    static List<Component> block(View view, boolean pending, String name) {
        var lines = new ArrayList<Component>();
        if (view == null && !pending) return lines;
        int titleColor = view == null ? PanelStyle.WHITE : switch (view.status()) {
            case READY -> PanelStyle.ACCENT;
            case SCANNING -> PanelStyle.WHITE;
            case UNKNOWN, UNSUPPORTED -> PanelStyle.WARNING;
        };
        lines.add(Component.literal(WanderText.title(view, pending, name)).withColor(titleColor));
        for (Line line : WanderText.details(view)) {
            lines.add(line.text().isEmpty() ? Component.empty() : Component.literal(line.text()).withColor(color(line.tone())));
        }
        if (view != null && view.status() == Status.READY) {
            lines.add(Component.empty());
            lines.addAll(legend());
        }
        return lines;
    }

    static List<Component> legend() {
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("Legend: showing " + WanderText.layerName(WanderClient.layer()).toLowerCase(Locale.ROOT)
                + "; change it in Overlays").withColor(PanelStyle.WHITE));
        lines.add(Component.empty().append(swatch(WanderOverlay.LESS_COLOR)).append(label(" less likely than an even share  "))
                .append(swatch(WanderOverlay.EVEN_COLOR)).append(label(" about even  "))
                .append(swatch(WanderOverlay.MORE_COLOR)).append(label(" likelier, strongest at 8 times or more")));
        lines.add(Component.empty().append(swatch(WanderOverlay.COST_LOW_COLOR)).append(swatch(WanderOverlay.COST_HIGH_COLOR))
                .append(label(" route cost, small to large")));
        lines.add(Component.empty().append(swatch(WanderOverlay.UNREACHABLE_COLOR)).append(label(" can't walk there  "))
                .append(swatch(WanderOverlay.UNKNOWN_COLOR)).append(label(" reach unknown  "))
                .append(swatch(WanderOverlay.START_COLOR)).append(label(" where it stood")));
        return lines;
    }

    private static MutableComponent swatch(int rgb) { return Component.literal("■").withColor(rgb); }
    private static MutableComponent label(String text) { return Component.literal(text).withColor(PanelStyle.MUTED); }

    private static int color(WanderText.Tone tone) {
        return switch (tone) {
            case PLAIN -> PanelStyle.WHITE;
            case MUTED -> PanelStyle.MUTED;
            case HEADING -> PanelStyle.ACCENT;
            case WARNING -> PanelStyle.WARNING;
        };
    }
}
