package dev.observatory.client.palette.site;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.BlockTiles;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.site.Paint;
import dev.observatory.palette.site.Plane;
import dev.observatory.palette.site.Role;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteCapture;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * The layer editor: one slice of the open site, seen from its plane's normal, showing what the plan
 * puts in each cell. Clicking or dragging paints with the current brush. Reads the session each
 * frame, so it never needs rebuilding while painting.
 */
public final class SiteLayerGrid extends AbstractWidget {
    private static final int TEXT_HEIGHT = 11;
    private int lastPainted = -1;

    public SiteLayerGrid(int x, int y, int width, int height) {
        super(x, y, width, height, Component.literal("Site layer"));
    }

    /** One slice's geometry: which axis is across, which is up, and the cell size. */
    private record Slice(SitePlan plan, SiteBox box, SiteBox.Axis normal, int across, int up, int layer, int cell, int left, int top) {
        int x(int u, int v) {
            return switch (normal) {
                case Y -> box.minX() + u;
                case X -> box.minX() + layer;
                case Z -> box.minX() + u;
            };
        }

        int y(int u, int v) {
            return switch (normal) {
                case Y -> box.minY() + layer;
                default -> box.minY() + v;
            };
        }

        int z(int u, int v) {
            return switch (normal) {
                case Y -> box.minZ() + v;
                case X -> box.minZ() + u;
                case Z -> box.minZ() + layer;
            };
        }

        /** Screen row of {@code v}: walls show up as up; floors show north at the top. */
        int row(int v) { return normal == SiteBox.Axis.Y ? v : up - 1 - v; }
    }

    private @Nullable Slice slice() {
        SitePlan plan = SiteSession.plan();
        if (plan == null) return null;
        SiteBox box = plan.box();
        SiteBox.Axis normal = SiteTools.normal(plan);
        int depth = box.size(normal);
        if (SiteTools.layer() >= depth) SiteTools.setLayer(depth - 1);
        int across = normal == SiteBox.Axis.X ? box.sizeZ() : box.sizeX();
        int up = normal == SiteBox.Axis.Y ? box.sizeZ() : box.sizeY();
        int area = height - TEXT_HEIGHT;
        int cell = Math.max(1, Math.min(16, Math.min(width / across, area / up)));
        int left = getX() + (width - cell * across) / 2;
        int top = getY() + (area - cell * up) / 2;
        return new Slice(plan, box, normal, across, up, SiteTools.layer(), cell, left, top);
    }

    /** The cell index under the mouse, or -1. */
    private int cellAt(Slice slice, double mouseX, double mouseY) {
        int u = (int) Math.floor((mouseX - slice.left()) / slice.cell());
        int row = (int) Math.floor((mouseY - slice.top()) / slice.cell());
        if (u < 0 || row < 0 || u >= slice.across() || row >= slice.up()) return -1;
        int v = slice.normal() == SiteBox.Axis.Y ? row : slice.up() - 1 - row;
        return slice.box().index(slice.x(u, v), slice.y(u, v), slice.z(u, v));
    }

    @Override public void onClick(double mouseX, double mouseY) {
        lastPainted = -1;
        paintAt(mouseX, mouseY);
    }

