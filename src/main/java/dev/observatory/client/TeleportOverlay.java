package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.client.TeleportClient.Layer;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Cell;
import dev.observatory.model.TeleportData.View;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World marks for an enderman teleport check: a tile on each block where the chosen teleport lands,
 * colored against an even share like wander heat (faint near even, magenta likelier, blue less
 * likely), or red tiles where draws come down but fail. Lines outline the drawn square of a chase
 * and the block the enderman stood in. Geometry is rebuilt only when the view or the layer changes.
 */
final class TeleportOverlay {
    static final int FAILED_COLOR = 0xE2483D;
    static final int LIQUID_COLOR = 0x3FA9FF;
    static final int SQUARE_COLOR = 0xB57BFF;
    static final int START_COLOR = 0xFFFFFF;
    private static final float[] SQUARE = OverlayRenderer.rgb(SQUARE_COLOR);
    private static final float[] START = OverlayRenderer.rgb(START_COLOR);
    private static final double TILE_RAISE = 0.06;
    private static final double TILE_INSET = 0.05;

    private record Tile(int x, double y, int z, int rgb, float strength) {}
    private record Mark(AABB box, float[] color) {}

    private static View built;
    private static Layer builtLayer;
    private static List<Tile> tiles = List.of();
    private static List<Mark> marks = List.of();

    private TeleportOverlay() {}

    static boolean drawable(View view) {
        return view != null && view.status() == TeleportData.Status.READY && !TeleportClient.pending();
    }

    static boolean hasTiles(View view) {
        prepare(view);
        return !tiles.isEmpty();
    }

    static void drawTiles(PoseStack pose, VertexConsumer quads, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Tile tile : tiles) {
            int argb = FastColor.ARGB32.color(Math.round(alpha * 255 * tile.strength()), tile.rgb());
            OverlayRenderer.rect(pose, quads, camera, tile.x() + TILE_INSET, tile.z() + TILE_INSET, tile.x() + 1 - TILE_INSET,
                    tile.z() + 1 - TILE_INSET, tile.y(), argb);
        }
    }

    static void draw(PoseStack pose, VertexConsumer lines, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Mark mark : marks) OverlayRenderer.box(pose, lines, camera, mark.box(), mark.color(), alpha * 0.85F);
    }

    static void reset() {
        built = null;
        builtLayer = null;
        tiles = List.of();
        marks = List.of();
    }

    private static void prepare(View view) {
        Layer layer = TeleportClient.layer();
        if (view == built && layer == builtLayer) return;
        built = view;
        builtLayer = layer;
        build(view, layer);
    }

    private static void build(View view, Layer layer) {
        var heat = new ArrayList<Tile>();
        var boxes = new ArrayList<Mark>();
        var shown = layer == Layer.CHASE ? view.chase() : layer == Layer.OFF ? null : view.random();
        if (shown != null) {
            double even = TeleportText.even(shown);
            for (Cell cell : shown.cells()) {
                double y = cell.y() + TILE_RAISE;
                if (layer == Layer.FAILED) {
                    if (cell.failed() <= 0) continue;
                    int rgb = cell.has(TeleportData.CELL_FAILED_BLOCKED) ? FAILED_COLOR : LIQUID_COLOR;
                    heat.add(new Tile(cell.x(), y, cell.z(), rgb, 0.25F + 0.45F * cell.failed() / TeleportData.ODDS_SCALE));
                } else if (cell.landed() > 0) {
                    double ratio = even > 0 ? shown.landed(cell) / even : 0;
                    double position = WanderHeat.position(ratio);
                    heat.add(new Tile(cell.x(), y, cell.z(), WanderOverlay.oddsColor(position),
                            (float) (0.2 + 0.5 * Math.abs(position))));
                }
            }
            if (layer == Layer.CHASE) {
                var centre = shown.centre();
                double low = centre.y() + shown.firstOffset(), high = low + shown.offsets();
                boxes.add(new Mark(new AABB(centre.x() - shown.half(), low, centre.z() - shown.half(),
                        centre.x() + shown.half(), high, centre.z() + shown.half()), SQUARE));
            }
        }
        var start = view.start();
        int sx = (int) Math.floor(start.x()), sy = (int) Math.floor(start.y()), sz = (int) Math.floor(start.z());
        boxes.add(new Mark(new AABB(sx + 0.02, sy + 0.02, sz + 0.02, sx + 0.98, sy + 0.98, sz + 0.98), START));
        tiles = List.copyOf(heat);
        marks = List.copyOf(boxes);
    }
}
