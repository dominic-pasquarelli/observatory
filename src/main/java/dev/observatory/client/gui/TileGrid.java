package dev.observatory.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * A scrolling grid of square tiles with one selected tile. Items are identified by a key, so a
 * data refresh keeps the selection. Arrow keys move the selection, Enter or a double click
 * activates it, and the hovered tile's description is shown as a tooltip.
 */
public class TileGrid<T> extends AbstractWidget {
    private static final int PADDING = 3;
    private static final int SCROLLBAR = 6;
    private static final long DOUBLE_CLICK_MILLIS = 325;

    /** Draws one tile into the square at ({@code x}, {@code y}). */
    public interface Painter<T> {
        void paint(GuiGraphics graphics, T item, int x, int y, int size, boolean hovered);
    }

    private final Font font;
    private final Function<T, Object> key;
    @Nullable private final Painter<T> painter;
    private final Function<T, Component> describe;
    private Predicate<T> startsLine = item -> false;
    private Consumer<T> onSelect = item -> {};
    private Consumer<T> onActivate = item -> {};
    private Consumer<Component> tooltips = text -> {};
    private Supplier<String> emptyText = () -> "";
    private List<T> items = List.of();
    /** Tile positions in content coordinates, two per item. */
    private int[] positions = new int[0];
    private int layoutWidth = -1, contentHeight;
    private int tile;
    private int selected = -1;
    private double scroll;
    private boolean draggingBar;
    private int lastClicked = -1;
    private long lastClickTime;

    /** @param painter draws each tile; null when a subclass overrides {@link #paint} instead */
    public TileGrid(Font font, int x, int y, int width, int height, int tile, Function<T, Object> key, @Nullable Painter<T> painter,
            Function<T, Component> describe) {
        super(x, y, width, height, Component.empty());
        this.font = font;
        this.tile = tile;
        this.key = key;
        this.painter = painter;
        this.describe = describe;
    }

    public TileGrid<T> startsLine(Predicate<T> value) { startsLine = value; layoutWidth = -1; return this; }
    public TileGrid<T> onSelect(Consumer<T> value) { onSelect = value; return this; }
    public TileGrid<T> onActivate(Consumer<T> value) { onActivate = value; return this; }
    public TileGrid<T> tooltips(Consumer<Component> value) { tooltips = value; return this; }
    public TileGrid<T> emptyText(Supplier<String> value) { emptyText = value; return this; }

    public int tileSize() { return tile; }

    public void setTileSize(int value) {
        if (tile == value) return;
        tile = value;
        layoutWidth = -1;
    }

    public List<T> items() { return items; }

    /** Replaces the items, keeping the selected key when it is still present. */
    public void setItems(List<T> values) {
        Object kept = selectedKey();
        items = List.copyOf(values);
        layoutWidth = -1;
        selected = indexOf(kept);
        clampScroll();
    }

    @Nullable public T selected() { return selected >= 0 && selected < items.size() ? items.get(selected) : null; }

    @Nullable public Object selectedKey() { T item = selected(); return item == null ? null : key.apply(item); }

    /** Shows {@code value}'s tile as selected without reporting a choice. */
    public void select(@Nullable Object value) {
        selected = indexOf(value);
        if (selected >= 0) reveal(selected);
    }

    private int indexOf(@Nullable Object value) {
        if (value == null) return -1;
        for (int i = 0; i < items.size(); i++) if (value.equals(key.apply(items.get(i)))) return i;
        return -1;
    }

    private void choose(int index) {
        selected = index;
        if (index >= 0) reveal(index);
        onSelect.accept(selected());
    }

    // Layout

    private int step() { return tile + 2; }

    private int columns() { return Math.max(1, (getWidth() - 2 * PADDING - SCROLLBAR + 2) / step()); }

