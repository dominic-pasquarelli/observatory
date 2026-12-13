package dev.observatory.client;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * One page of the Site tab. A page adds its own controls under the shared rows, says what the
 * header reads, and fills the detail pane, or takes the rest of the tab for itself.
 */
interface SitePane {
    /** The header line and its color. */
    record Header(String text, int color) {}

    /** Adds the page's controls from {@code y}; returns the y under them. */
    int init(int y);

    /** Adds buttons on the footer row, left of Done. */
    default void addFooter(int y) {}

    /** True when the page uses the space under its controls itself instead of the detail pane. */
    default boolean usesRest() { return false; }

    /** Adds the page's own widget in the space under its controls. */
    default void initRest(int top, int bottom) {}

    Header header();

    /** The detail pane's lines; unused when {@link #usesRest()}. */
    default List<Component> details() { return List.of(); }

    /** Updates which controls can be used; called every tick. */
    default void tick() {}

    default void render(GuiGraphics graphics, int mouseX, int mouseY) {}

    default boolean keyPressed(int key) { return false; }

    /**
     * The tab is rebuilt when this changes. By default any edit to the open site rebuilds it, so
     * labels follow; a page that edits continuously, such as painting with a drag, narrows it.
     */
    default Object rebuildKey() { return dev.observatory.client.palette.site.SiteSession.revision(); }
}
