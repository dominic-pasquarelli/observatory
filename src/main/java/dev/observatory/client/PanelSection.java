package dev.observatory.client;

import dev.observatory.model.InspectionData.Snapshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.events.GuiEventListener;

/**
 * One tab of the Observatory panel. The screen creates a fresh section whenever it rebuilds its
 * widgets, so a section only keeps what it shows; session choices live in {@link ClientPanel}.
 */
interface PanelSection {
    /** Adds this tab's widgets through the host. */
    void init();

    /** Called every client tick while the panel is open; {@code changed} marks a new snapshot. */
    void tick(Snapshot snapshot, boolean changed);

    /** Draws headers and other text behind the widgets. */
    default void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {}

    /** Handles a key the focused widget did not need; returns true when consumed. */
    default boolean keyPressed(int key, int scanCode, int modifiers) { return false; }

    /** The widget to focus when the tab opens, or null for the screen's default. */
    default GuiEventListener initialFocus() { return null; }

    /** True when session state changed in a way that needs a fresh set of widgets. */
    default boolean needsRebuild() { return false; }
}
