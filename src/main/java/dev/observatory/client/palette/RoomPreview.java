package dev.observatory.client.palette;

import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.RoomPlan.Required;
import dev.observatory.palette.RoomPlan.Size;
import dev.observatory.palette.RoomPlan.Surface;
import dev.observatory.palette.RoomPlan.SurfacePlan;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.WallPattern;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * A room plan laid flat: the ceiling from below, one wall from the front with the required blocks
 * standing along its foot, and the floor from above, each drawn to the room's size. A sketch of
 * how the surfaces sit together, not a build plan: doors, windows and furniture are the player's.
 */
public final class RoomPreview extends AbstractWidget {
    private static final int LABEL = 10;
    private static final int GAP = 8;
    private static final int MAX_CELL = 16;

    private record Content(RoomPlan.Result plan, Size size, List<Required> required, Style style, long seed, double fade) {}

    /** One drawn surface: where it is and which block each cell holds. */
    private record Panel(Surface surface, int left, int top, int columns, int rows, String[] blocks, int[] colors) {}

    private final Font font;
    private final Function<String, Component> describe;
    private Consumer<String> onClick = block -> {};
    private Consumer<Component> tooltips = text -> {};
    private Content content;
    private List<Panel> panels = List.of();
    private int cell;

    public RoomPreview(Font font, int x, int y, int width, int height, Function<String, Component> describe) {
        super(x, y, width, height, Component.translatable("observatory_debug.palette.room.preview"));
        this.font = font;
        this.describe = describe;
    }

    public RoomPreview onClick(Consumer<String> value) { onClick = value; return this; }
    public RoomPreview tooltips(Consumer<Component> value) { tooltips = value; return this; }

    public void setContent(RoomPlan.Result plan, Size size, List<Required> required, Style style, long seed, double fade) {
        var next = new Content(plan, size, List.copyOf(required), style, seed, fade);
        if (next.equals(content)) return;
        content = next;
        layout();
    }

    /** The cell size in pixels, for tests; 0 when the preview has no room to draw. */
    public int cell() { return cell; }

    private void layout() {
        var built = new ArrayList<Panel>();
        Size size = content.size();
        if (content.plan().surfaces().isEmpty()) {
            panels = List.of();
            return;
        }
        // Ceiling and floor are width by length; the wall shown is the one along the width.
        int columns = size.width();
        int tallest = Math.max(size.length(), size.height());
        cell = Math.min(MAX_CELL, Math.min((getWidth() - 2 * GAP) / (3 * columns), (getHeight() - LABEL) / tallest));
        if (cell < 2) {
            panels = List.of();
            return;
        }
        int total = 3 * columns * cell + 2 * GAP;
        int x = getX() + (getWidth() - total) / 2;
        for (Surface surface : List.of(Surface.CEILING, Surface.WALLS, Surface.FLOOR)) {
            int rows = surface == Surface.WALLS ? size.height() : size.length();
            int top = getY() + LABEL + (getHeight() - LABEL - rows * cell) / 2;
            built.add(panel(surface, x, top, columns, rows));
            x += columns * cell + GAP;
        }
        panels = List.copyOf(built);
    }

    private Panel panel(Surface surface, int left, int top, int columns, int rows) {
        SurfacePlan plan = content.plan().surface(surface);
        String[] blocks = new String[columns * rows];
        int[] colors = new int[columns * rows];
        if (!plan.blocks().isEmpty()) {
            int[] cells = WallPattern.layout(plan.shares(), columns, rows, content.style(), content.seed() + surface.ordinal(),
                    content.fade());
            for (int i = 0; i < cells.length; i++) {
                Match match = plan.blocks().get(cells[i]);
                blocks[i] = match.swatch().block();
                colors[i] = match.shownColor();
            }
        }
        if (surface == Surface.WALLS) {
            // The required blocks stand along the foot of the wall, as many as fit.
            int column = 0;
            for (Required required : content.required()) {
                for (int i = 0; i < required.count() && column < columns; i++, column++) {
                    blocks[(rows - 1) * columns + column] = required.swatch().block();
                    colors[(rows - 1) * columns + column] = required.swatch().color(surface.face());
                }
            }
        }
        return new Panel(surface, left, top, columns, rows, blocks, colors);
    }

    @Nullable private String blockAt(double mouseX, double mouseY) {
        for (Panel panel : panels) {
            if (mouseX < panel.left() || mouseY < panel.top()) continue;
            int column = (int) ((mouseX - panel.left()) / cell), row = (int) ((mouseY - panel.top()) / cell);
            if (column < panel.columns() && row < panel.rows()) return panel.blocks()[row * panel.columns() + column];
        }
        return null;
    }

    @Override public void onClick(double mouseX, double mouseY) {
        String block = blockAt(mouseX, mouseY);
        if (block != null) onClick.accept(block);
    }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (content == null) return;
        if (panels.isEmpty()) {
            graphics.drawCenteredString(font, Component.translatable("observatory_debug.palette.room.preview.none"),
                    getX() + getWidth() / 2, getY() + getHeight() / 2 - 4, 0xFFA0A0A0);
            return;
        }
        for (Panel panel : panels) {
            Component label = Component.translatable("observatory_debug.palette.room.surface."
                    + panel.surface().name().toLowerCase(java.util.Locale.ROOT));
            graphics.drawString(font, label, panel.left(), panel.top() - LABEL, 0xFFA0A0A0);
            graphics.fill(panel.left() - 1, panel.top() - 1, panel.left() + panel.columns() * cell + 1,
                    panel.top() + panel.rows() * cell + 1, 0xFF000000);
        }
        try (var batch = new BlockTiles.Batch(graphics)) {
            for (Panel panel : panels) {
                for (int row = 0; row < panel.rows(); row++) {
                    for (int column = 0; column < panel.columns(); column++) {
                        String block = panel.blocks()[row * panel.columns() + column];
                        if (block == null) continue;
                        batch.add(block, panel.surface().face(), panel.colors()[row * panel.columns() + column],
                                panel.left() + column * cell, panel.top() + row * cell, cell, null);
                    }
                }
            }
        }
        if (isMouseOver(mouseX, mouseY)) {
            String hovered = blockAt(mouseX, mouseY);
            if (hovered != null) tooltips.accept(describe.apply(hovered));
        }
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, Component.literal(Objects.toString(getMessage().getString())));
    }
}
