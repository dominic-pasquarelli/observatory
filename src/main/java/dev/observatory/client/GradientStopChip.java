package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.PalettePanel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/** A small color button for one gradient stop; the selected one is outlined. */
final class GradientStopChip extends AbstractButton {
    private final int index;

    GradientStopChip(int x, int y, int width, int index) {
        super(x, y, width, PanelStyle.BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.stop", index + 1));
        this.index = index;
        setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.stop.tooltip", index + 1,
                PalettePanel.stops().get(index).label())));
    }

    @Override public void onPress() { PalettePanel.selectStop(index); }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int color = PalettePanel.stops().get(index).color(PalettePanel.filter().face());
        boolean selected = PalettePanel.selectedStop() == index;
        int frame = selected ? 0xFFFFFFFF : isHoveredOrFocused() ? 0xFFB8B8B8 : 0xFF000000;
        graphics.fill(getX(), getY(), getRight(), getBottom(), frame);
        graphics.fill(getX() + 2, getY() + 2, getRight() - 2, getBottom() - 2, 0xFF000000 | color);
        if (selected) graphics.fill(getX() + 2, getBottom() - 3, getRight() - 2, getBottom() - 2, 0xFF000000 | PanelStyle.ACCENT);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
}
