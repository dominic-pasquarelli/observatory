package dev.observatory.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * A flat row of a navigation column: an item icon, and a name when the column has room for one.
 * The selected row is the brightest; it keeps the vanilla button's sound, focus and narration.
 */
public final class NavButton extends Button {
    public static final int ICON_SIZE = 12;
    private static final int PADDING = 6;
    private static final int ICON_GAP = 5;
    private final ItemStack icon;
    private final boolean labelled;
    private boolean selected;

    public NavButton(Component name, Item item, int x, int y, int width, int height, boolean labelled, Runnable action) {
        super(x, y, width, height, name, button -> action.run(), DEFAULT_NARRATION);
        icon = new ItemStack(item);
        this.labelled = labelled;
    }

    /** The width a labelled row needs for {@code name}. */
    public static int labelledWidth(Font font, Component name) {
        return PADDING + ICON_SIZE + ICON_GAP + font.width(name) + PADDING;
    }

    /** Marks the row for the place the reader is now. A selected row is drawn bright even when it is not clickable. */
    public void setSelected(boolean selected) { this.selected = selected; }
    public boolean isSelected() { return selected; }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean lit = active && (isHovered() || isFocused());
        if (selected) {
            graphics.fill(getX(), getY(), getRight(), getBottom(), PanelStyle.SELECTED_FILL);
            graphics.fill(getX(), getY() + 1, getX() + 2, getBottom() - 1, PanelStyle.opaque(PanelStyle.ACCENT));
        } else if (lit) {
            graphics.fill(getX(), getY(), getRight(), getBottom(), PanelStyle.HOVER_FILL);
        }
        if (isFocused()) graphics.renderOutline(getX(), getY(), getWidth(), getHeight(), 0xA0FFFFFF);

        int iconX = labelled ? getX() + PADDING : getX() + (getWidth() - ICON_SIZE) / 2;
        int iconY = getY() + (getHeight() - ICON_SIZE) / 2;
        graphics.pose().pushPose();
        graphics.pose().translate(iconX, iconY, 0);
        graphics.pose().scale(0.75F, 0.75F, 1.0F);
        graphics.renderItem(icon, 0, 0);
        graphics.pose().popPose();
        // Dim the icon of a row that cannot be used, as its label is dimmed.
        if (!active && !selected) {
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 200);
            graphics.fill(iconX, iconY, iconX + ICON_SIZE, iconY + ICON_SIZE, 0x90121318);
            graphics.pose().popPose();
        }
        if (!labelled) return;
        int color = selected || lit ? PanelStyle.WHITE : active ? PanelStyle.QUIET : PanelStyle.FAINT;
        Font font = Minecraft.getInstance().font;
        int room = getRight() - PADDING - (iconX + ICON_SIZE + ICON_GAP);
        String label = getMessage().getString();
        if (font.width(label) > room) label = font.plainSubstrByWidth(label, room);
        graphics.drawString(font, label, iconX + ICON_SIZE + ICON_GAP, getY() + (getHeight() - 8) / 2, color);
    }
}
