package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** Shared layout helpers for panel sections. */
abstract class AbstractSection implements PanelSection {
    static final int GAP = PanelStyle.GAP;
    static final int BUTTON_HEIGHT = PanelStyle.BUTTON_HEIGHT;
    final PanelHost host;
    final PanelLayout layout;
    final Font font;

    AbstractSection(PanelHost host, PanelLayout layout) {
        this.host = host;
        this.layout = layout;
        this.font = host.font();
    }

    Minecraft minecraft() { return Minecraft.getInstance(); }

    int innerLeft() { return layout.innerLeft(); }
    int innerRight() { return layout.innerRight(); }
    int innerWidth() { return layout.innerWidth(); }
    int contentTop() { return layout.contentTop(); }
    int footer() { return layout.footer(); }

    Button button(String label, int x, int y, int width, Runnable action) {
        return button(Component.literal(label), x, y, width, action);
    }

    Button button(Component label, int x, int y, int width, Runnable action) {
        return Button.builder(label, button -> action.run()).bounds(x, y, width, BUTTON_HEIGHT).build();
    }

    String fit(String value, int available) { return font.plainSubstrByWidth(value, Math.max(0, available)); }

    void drawRight(GuiGraphics graphics, String value, int x, int y, int color) {
        graphics.drawString(font, value, x - font.width(value), y, color);
    }
}
