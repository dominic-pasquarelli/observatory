package dev.observatory.client.palette;

import dev.observatory.palette.Shares;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/**
 * A mix's shares as one bar: each block is a segment as wide as its share of the wall. Drag the
 * line between two segments to move share from one neighbor to the other; click a segment to
 * select its block. The shares themselves stay with the caller, which is told what to move.
 */
public final class ShareBar extends AbstractWidget {
    /** Moves {@code amount} percent from the block at {@code from} to the block at {@code to}. */
    public interface Mover {
        void move(int from, int to, int amount);
    }

    /** @param name the block's name, for the tooltip */
    public record Segment(int rgb, String name) {}

    private static final int GRIP = 3;
    private final Font font;
    private List<Segment> segments = List.of();
    private List<Integer> shares = List.of();
    private int selected = -1;
    private int dragging = -1;
    private Mover mover = (from, to, amount) -> {};
    private IntConsumer onSelect = index -> {};
    private Consumer<Component> tooltips = text -> {};

    public ShareBar(Font font, int x, int y, int width, int height) {
        super(x, y, width, height, Component.translatable("observatory_debug.palette.shares"));
        this.font = font;
    }

    public ShareBar onMove(Mover value) { mover = value; return this; }
    public ShareBar onSelect(IntConsumer value) { onSelect = value; return this; }
    public ShareBar tooltips(Consumer<Component> value) { tooltips = value; return this; }

    /** @param selectedIndex the segment to outline, or -1 */
    public void setContent(List<Segment> values, List<Integer> percents, int selectedIndex) {
        if (values.size() != percents.size()) throw new IllegalArgumentException("One share per segment");
        segments = List.copyOf(values);
        shares = List.copyOf(percents);
        selected = selectedIndex;
        if (dragging >= segments.size() - 1) dragging = -1;
    }

    /** The screen x where segment {@code index} starts; index {@code size} gives the bar's right edge. */
    public int edge(int index) {
        int sum = 0;
        for (int i = 0; i < index && i < shares.size(); i++) sum += shares.get(i);
        return getX() + Math.round((float) getWidth() * sum / Shares.TOTAL);
    }

    private int segmentAt(double mouseX) {
        for (int i = 0; i < segments.size(); i++) if (mouseX < edge(i + 1)) return i;
        return segments.size() - 1;
    }

    /** The line between segments {@code result} and {@code result + 1} under the pointer, or -1. */
    private int dividerAt(double mouseX) {
        int best = -1;
        double bestGap = GRIP + 0.5;
        for (int i = 0; i < segments.size() - 1; i++) {
            double gap = Math.abs(mouseX - edge(i + 1));
            if (gap < bestGap) {
                best = i;
                bestGap = gap;
            }
        }
        return best;
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!active || !visible || button != 0 || segments.isEmpty() || !isMouseOver(mouseX, mouseY)) return false;
        dragging = dividerAt(mouseX);
        if (dragging < 0) onSelect.accept(segmentAt(mouseX));
        return true;
    }

    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (dragging < 0 || dragging >= segments.size() - 1) return false;
        double wanted = (mouseX - getX()) * Shares.TOTAL / Math.max(1, getWidth());
        int boundary = 0;
        for (int i = 0; i <= dragging; i++) boundary += shares.get(i);
        int delta = (int) Math.round(wanted - boundary);
        if (delta > 0) mover.move(dragging + 1, dragging, delta);
        else if (delta < 0) mover.move(dragging, dragging + 1, -delta);
        return true;
    }

    @Override public boolean mouseReleased(double mouseX, double mouseY, int button) {
        boolean was = dragging >= 0;
        dragging = -1;
        return was;
    }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (segments.isEmpty()) return;
        graphics.fill(getX() - 1, getY() - 1, getRight() + 1, getBottom() + 1, 0xFF000000);
        for (int i = 0; i < segments.size(); i++) {
            int from = edge(i), to = edge(i + 1);
            graphics.fill(from, getY(), to, getBottom(), 0xFF000000 | segments.get(i).rgb());
            if (i > 0) graphics.fill(from - 1, getY(), from, getBottom(), 0xFF000000);
            String label = shares.get(i) + "%";
            if (to - from >= font.width(label) + 4 && getHeight() >= 9) {
                int x = from + (to - from - font.width(label)) / 2, y = getY() + (getHeight() - 8) / 2;
                graphics.fill(x - 1, y - 1, x + font.width(label), y + 8, 0x90000000);
                graphics.drawString(font, label, x, y, 0xFFFFFFFF, false);
            }
        }
        if (selected >= 0 && selected < segments.size()) {
            graphics.renderOutline(edge(selected) - 1, getY() - 1, edge(selected + 1) - edge(selected) + 1, getHeight() + 2, 0xFFFFFFFF);
        }
        if (!isMouseOver(mouseX, mouseY) && dragging < 0) return;
        int divider = dragging >= 0 ? dragging : dividerAt(mouseX);
        if (divider >= 0) {
            int x = edge(divider + 1);
            graphics.fill(x - 2, getY() - 2, x + 1, getBottom() + 2, 0xFFFFFFFF);
            tooltips.accept(Component.translatable("observatory_debug.palette.shares.drag",
                    segments.get(divider).name(), shares.get(divider), segments.get(divider + 1).name(), shares.get(divider + 1)));
        } else {
            int index = segmentAt(mouseX);
            tooltips.accept(Component.translatable("observatory_debug.palette.shares.segment", segments.get(index).name(), shares.get(index)));
        }
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }
}