    private void layout() {
        if (layoutWidth == getWidth() && positions.length == items.size() * 2) return;
        layoutWidth = getWidth();
        positions = new int[items.size() * 2];
        int columns = columns(), column = 0, row = 0;
        for (int i = 0; i < items.size(); i++) {
            if (column >= columns || (i > 0 && column > 0 && startsLine.test(items.get(i)))) {
                column = 0;
                row++;
            }
            positions[i * 2] = PADDING + column * step();
            positions[i * 2 + 1] = PADDING + row * step();
            column++;
        }
        contentHeight = items.isEmpty() ? 0 : PADDING * 2 + (row + 1) * step() - 2;
    }

    private int maxScroll() { return Math.max(0, contentHeight - getHeight()); }

    private void clampScroll() {
        layout();
        scroll = Math.max(0, Math.min(maxScroll(), scroll));
    }

    private void reveal(int index) {
        layout();
        int top = positions[index * 2 + 1];
        if (top - PADDING < scroll) scroll = top - PADDING;
        else if (top + tile + PADDING > scroll + getHeight()) scroll = top + tile + PADDING - getHeight();
        clampScroll();
    }

    private int itemAt(double mouseX, double mouseY) {
        layout();
        double x = mouseX - getX(), y = mouseY - getY() + scroll;
        for (int i = 0; i < items.size(); i++) {
            int left = positions[i * 2], top = positions[i * 2 + 1];
            if (x >= left && x < left + tile && y >= top && y < top + tile) return i;
        }
        return -1;
    }

    private boolean overBar(double mouseX) { return maxScroll() > 0 && mouseX >= getRight() - SCROLLBAR; }

