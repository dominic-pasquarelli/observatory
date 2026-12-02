package dev.observatory.client.gui;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;

/** A scrolling list of rows, each holding a few widgets side by side. */
public final class WidgetRowList extends ContainerObjectSelectionList<WidgetRowList.Row> {
    public WidgetRowList(Minecraft minecraft, int x, int y, int width, int height) {
        super(minecraft, width, Math.max(16, height), y, 24);
        setX(x);
        centerListVertically = false;
    }

    @Override public int getRowWidth() { return getWidth() - 24; }
    @Override protected int getScrollbarPosition() { return getRight() - 7; }

    public void add(AbstractWidget... widgets) { addEntry(new Row(List.of(widgets))); }

    public static final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> widgets;

        Row(List<AbstractWidget> widgets) { this.widgets = widgets; }

        @Override public List<? extends GuiEventListener> children() { return widgets; }
        @Override public List<? extends NarratableEntry> narratables() { return widgets; }

        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            int widgetX = x - 2;
            for (AbstractWidget widget : widgets) {
                widget.setPosition(widgetX, y);
                widget.render(graphics, mouseX, mouseY, partialTick);
                widgetX += widget.getWidth() + PanelStyle.GAP;
            }
        }
    }
}
