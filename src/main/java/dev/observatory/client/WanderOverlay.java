package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.client.WanderClient.Layer;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.View;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World marks for a wander check: heat tiles on each standing spot for the chosen layer,
 * outlines where a pick lands somewhere the mob can't walk to, or might not, and a box on the
 * block it stood in when checked. Odds are colored against an even share ({@link WanderHeat}):
 * faint near even, magenta where likelier, blue where less likely. Magenta stands out on grass,
 * and red and amber stay the reach marks' colors as in the village overlay. Geometry is rebuilt
 * only when the view or the layer changes.
 */
final class WanderOverlay {
    /** The odds scale: less likely than an even share, about even, and likelier. */
    static final int LESS_COLOR = 0x3F7FFF;
    static final int EVEN_COLOR = 0xF0F0F0;
    static final int MORE_COLOR = 0xFF3FC8;
    /** The cost ramp from a small extra cost to a large one. */
    static final int COST_LOW_COLOR = 0xFFD166;
    static final int COST_HIGH_COLOR = 0xE2483D;
    static final int UNREACHABLE_COLOR = 0xFF5446;
    static final int UNKNOWN_COLOR = 0xF4B14C;
    static final int START_COLOR = 0xFFFFFF;
    /** A cost this large or more is drawn in the darkest cost color; vanilla water and fire danger cost 8. */
    static final int COST_FULL = 16;
    private static final float[] UNREACHABLE = OverlayRenderer.rgb(UNREACHABLE_COLOR);
    private static final float[] UNKNOWN = OverlayRenderer.rgb(UNKNOWN_COLOR);
    private static final float[] START = OverlayRenderer.rgb(START_COLOR);
    private static final double TILE_RAISE = 0.06;
    private static final double TILE_INSET = 0.05;

    private record Tile(int x, double y, int z, int rgb, float strength) {}
    private record Mark(AABB box, float[] color) {}

    private static View built;
    private static Layer builtLayer;
    private static boolean builtMarks;
    private static List<Tile> tiles = List.of();
    private static List<Mark> marks = List.of();

    private WanderOverlay() {}

    /** True when a view should be drawn: a finished result, not one waiting to be replaced. */
    static boolean drawable(View view) {
        return view != null && view.status() == WanderData.Status.READY && !WanderClient.pending();
    }

    static boolean hasTiles(View view) {
        prepare(view);
        return !tiles.isEmpty();
    }

    /** Heat quads; call inside a quad batch. */
    static void drawTiles(PoseStack pose, VertexConsumer quads, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Tile tile : tiles) {
            int argb = FastColor.ARGB32.color(Math.round(alpha * 255 * tile.strength()), tile.rgb());
            OverlayRenderer.rect(pose, quads, camera, tile.x() + TILE_INSET, tile.z() + TILE_INSET, tile.x() + 1 - TILE_INSET,
                    tile.z() + 1 - TILE_INSET, tile.y(), argb);
        }
    }

    /** Reach outlines and the start box; call inside the line batch. */
    static void draw(PoseStack pose, VertexConsumer lines, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Mark mark : marks) OverlayRenderer.box(pose, lines, camera, mark.box(), mark.color(), alpha * 0.85F);
    }

    /** Forget the built geometry on disconnect or when the check is cleared. */
    static void reset() {
        built = null;
        builtLayer = null;
        tiles = List.of();
        marks = List.of();
    }

    /** The heat color for a position on the even-share scale, from -1 to 1. */
    static int oddsColor(double position) {
        double t = Math.clamp(position, -1, 1);
        return t < 0 ? FastColor.ARGB32.lerp((float) -t, EVEN_COLOR, LESS_COLOR)
                : FastColor.ARGB32.lerp((float) t, EVEN_COLOR, MORE_COLOR);
    }

    static int costColor(int cost) {
        return FastColor.ARGB32.lerp(Math.min(1F, cost / (float) COST_FULL), COST_LOW_COLOR, COST_HIGH_COLOR);
    }

    private static void prepare(View view) {
        Layer layer = WanderClient.layer();
        boolean showMarks = WanderClient.marks();
        if (view == built && layer == builtLayer && showMarks == builtMarks) return;
        built = view;
        builtLayer = layer;
        builtMarks = showMarks;
        build(view, layer, showMarks);
    }

    private static void build(View view, Layer layer, boolean showMarks) {
        var heat = new ArrayList<Tile>();
        var boxes = new ArrayList<Mark>();
        double even = WanderHeat.even(view, layer);
        for (Cell cell : view.cells()) {
            double y = cell.y() + TILE_RAISE;
            switch (layer) {
                case NEXT -> {
                    if (cell.next() > 0) heat.add(oddsTile(cell, WanderHeat.ratio(view, cell, layer, even), y));
                }
                case AREA -> {
                    if (cell.pull() > 0) heat.add(oddsTile(cell, WanderHeat.ratio(view, cell, layer, even), y));
                }
                case COST -> {
                    if (cell.cost() > 0) heat.add(new Tile(cell.x(), y, cell.z(), costColor(cell.cost()), 0.62F));
                }
                case OFF -> {}
            }
            boolean picked = switch (layer) {
                case NEXT -> cell.next() > 0;
                case AREA -> cell.pull() > 0;
                case COST, OFF -> cell.next() > 0 || cell.pull() > 0;
            };
            if (!showMarks || !picked) continue;
            if (cell.has(WanderData.CELL_UNREACHABLE)) boxes.add(new Mark(outline(cell), UNREACHABLE));
            else if (cell.has(WanderData.CELL_REACH_UNKNOWN)) boxes.add(new Mark(outline(cell), UNKNOWN));
        }
        var start = view.start();
        int sx = (int) Math.floor(start.x()), sy = (int) Math.floor(start.y()), sz = (int) Math.floor(start.z());
        boxes.add(new Mark(new AABB(sx + 0.02, sy + 0.02, sz + 0.02, sx + 0.98, sy + 0.98, sz + 0.98), START));
        tiles = List.copyOf(heat);
        marks = List.copyOf(boxes);
    }

    /** Faint near an even share, stronger the further a spot's odds are from it either way. */
    private static Tile oddsTile(Cell cell, double ratio, double y) {
        double position = WanderHeat.position(ratio);
        float strength = (float) (0.2 + 0.5 * Math.abs(position));
        return new Tile(cell.x(), y, cell.z(), oddsColor(position), strength);
    }

    /** A flat outline just above the spot's floor. */
    private static AABB outline(Cell cell) {
        return new AABB(cell.x() + 0.08, cell.y() + 0.04, cell.z() + 0.08, cell.x() + 0.92, cell.y() + 0.16, cell.z() + 0.92);
    }
}
