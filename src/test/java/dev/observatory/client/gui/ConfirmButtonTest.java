package dev.observatory.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class ConfirmButtonTest {
    private final AtomicLong now = new AtomicLong(1_000);
    private final AtomicInteger runs = new AtomicInteger();
    private final Tooltip help = Tooltip.create(Component.literal("Discard the capture."));
    private final Tooltip armedHelp = Tooltip.create(Component.literal("Press again to discard."));
    private final ConfirmButton button = new ConfirmButton(0, 0, 80, Component.literal("Clear"), runs::incrementAndGet, now::get);

    ConfirmButtonTest() {
        button.configure(Component.literal("Clear"), true, Component.literal("Confirm clear"), armedHelp);
        button.setTooltip(help);
    }

    @Test void firstPressOnlyAsksAndTheSecondRuns() {
        button.onPress();
        assertEquals(0, runs.get());
        assertEquals("Confirm clear", button.getMessage().getString());
        assertSame(armedHelp, button.getTooltip());
        now.addAndGet(ConfirmButton.WINDOW_MILLIS - 1);
        button.onPress();
        assertEquals(1, runs.get());
        assertEquals("Clear", button.getMessage().getString());
        assertSame(help, button.getTooltip());
    }

    @Test void lateSecondPressStartsOverInsteadOfRunning() {
        button.onPress();
        now.addAndGet(ConfirmButton.WINDOW_MILLIS);
        assertFalse(button.armed());
        button.onPress();
        assertEquals(0, runs.get());
        assertTrue(button.armed());
    }

    @Test void losingFocusOrBecomingUnavailableDisarms() {
        button.onPress();
        button.setFocused(false);
        assertFalse(button.armed());
        assertEquals("Clear", button.getMessage().getString());

        button.onPress();
        button.active = false;
        assertFalse(button.armed());
        button.active = true;
        button.onPress();
        assertEquals(0, runs.get(), "A press made before the button was disabled must not count as the first of two");
    }

    @Test void nothingToLoseRunsOnTheFirstPress() {
        button.onPress();
        button.configure(Component.literal("Record"), false, null, null);
        assertFalse(button.armed());
        button.onPress();
        assertEquals(1, runs.get());
    }

    @Test void refreshedHelpWhileArmedWaitsUntilDisarmed() {
        button.onPress();
        Tooltip newer = Tooltip.create(Component.literal("Discard the newer capture."));
        button.setTooltip(newer);
        assertSame(armedHelp, button.getTooltip());
        button.disarm();
        assertSame(newer, button.getTooltip());
    }
}
