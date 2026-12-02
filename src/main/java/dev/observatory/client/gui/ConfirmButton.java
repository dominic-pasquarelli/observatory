package dev.observatory.client.gui;

import java.util.function.LongSupplier;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/**
 * A button whose destructive action can require a second press. The first press arms it: the
 * label and tooltip change to ask for confirmation. A second press within {@link #WINDOW_MILLIS}
 * runs the action; losing focus, becoming inactive or waiting too long disarms it.
 */
public class ConfirmButton extends AbstractButton {
    public static final long WINDOW_MILLIS = 4000;
    private final Runnable action;
    private final LongSupplier clock;
    private Component label;
    private Component confirmLabel;
    private Tooltip confirmTooltip;
    private Tooltip tooltip;
    private boolean confirm;
    private long armedAt = -1;

    public ConfirmButton(int x, int y, int width, Component label, Runnable action) {
        this(x, y, width, label, action, Util::getMillis);
    }

    ConfirmButton(int x, int y, int width, Component label, Runnable action, LongSupplier clock) {
        super(x, y, width, PanelStyle.BUTTON_HEIGHT, label);
        this.action = action;
        this.clock = clock;
        this.label = label;
    }

    /**
     * @param label the label while not armed
     * @param confirm whether a press only arms the button
     * @param confirmLabel the label while armed
     * @param confirmTooltip the tooltip while armed
     */
    public void configure(Component label, boolean confirm, Component confirmLabel, Tooltip confirmTooltip) {
        this.label = label;
        this.confirm = confirm;
        this.confirmLabel = confirmLabel;
        this.confirmTooltip = confirmTooltip;
        if (!confirm) armedAt = -1;
        show();
    }

    /** True while a first press waits for its confirmation. Expiry or deactivation cancels it. */
    public boolean armed() {
        if (armedAt >= 0 && (!active || clock.getAsLong() - armedAt >= WINDOW_MILLIS)) armedAt = -1;
        return armedAt >= 0;
    }

    public void disarm() {
        if (armedAt < 0) return;
        armedAt = -1;
        show();
    }

    @Override public void onPress() {
        if (confirm && !armed()) {
            armedAt = clock.getAsLong();
            show();
            return;
        }
        armedAt = -1;
        show();
        action.run();
    }

    /** Keeps the tooltip shown while not armed; the confirmation tooltip takes over while armed. */
    @Override public void setTooltip(Tooltip tooltip) {
        if (tooltip == this.tooltip) return;
        this.tooltip = tooltip;
        show();
    }

    @Override public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused) disarm();
    }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (armedAt >= 0 && !armed()) show();
        super.renderWidget(graphics, mouseX, mouseY, partialTick);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }

    private void show() {
        boolean armed = armed();
        setMessage(armed && confirmLabel != null ? confirmLabel : label);
        super.setTooltip(armed && confirmTooltip != null ? confirmTooltip : tooltip);
    }
}
