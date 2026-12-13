package dev.observatory.client.gui;

import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/** A color square that does something when clicked, such as opening a color picker; outlined while hovered. */
public final class SwatchButton extends AbstractButton {
    private final IntSupplier color;
    private final Supplier<Component> describe;
    private final Runnable action;
    private String shownTooltip;

    public SwatchButton(int x, int y, int size, IntSupplier color, Supplier<Component> describe, Runnable action) {
        super(x, y, size, size, Component.empty());
        this.color = color;
        this.describe = describe;
        this.action = action;
    }

    @Override public void onPress() { if (active) action.run(); }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int frame = active && isHoveredOrFocused() ? 0xFFFFFFFF : 0xFF000000;
        graphics.fill(getX(), getY(), getRight(), getBottom(), frame);
        graphics.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1, 0xFF000000 | color.getAsInt());
        if (isHovered()) {
            Component text = describe.get();
            if (!text.getString().equals(shownTooltip)) {
                shownTooltip = text.getString();
                setTooltip(Tooltip.create(text));
            }
        }
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        setMessage(describe.get());
        defaultButtonNarrationText(output);
    }
}
