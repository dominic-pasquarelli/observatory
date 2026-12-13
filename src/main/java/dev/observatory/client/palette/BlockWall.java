package dev.observatory.client.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.WallPattern;
import dev.observatory.palette.WallPattern.Style;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * A preview wall: blocks laid out by a {@link WallPattern} and drawn edge to edge with their
 * textures. Also serves as a one-row texture strip. Hovering a block names it; clicking reports it.
 */
public final class BlockWall extends AbstractWidget {
    /**
     * @param tintScale see {@link BlockTiles#draw}; null for the default tint
     */
    public record Entry(String block, int rgb, @Nullable float[] tintScale) {
        public Entry(String block, int rgb) { this(block, rgb, null); }
    }

    private record Content(List<Entry> entries, List<Integer> weights, Style style, long seed, Face face, double fade,
            boolean upward) {}

    private final int preferredCell;
    private final Function<Entry, Component> describe;
    private Consumer<Entry> onClick = entry -> {};
    private Consumer<Component> tooltips = text -> {};
    private Content content;
    private int[] cells;
    private int columns, rows, cell, left, top, laidOutWidth, laidOutHeight;

    /** @param preferredCell the cell size to aim for; a one-row strip uses its height instead */
    public BlockWall(int x, int y, int width, int height, int preferredCell, Function<Entry, Component> describe) {
        super(x, y, width, height, Component.empty());
        this.preferredCell = preferredCell;
        this.describe = describe;
    }

    public BlockWall onClick(Consumer<Entry> value) { onClick = value; return this; }
    public BlockWall tooltips(Consumer<Component> value) { tooltips = value; return this; }

    /** Sets what to show; the layout is recomputed only when something changed. */
    public void setContent(List<Entry> entries, List<Integer> weights, Style style, long seed, Face face) {
        setContent(entries, weights, style, seed, face, 0.5, false);
    }

    /**
     * @param fade how far the shades of a {@link Style#FADE} wall mix; see {@link WallPattern#layout}
     * @param upward true to run bands from the first entry at the bottom to the last at the top,
     *     the way a gradient is usually built on a wall, instead of left to right
     */
    public void setContent(List<Entry> entries, List<Integer> weights, Style style, long seed, Face face, double fade,
            boolean upward) {
        if (entries.size() != weights.size()) throw new IllegalArgumentException("One weight per entry");
        var next = new Content(List.copyOf(entries), List.copyOf(weights), style, seed, face, fade, upward);
        if (next.equals(content)) return;
        boolean sameLayout = content != null && content.weights.equals(next.weights) && content.style == next.style
                && content.seed == next.seed && content.fade == next.fade && content.upward == next.upward;
        content = next;
        if (!sameLayout) cells = null;
    }

    public boolean isEmpty() { return content == null || content.entries.isEmpty() || content.weights.stream().allMatch(w -> w == 0); }

    public int columns() { layout(); return columns; }
    public int rows() { layout(); return rows; }

    private void layout() {
        if (isEmpty()) {
            cells = new int[0];
            columns = rows = 0;
            return;
        }
        if (cells != null && laidOutWidth == getWidth() && laidOutHeight == getHeight()) return;
        laidOutWidth = getWidth();
        laidOutHeight = getHeight();
        int count = content.entries.size();
        boolean strip = getHeight() < preferredCell * 2;
        cell = strip ? getHeight() : preferredCell;
        columns = Math.max(1, Math.min(WallPattern.MAX_SIZE, getWidth() / cell));
        rows = strip ? 1 : Math.max(1, Math.min(WallPattern.MAX_SIZE, getHeight() / cell));
        boolean banded = content.style == Style.BANDS || content.style == Style.BLEND;
        boolean upward = content.upward && banded && !strip;
        if (upward && rows < count) {
            // Every entry needs at least one row: shrink the cells.
            rows = Math.min(WallPattern.MAX_SIZE, count);
            cell = Math.max(2, getHeight() / rows);
            columns = Math.max(1, Math.min(WallPattern.MAX_SIZE, getWidth() / cell));
        } else if (!upward && banded && columns < count) {
            // Every entry needs at least one column: shrink the cells.
            columns = Math.min(WallPattern.MAX_SIZE, count);
            cell = Math.max(2, getWidth() / columns);
            if (!strip) rows = Math.max(1, Math.min(WallPattern.MAX_SIZE, getHeight() / cell));
        } else if (!upward && banded && content.style == Style.BANDS && content.weights.stream().distinct().count() == 1) {
            // Equal bands look tidier when each is the same number of columns wide.
            columns = columns / count * count;
        }
        if (strip) cell = Math.min(cell, getWidth() / columns);
        left = getX() + (getWidth() - columns * cell) / 2;
        top = getY() + (getHeight() - rows * cell) / 2;
        if (!upward) {
            cells = WallPattern.layout(content.weights, columns, rows, content.style, content.seed, content.fade);
            return;
        }
        // Lay the bands out along the height, then stand them up with the first entry at the bottom.
        int[] flat = WallPattern.layout(content.weights, rows, columns, content.style, content.seed, content.fade);
        cells = new int[columns * rows];
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) cells[row * columns + column] = flat[column * rows + rows - 1 - row];
        }
    }

    @Nullable private Entry entryAt(double mouseX, double mouseY) {
        layout();
        if (cells.length == 0 || mouseX < left || mouseY < top) return null;
        int column = (int) ((mouseX - left) / cell), row = (int) ((mouseY - top) / cell);
        if (column >= columns || row >= rows) return null;
        return content.entries.get(cells[row * columns + column]);
    }

    @Override public void onClick(double mouseX, double mouseY) {
        Entry entry = entryAt(mouseX, mouseY);
        if (entry != null) onClick.accept(entry);
    }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        layout();
        if (cells.length == 0) return;
        graphics.fill(left - 1, top - 1, left + columns * cell + 1, top + rows * cell + 1, 0xFF000000);
        try (var batch = new BlockTiles.Batch(graphics)) {
            for (int row = 0; row < rows; row++) {
                for (int column = 0; column < columns; column++) {
                    Entry entry = content.entries.get(cells[row * columns + column]);
                    batch.add(entry.block(), content.face, entry.rgb(), left + column * cell, top + row * cell, cell, entry.tintScale());
                }
            }
        }
        if (isMouseOver(mouseX, mouseY)) {
            Entry hovered = entryAt(mouseX, mouseY);
            if (hovered != null) tooltips.accept(describe.apply(hovered));
        }
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        if (isEmpty()) return;
        output.add(NarratedElementType.TITLE, Component.literal(content.entries.size() + " blocks, " + Objects.toString(content.style)));
    }
}
