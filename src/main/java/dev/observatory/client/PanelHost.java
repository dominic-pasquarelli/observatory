package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.network.chat.Component;

/** Services the panel screen offers to its sections. */
interface PanelHost {
    /** Adds a rendered, focusable widget to the screen and returns it. */
    <T extends GuiEventListener & Renderable & NarratableEntry> T place(T widget);

    Font font();

    /** Shows a tooltip for this frame only, for text drawn outside widgets. */
    void showTooltip(Component text);

    void openTab(Tab tab);

    void closePanel();
}
