package dev.observatory.client.gui;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** A slider over whole numbers that reads and writes its value elsewhere, labelled by the value. */
public final class IntSlider extends AbstractSliderButton {
    private final int minimum, maximum;
    private final IntSupplier read;
    private final IntConsumer write;
    private final IntFunction<Component> label;

    public IntSlider(int x, int y, int width, int minimum, int maximum, IntSupplier read, IntConsumer write,
            IntFunction<Component> label, Tooltip tooltip) {
        super(x, y, width, PanelStyle.BUTTON_HEIGHT, Component.empty(), 0);
        this.minimum = minimum;
        this.maximum = maximum;
        this.read = read;
        this.write = write;
        this.label = label;
        sync();
        setTooltip(tooltip);
    }

    /** Shows the value as it is now, after something other than this slider changed it. */
    public void sync() {
        value = maximum == minimum ? 0 : (read.getAsInt() - minimum) / (double) (maximum - minimum);
        updateMessage();
    }

    @Override protected void updateMessage() { setMessage(label.apply(read.getAsInt())); }

    @Override protected void applyValue() {
        write.accept(minimum + (int) Math.round(value * (maximum - minimum)));
        updateMessage();
    }
}
