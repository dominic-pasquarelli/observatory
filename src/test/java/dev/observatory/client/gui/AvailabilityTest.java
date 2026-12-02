package dev.observatory.client.gui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class AvailabilityTest {
    private final Button button = Button.builder(Component.literal("Record"), pressed -> {}).build();
    private final Tooltip help = Tooltip.create(Component.literal("Capture positions."));

    @Test void disabledControlAlwaysExplainsWhyAndRestoresItsHelpWhenUsable() {
        Availability.apply(button, Component.literal("Stop the current recording first."), help);
        assertFalse(button.active);
        assertSame(Tooltips.of(Component.literal("Stop the current recording first.")), button.getTooltip());

        Availability.apply(button, null, help);
        assertTrue(button.active);
        assertSame(help, button.getTooltip());
    }

    @Test void usableControlWithoutHelpHasNoTooltip() {
        Availability.apply(button, Component.literal("Waiting."), null);
        Availability.apply(button, null, null);
        assertNull(button.getTooltip());
    }

    @Test void repeatedReasonsReuseOneTooltip() {
        Availability.apply(button, Component.translatable("observatory_debug.reason.not_fresh"), help);
        Tooltip first = button.getTooltip();
        Availability.apply(button, Component.translatable("observatory_debug.reason.not_fresh"), help);
        assertSame(first, button.getTooltip());
    }
}