    // Input

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!active || !visible || !isMouseOver(mouseX, mouseY) || button != 0) return false;
        if (overBar(mouseX)) {
            draggingBar = true;
            scrollToPointer(mouseY);
            return true;
        }
        int index = itemAt(mouseX, mouseY);
        if (index < 0) return true;
        long now = Util.getMillis();
        boolean twice = index == lastClicked && index == selected && now - lastClickTime < DOUBLE_CLICK_MILLIS;
        lastClicked = index;
        lastClickTime = now;
        choose(index);
        if (twice) onActivate.accept(items.get(index));
        return true;
    }

    @Override public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!draggingBar) return false;
        scrollToPointer(mouseY);
        return true;
    }

    @Override public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingBar = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void scrollToPointer(double mouseY) {
        double fraction = (mouseY - getY()) / Math.max(1, getHeight());
        scroll = fraction * maxScroll();
        clampScroll();
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!visible || !isMouseOver(mouseX, mouseY)) return false;
        scroll -= scrollY * step();
        clampScroll();
        return true;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (!active || !visible || items.isEmpty()) return false;
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) {
            if (selected() == null) return false;
            onActivate.accept(selected());
            return true;
        }
        int next = switch (key) {
            case GLFW.GLFW_KEY_LEFT -> selected < 0 ? 0 : Math.max(0, selected - 1);
            case GLFW.GLFW_KEY_RIGHT -> selected < 0 ? 0 : Math.min(items.size() - 1, selected + 1);
            case GLFW.GLFW_KEY_UP -> selected < 0 ? 0 : vertical(-1);
            case GLFW.GLFW_KEY_DOWN -> selected < 0 ? 0 : vertical(1);
            case GLFW.GLFW_KEY_HOME -> 0;
            case GLFW.GLFW_KEY_END -> items.size() - 1;
            default -> -2;
        };
        if (next == -2) return false;
        if (next != selected) choose(next);
        return true;
    }

    /** The tile in the next row up or down whose column is nearest the selected one. */
    private int vertical(int direction) {
        layout();
        int x = positions[selected * 2], y = positions[selected * 2 + 1];
        int best = selected, bestRowGap = Integer.MAX_VALUE, bestColumnGap = Integer.MAX_VALUE;
        for (int i = 0; i < items.size(); i++) {
            int rowGap = (positions[i * 2 + 1] - y) * direction;
            if (rowGap <= 0) continue;
            int columnGap = Math.abs(positions[i * 2] - x);
            if (rowGap < bestRowGap || (rowGap == bestRowGap && columnGap < bestColumnGap)) {
                best = i;
                bestRowGap = rowGap;
                bestColumnGap = columnGap;
            }
        }
        return best;
    }

    // Drawing

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        layout();
        clampScroll();
        graphics.fill(getX(), getY(), getRight(), getBottom(), 0x60000000);
        if (isFocused()) graphics.renderOutline(getX(), getY(), getWidth(), getHeight(), 0x60FFFFFF);
        if (items.isEmpty()) {
            int y = getY() + 8;
            for (FormattedCharSequence line : font.split(Component.literal(emptyText.get()), getWidth() - 12)) {
                if (y + 9 > getBottom()) break;
                graphics.drawCenteredString(font, line, getX() + getWidth() / 2, y, PanelStyle.MUTED);
                y += 11;
            }
            return;
        }
        int hovered = isMouseOver(mouseX, mouseY) && !overBar(mouseX) ? itemAt(mouseX, mouseY) : -1;
        graphics.enableScissor(getX(), getY(), getRight(), getBottom());
        for (int i = 0; i < items.size(); i++) {
            int x = getX() + positions[i * 2], y = getY() + positions[i * 2 + 1] - (int) Math.round(scroll);
            if (y + tile < getY() || y > getBottom()) continue;
            paint(graphics, items.get(i), x, y, tile, i == hovered);
            if (i == selected) {
                graphics.renderOutline(x - 2, y - 2, tile + 4, tile + 4, 0xFF000000);
                graphics.renderOutline(x - 1, y - 1, tile + 2, tile + 2, 0xFFFFFFFF);
            } else if (i == hovered) {
                graphics.renderOutline(x - 1, y - 1, tile + 2, tile + 2, 0xFFB8B8B8);
            }
        }
        graphics.disableScissor();
        if (maxScroll() > 0) {
            int track = getRight() - SCROLLBAR + 2;
            int thumb = Math.max(16, getHeight() * getHeight() / Math.max(1, contentHeight));
            int top = getY() + (int) ((getHeight() - thumb) * (scroll / maxScroll()));
            graphics.fill(track, getY(), getRight(), getBottom(), 0x80000000);
            graphics.fill(track, top, getRight(), top + thumb, 0xFF808080);
            graphics.fill(track, top, getRight() - 1, top + thumb - 1, 0xFFC0C0C0);
        }
        if (hovered >= 0) tooltips.accept(describe.apply(items.get(hovered)));
    }

    protected void paint(GuiGraphics graphics, T item, int x, int y, int size, boolean hovered) {
        if (painter != null) painter.paint(graphics, item, x, y, size, hovered);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        T item = selected();
        output.add(NarratedElementType.TITLE, item == null
                ? Component.literal(items.size() + " tiles") : describe.apply(item));
    }

    /** Keys of every item, in order; for tests and smoke checks. */
    public List<Object> keys() {
        var keys = new ArrayList<Object>(items.size());
        for (T item : items) keys.add(Objects.requireNonNull(key.apply(item)));
        return keys;
    }

    /** What the tooltip says for an item, or null when no item has that key. */
    @Nullable public Component description(Object value) {
        int index = indexOf(value);
        return index < 0 ? null : describe.apply(items.get(index));
    }

    /** The screen position of an item's tile center, or null when it is scrolled out of view. */
    @Nullable public int[] center(Object value) {
        int index = indexOf(value);
        if (index < 0) return null;
        layout();
        int x = getX() + positions[index * 2] + tile / 2, y = getY() + positions[index * 2 + 1] - (int) Math.round(scroll) + tile / 2;
        return y < getY() || y > getBottom() ? null : new int[] {x, y};
    }
}