    @Override protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) { paintAt(mouseX, mouseY); }

    @Override public void onRelease(double mouseX, double mouseY) { lastPainted = -1; }

    private void paintAt(double mouseX, double mouseY) {
        Slice slice = slice();
        if (slice == null) return;
        int index = cellAt(slice, mouseX, mouseY);
        if (index < 0 || index == lastPainted) return;
        lastPainted = index;
        SiteBox box = slice.box();
        SiteTools.paintCell(box.x(index), box.y(index), box.z(index));
    }

    @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(getX(), getY(), getX() + width, getY() + height - TEXT_HEIGHT, PanelStyle.INSET_FILL);
        Slice slice = slice();
        var font = Minecraft.getInstance().font;
        if (slice == null) {
            graphics.drawString(font, "No site open", getX() + 4, getY() + 4, PanelStyle.MUTED);
            return;
        }
        SiteLayout layout = SiteSession.layout();
        SiteCapture capture = layout == null ? null : layout.capture();
        int cell = slice.cell();
        boolean textures = cell >= 4;
        // Planned or standing blocks first, batched; then markers over them.
        try (var batch = new BlockTiles.Batch(graphics)) {
            for (int u = 0; u < slice.across(); u++) {
                for (int v = 0; v < slice.up(); v++) {
                    int index = slice.box().index(slice.x(u, v), slice.y(u, v), slice.z(u, v));
                    int sx = slice.left() + u * cell, sy = slice.top() + slice.row(v) * cell;
                    String block = null;
                    int rgb = 0x303030;
                    if (layout != null) {
                        Entry planned = layout.block(index);
                        if (planned != null) {
                            block = planned.block();
                            rgb = planned.rgb();
                        } else if (capture != null && capture.loaded(index) && !capture.air(index)) {
                            block = capture.block(index);
                            rgb = 0x606060;
                        }
                    }
                    if (block == null) continue;
                    if (textures) batch.add(block, face(slice.normal()), rgb, sx, sy, cell, null);
                    else graphics.fill(sx, sy, sx + cell, sy + cell, 0xFF000000 | rgb);
                }
            }
        }
        int hovered = isHovered() ? cellAt(slice, mouseX, mouseY) : -1;
        String hoverText = null;
        for (int u = 0; u < slice.across(); u++) {
            for (int v = 0; v < slice.up(); v++) {
                int wx = slice.x(u, v), wy = slice.y(u, v), wz = slice.z(u, v);
                int index = slice.box().index(wx, wy, wz);
                int sx = slice.left() + u * cell, sy = slice.top() + slice.row(v) * cell;
                SiteLayout.Action action = layout == null ? SiteLayout.Action.UNKNOWN : layout.action(index);
                if (action == SiteLayout.Action.UNKNOWN) graphics.fill(sx, sy, sx + cell, sy + cell, 0x90402020);
                else if (action == SiteLayout.Action.LEAVE && layout.block(index) == null && capture != null && !capture.air(index)) {
                    graphics.fill(sx, sy, sx + cell, sy + cell, 0x90000000);
                }
                if (action == SiteLayout.Action.KEEP && cell >= 3) outline(graphics, sx, sy, cell, 0xFFFFCE74);
                Paint paint = slice.plan().paintAt(wx, wy, wz);
                if (paint != null && cell >= 4) {
                    int mark = Math.max(2, cell / 4);
                    graphics.fill(sx, sy, sx + mark, sy + mark, 0xFF000000 | paintColor(paint));
                }
                if (index == hovered) {
                    outline(graphics, sx, sy, cell, 0xFFFFFFFF);
                    hoverText = describe(layout, capture, index, paint, wx, wy, wz);
                }
            }
        }
        int textY = getY() + height - TEXT_HEIGHT + 2;
        String text = hoverText != null ? hoverText
                : "Layer " + (slice.layer() + 1) + " of " + slice.box().size(slice.normal()) + " · " + axisName(slice.normal(), slice)
                        + " · click or drag to paint";
        graphics.drawString(font, font.plainSubstrByWidth(text, width), getX(), textY, hoverText != null ? PanelStyle.WHITE : PanelStyle.MUTED);
    }

    private static Face face(SiteBox.Axis normal) { return normal == SiteBox.Axis.Y ? Face.TOP : Face.SIDES; }

    private static String axisName(SiteBox.Axis normal, Slice slice) {
        return switch (normal) {
            case Y -> "y " + slice.y(0, 0) + ", north at the top";
            case X -> "x " + slice.x(0, 0) + ", south to the right";
            case Z -> "z " + slice.z(0, 0) + ", east to the right";
        };
    }

    private static String describe(@Nullable SiteLayout layout, @Nullable SiteCapture capture, int index, @Nullable Paint paint,
            int x, int y, int z) {
        var text = new StringBuilder(x + " " + y + " " + z + " · ");
        if (layout == null) return text.append("not read").toString();
        Entry planned = layout.block(index);
        Role role = layout.role(index);
        switch (layout.action(index)) {
            case PLACE -> text.append(role == null ? "" : role.label() + " ").append(BlockColorCatalog.name(planned.block()))
                    .append(layout.differs(index) ? "" : " (already there)");
            case KEEP -> text.append("kept ").append(capture == null ? "" : BlockColorCatalog.name(capture.block(index)));
            case LEAVE -> text.append(capture == null || capture.air(index) ? "air, left" : "left as " + BlockColorCatalog.name(capture.block(index)));
            case UNKNOWN -> text.append("not loaded when read");
            case NO_MATERIAL -> text.append(role == null ? "" : role.label() + " ").append("has no material");
        }
        if (paint != null) text.append(" · painted ").append(paintName(paint));
        return text.toString();
    }

    static String paintName(Paint paint) {
        return switch (paint.kind()) {
            case KEEP -> "keep";
            case LEAVE -> "leave";
            case STYLE -> paint.role() == null ? "auto" : paint.role().label();
            case BLOCK -> BlockColorCatalog.name(paint.block().block());
        };
    }

    /** The marker color a paint shows in the corner of its cell. */
    public static int paintColor(Paint paint) {
        return switch (paint.kind()) {
            case KEEP -> 0xFFCE74;
            case LEAVE -> 0x8A9099;
            case BLOCK -> paint.block().rgb();
            case STYLE -> paint.role() == null ? 0xFFFFFF : switch (paint.role()) {
                case BASE -> 0x69DDC8;
                case PATTERN -> 0x6FA8FF;
                case TRIM -> 0xC58CFF;
                case ACCENT -> 0xFF8A5C;
                case DETAIL -> 0xFF6BC8;
            };
        };
    }

    private static void outline(GuiGraphics graphics, int x, int y, int size, int color) {
        graphics.fill(x, y, x + size, y + 1, color);
        graphics.fill(x, y + size - 1, x + size, y + size, color);
        graphics.fill(x, y, x + 1, y + size, color);
        graphics.fill(x + size - 1, y, x + size, y + size, color);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }
}
