package dev.observatory.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Uses the native button texture, sound and narration while reserving space for an item icon. */
public class IconButton extends Button {
    public static final int ICON_SIZE = 12;
    public static final int ICON_GAP = 4;
    public static final int ICON_SPACE = ICON_SIZE + ICON_GAP;
    public static final int LABEL_PADDING = 4;
    private static final int MARK_COLOR = 0xFF000000 | PanelStyle.ACCENT;
    private final ItemStack icon;
    private final boolean showIcon;
    private boolean marked;
    private boolean iconOnly;
    private static final int TOGGLE_SPACE = 14;
    private boolean toggle;

    public IconButton(String name, Item item, int x, int y, int width, Runnable action, boolean marked) {
        this(name, item, x, y, width, action, marked, true);
    }

    public IconButton(String name, Item item, int x, int y, int width, Runnable action, boolean marked, boolean showIcon) {
        this(Component.literal(name), item, x, y, width, action, marked, showIcon);
    }

    public IconButton(Component name, Item item, int x, int y, int width, Runnable action, boolean marked, boolean showIcon) {
        super(x, y, width, PanelStyle.BUTTON_HEIGHT, name, button -> action.run(), DEFAULT_NARRATION);
        icon = new ItemStack(item);
        this.marked = marked;
        this.showIcon = showIcon;
    }

    /** Shows only the icon, centered; the name is still narrated and should also be the tooltip. */
    public IconButton iconOnly() {
        iconOnly = true;
        return this;
    }

    /**
     * Makes this a switch: the mark is drawn as a filled or empty box at the left edge instead of
     * an underline, so "on" and "off" differ at a glance even when every switch in a row is on.
     */
    public IconButton asToggle() {
        toggle = true;
        return this;
    }

    /** Marks the chosen option of a group with an accent underline, or a switch as on. */
    public void setMarked(boolean marked) { this.marked = marked; }
    public boolean isMarked() { return marked; }

    @Override public void renderString(GuiGraphics graphics, Font font, int color) {
        // A switch that is off reads quieter than one that is on.
        if (toggle && !marked && active) color = (color & 0xFF000000) | PanelStyle.MUTED;
        int labelWidth = font.width(getMessage());
        if (iconOnly) {
            graphics.pose().pushPose();
            graphics.pose().translate(getX() + (getWidth() - ICON_SIZE) / 2F, getY() + (getHeight() - ICON_SIZE) / 2F, 0);
            graphics.pose().scale(0.75F, 0.75F, 1.0F);
            graphics.renderItem(icon, 0, 0);
            graphics.pose().popPose();
        } else if (showIcon && ICON_SPACE + labelWidth + LABEL_PADDING <= getWidth()) {
            int x = getX() + (getWidth() - ICON_SPACE - labelWidth) / 2;
            int y = getY() + (getHeight() - ICON_SIZE) / 2;
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0);
            graphics.pose().scale(0.75F, 0.75F, 1.0F);
            graphics.renderItem(icon, 0, 0);
            graphics.pose().popPose();
            graphics.drawString(font, getMessage(), x + ICON_SPACE, getY() + (getHeight() - 8) / 2, color);
        } else if (toggle) {
            // Centred in the room beside the box, so a narrow switch's label never runs under it.
            renderScrollingString(graphics, font, getMessage(), getX() + TOGGLE_SPACE, getY(), getRight() - 3, getBottom(), color);
        } else {
            super.renderString(graphics, font, color);
        }
        if (toggle) {
            int x = getX() + 5, y = getY() + (getHeight() - 7) / 2;
            graphics.fill(x, y, x + 7, y + 7, 0xFF000000);
            if (marked) graphics.fill(x + 1, y + 1, x + 6, y + 6, MARK_COLOR);
            else graphics.fill(x + 1, y + 1, x + 6, y + 6, 0xFF4A4F58);
        } else if (marked) {
            graphics.fill(getX() + 2, getBottom() - 4, getRight() - 2, getBottom() - 2, MARK_COLOR);
        }
    }
}
