package dev.observatory.client.gui;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Reuses tooltip objects for repeated text, so widgets refreshed every tick do not allocate a new
 * tooltip each time. Client thread only; the least recently used entries are dropped past a small cap.
 */
public final class Tooltips {
    private static final int CAPACITY = 256;
    private static final Map<Object, Tooltip> CACHE = new LinkedHashMap<>(64, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Object, Tooltip> eldest) { return size() > CAPACITY; }
    };

    private Tooltips() {}

    public static Tooltip of(Component text) {
        return CACHE.computeIfAbsent(text, key -> Tooltip.create(text));
    }

    public static Tooltip literal(String text) {
        return CACHE.computeIfAbsent(text, key -> Tooltip.create(Component.literal(text)));
    }

    /** Sets the tooltip only when it differs, keeping the widget's hover delay state intact. */
    public static void set(AbstractWidget widget, Tooltip tooltip) {
        if (widget.getTooltip() != tooltip) widget.setTooltip(tooltip);
    }
}
