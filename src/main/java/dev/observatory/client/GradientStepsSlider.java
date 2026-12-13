package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.Gradients;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** How many steps the gradient has, from one per stop up to {@link Gradients#MAX_STEPS}. */
final class GradientStepsSlider extends AbstractSliderButton {
    GradientStepsSlider(int x, int y, int width) {
        super(x, y, width, PanelStyle.BUTTON_HEIGHT, Component.empty(), 0);
        sync();
        setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.steps.tooltip")));
    }

    private int minimum() { return PalettePanel.stops().size(); }

    void sync() {
        int range = Gradients.MAX_STEPS - minimum();
        value = range <= 0 ? 0 : (PalettePanel.steps() - minimum()) / (double) range;
        updateMessage();
    }

    @Override protected void updateMessage() {
        setMessage(Component.translatable("observatory_debug.palette.steps", PalettePanel.steps()));
    }

    @Override protected void applyValue() {
        PalettePanel.setSteps(minimum() + (int) Math.round(value * (Gradients.MAX_STEPS - minimum())));
        updateMessage();
    }
}
