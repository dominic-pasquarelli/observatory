package dev.observatory.client.gui;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.network.chat.Component;

/**
 * A scrolling list of rows, each holding a few widgets side by side. Heading rows name a group of
 * the rows below them, and a widget can carry a colour swatch that ties it to what it draws.
 */
public final class WidgetRowList extends ContainerObjectSelectionList<WidgetRowList.Row> {
    private static final int SWATCH = 3;
    private final Font font;
    private final Map<AbstractWidget, Integer> swatches = new IdentityHashMap<>();

    public WidgetRowList(Minecraft minecraft, int x, int y, int width, int height) {
        super(minecraft, width, Math.max(16, height), y, 24);
        font = minecraft.font;
        setX(x);
        centerListVertically = false;
    }

    @Override public int getRowWidth() { return getWidth() - 24; }
    @Override protected int getScrollbarPosition() { return getRight() - 7; }

    public void add(AbstractWidget... widgets) { addEntry(new Row(List.of(widgets), null, null)); }

    /** Adds a row that names the group below it; {@code note} is drawn after the title and may be null. */
    public void heading(Component title, Component note) { addEntry(new Row(List.of(), title, note)); }

    /**
     * Adds a titled group, packing its widgets {@code columns} to a row. Every widget is given the
     * same width, so groups line up in columns down the list.
     */
    public void group(Component title, Component note, int columns, List<? extends AbstractWidget> widgets) {
        heading(title, note);
        int width = columnWidth(columns);
        for (int start = 0; start < widgets.size(); start += columns) {
            var row = new ArrayList<AbstractWidget>(widgets.subList(start, Math.min(widgets.size(), start + columns)));
            for (AbstractWidget widget : row) widget.setWidth(width);
            addEntry(new Row(List.copyOf(row), null, null));
        }
    }

    /** The width of one widget when a row holds {@code columns} of them. */
    public int columnWidth(int columns) { return (getRowWidth() - (columns - 1) * PanelStyle.GAP) / columns; }

    /** Draws a small square of {@code rgb} at the widget's left edge. */
    public void swatch(AbstractWidget widget, int rgb) { swatches.put(widget, rgb); }

    public final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> widgets;
        private final Component title, note;

        Row(List<AbstractWidget> widgets, Component title, Component note) {
            this.widgets = widgets;
            this.title = title;
            this.note = note;
        }

        @Override public List<? extends GuiEventListener> children() { return widgets; }
        @Override public List<? extends NarratableEntry> narratables() { return widgets; }

        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            int left = x - 2;
            if (title != null) {
                // Sits low in its row, close to the controls it names.
                int textY = y + height - 10;
                graphics.drawString(font, title, left, textY, PanelStyle.ACCENT, false);
                int after = left + font.width(title) + 8;
                if (note != null && after + font.width(note) <= left + width) graphics.drawString(font, note, after, textY, PanelStyle.MUTED, false);
                else graphics.fill(after, textY + 4, left + width, textY + 5, PanelStyle.DIVIDER);
                return;
            }
            int widgetX = left;
            for (AbstractWidget widget : widgets) {
                widget.setPosition(widgetX, y);
                widget.render(graphics, mouseX, mouseY, partialTick);
                Integer rgb = swatches.get(widget);
                if (rgb != null) {
                    // A bar inside the left edge: narrow enough that the longest centred label clears it.
                    int barLeft = widgetX + 2, barTop = y + 3, barBottom = y + widget.getHeight() - 3;
                    graphics.fill(barLeft, barTop - 1, barLeft + SWATCH + 1, barBottom + 1, 0xFF000000);
                    graphics.fill(barLeft, barTop, barLeft + SWATCH, barBottom, PanelStyle.opaque(rgb));
                }
                widgetX += widget.getWidth() + PanelStyle.GAP;
            }
        }
    }
}
