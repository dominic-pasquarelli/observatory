package dev.observatory.client.gui;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** Enables a control with its usual help, or disables it and says why, in one place. */
public final class Availability {
    private Availability() {}

    /**
     * @param reason why the control cannot be used now, or null when it can
     * @param help the tooltip shown while the control is usable; may be null
     */
    public static void apply(AbstractWidget widget, Component reason, Tooltip help) {
        widget.active = reason == null;
        Tooltips.set(widget, reason == null ? help : Tooltips.of(reason));
    }
}
