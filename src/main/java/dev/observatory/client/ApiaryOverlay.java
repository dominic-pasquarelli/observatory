package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.bees.BeeRules;
import dev.observatory.client.ApiaryClient.Layer;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Column;
import dev.observatory.model.ApiaryData.Hive;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World marks for a bee check: a ground map of reachable airspace and modelled time spent,
 * boxes on flowers and hazards, pins where modelled bees were lost, a few modelled flights, and
 * the vanilla wander and forget distances around the picked hive. Geometry is rebuilt only when
 * the view or the chosen layers change, not every frame.
 */
final class ApiaryOverlay {
    static final int REACH_COLOR = 0x4FC3A1;
    static final int UNKNOWN_COLOR = 0xF4B14C;
    static final int HEAT_LOW_COLOR = OverlayRenderer.VISITS_LOW_COLOR;
    static final int HEAT_HIGH_COLOR = OverlayRenderer.VISITS_HIGH_COLOR;
    static final int FLOWER_COLOR = 0xFF9AD5;
    static final int WITHER_COLOR = 0xC04CFD;
    static final int CACTUS_COLOR = 0x9BE15D;
    static final int FIRE_COLOR = 0xFF8C2A;
    static final int LAVA_COLOR = 0xFF4D2E;
    static final int POWDER_SNOW_COLOR = 0xCFE8FF;
    static final int LOST_COLOR = 0xFF5446;
    static final int ROUTE_FAILED_COLOR = 0xFFCE74;
    static final int LEFT_COLOR = 0xB7C3D0;
    static final int DEATH_COLOR = 0xFF2E5B;
    static final int TRAIL_COLOR = 0xFFC83D;
    /** Past this distance a wandering bee aims back towards its hive. */
    static final int WANDER_RING_COLOR = 0xF2F2F2;
    /** Past this distance a bee forgets its hive. */
    static final int FORGET_RING_COLOR = 0xFF7A5C;
    static final int HIVE_COLOR = OverlayRenderer.ENCLOSURE_BORDER_COLOR;
    static final int BLOCKED_COLOR = 0xFF5446;
    private static final float[] HIVE = OverlayRenderer.rgb(HIVE_COLOR);
    private static final float[] OTHER_HIVE = {0.92F, 0.92F, 0.92F};
    private static final float[] BLOCKED = OverlayRenderer.rgb(BLOCKED_COLOR);
    private static final float[] FIRE = OverlayRenderer.rgb(FIRE_COLOR);
    private static final float[] HOMELESS = OverlayRenderer.rgb(ROUTE_FAILED_COLOR);
    private static final float[] TRAIL = OverlayRenderer.rgb(TRAIL_COLOR);
    private static final float[] WANDER_RING = OverlayRenderer.rgb(WANDER_RING_COLOR);
    private static final float[] FORGET_RING = OverlayRenderer.rgb(FORGET_RING_COLOR);
    private static final double MAP_RAISE = 0.03;
    private static final double PIN_HEIGHT = 1.6;

    private record Tile(int x, double y, int z, int rgb, int opacity) {}
    private record Segment(Point from, Point to, float[] color, float strength) {}
    private record Mark(AABB box, float[] color, float strength) {}

    private static View built;
    private static int builtLayers = -1;
    private static List<Tile> tiles = List.of();
    private static List<Segment> segments = List.of();
    private static List<Mark> marks = List.of();

    private ApiaryOverlay() {}

    /** True when a view should be drawn: a finished result, not one waiting to be replaced. */
    static boolean drawable(View view) {
        return view != null && view.status() == ApiaryData.Status.READY && !ApiaryClient.pending();
    }

    /** Ground map quads; call inside a quad batch. */
    static void drawMap(PoseStack pose, VertexConsumer quads, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Tile tile : tiles) {
            int argb = FastColor.ARGB32.color(Math.round(alpha * tile.opacity()), tile.rgb());
            OverlayRenderer.quad(pose, quads, camera, tile.x(), tile.y(), tile.z(), 1.0, 0.033, argb);
        }
    }

    static boolean hasMap(View view) {
        prepare(view);
        return !tiles.isEmpty();
    }

    /** Boxes, pins, trails and rings; call inside the line batch. */
    static void draw(PoseStack pose, VertexConsumer lines, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Segment segment : segments) {
            OverlayRenderer.line(pose, lines, camera, segment.from(), segment.to(), segment.color(), alpha * segment.strength());
        }
        for (Mark mark : marks) OverlayRenderer.box(pose, lines, camera, mark.box(), mark.color(), alpha * mark.strength());
        if (ApiaryClient.shown(Layer.RINGS)) {
            Point center = view.anchor();
            OverlayRenderer.drawRange(pose, lines, camera, center, BeeRules.WANDER_HOME_DISTANCE, WANDER_RING, alpha * 0.8F);
            OverlayRenderer.drawRange(pose, lines, camera, center, BeeRules.FORGET_HIVE_DISTANCE, FORGET_RING, alpha);
        }
    }

    /** Forget the built geometry on disconnect or when the check is cleared. */
    static void reset() {
        built = null;
        builtLayers = -1;
        tiles = List.of();
        segments = List.of();
        marks = List.of();
    }

    /** The color a marker kind is drawn in, for the panel legend. */
    static int color(MarkerKind kind) {
        return switch (kind) {
            case FLOWER -> FLOWER_COLOR;
            case WITHER_ROSE -> WITHER_COLOR;
            case CACTUS -> CACTUS_COLOR;
            case FIRE -> FIRE_COLOR;
            case LAVA -> LAVA_COLOR;
            case POWDER_SNOW -> POWDER_SNOW_COLOR;
            case LOST -> LOST_COLOR;
            case ROUTE_FAILED -> ROUTE_FAILED_COLOR;
            case LEFT_AREA -> LEFT_COLOR;
            case DEATH -> DEATH_COLOR;
        };
    }

    private static void prepare(View view) {
        int layers = 0;
        for (Layer layer : Layer.values()) if (ApiaryClient.shown(layer)) layers |= 1 << layer.ordinal();
        if (view == built && layers == builtLayers) return;
        built = view;
        builtLayers = layers;
        build(view);
    }

    private static void build(View view) {
        var map = new ArrayList<Tile>();
        var lines = new ArrayList<Segment>();
        var boxes = new ArrayList<Mark>();
        boolean reach = ApiaryClient.shown(Layer.REACH), heat = ApiaryClient.shown(Layer.HEAT);
        for (Column column : view.columns()) {
            Tile tile = tile(column, reach, heat);
            if (tile != null) map.add(tile);
        }
        for (Hive hive : view.hives()) hive(hive, boxes);
        for (ApiaryData.Bee bee : view.bees()) {
            if (bee.hive() >= 0 || bee.has(ApiaryData.BEE_UNSUPPORTED)) continue;
            // A loaded bee with no hive in the area: it will look for one within 20 blocks.
            Point at = bee.position();
            boxes.add(new Mark(AABB.ofSize(new Vec3(at.x(), at.y() + 0.3, at.z()), 0.8, 0.8, 0.8), HOMELESS, 1F));
        }
        for (Marker marker : view.markers()) marker(marker, lines, boxes);
        if (ApiaryClient.shown(Layer.TRAILS)) {
            for (List<BlockPoint> trail : view.trails()) {
                for (int i = 1; i < trail.size(); i++) {
                    lines.add(new Segment(center(trail.get(i - 1)), center(trail.get(i)), TRAIL, 0.75F));
                }
            }
        }
        tiles = List.copyOf(map);
        segments = List.copyOf(lines);
        marks = List.copyOf(boxes);
    }

    private static Tile tile(Column column, boolean reach, boolean heat) {
        double y = column.y() + MAP_RAISE;
        if (column.reachable()) {
            if (heat && column.heat() > 0) {
                float intensity = column.heat() / 15F;
                int rgb = FastColor.ARGB32.lerp(intensity, HEAT_LOW_COLOR, HEAT_HIGH_COLOR);
                return new Tile(column.x(), y, column.z(), rgb & 0xFFFFFF, 96 + 6 * column.heat());
            }
            return reach ? new Tile(column.x(), y, column.z(), REACH_COLOR, 58) : null;
        }
        return reach && column.unknown() ? new Tile(column.x(), y, column.z(), UNKNOWN_COLOR, 84) : null;
    }

    private static void hive(Hive hive, List<Mark> out) {
        float[] color = hive.has(ApiaryData.HIVE_FRONT_BLOCKED) ? BLOCKED
                : hive.has(ApiaryData.HIVE_FIRE_NEARBY) ? FIRE
                : hive.has(ApiaryData.HIVE_CLICKED) ? HIVE : OTHER_HIVE;
        out.add(new Mark(new AABB(hive.x() - 0.03, hive.y() - 0.03, hive.z() - 0.03,
                hive.x() + 1.03, hive.y() + 1.03, hive.z() + 1.03), color, 1F));
        if (hive.has(ApiaryData.HIVE_FRONT_BLOCKED) && hive.facing() >= 0 && hive.facing() < 4) {
            Direction face = Direction.from2DDataValue(hive.facing());
            int x = hive.x() + face.getStepX(), z = hive.z() + face.getStepZ();
            out.add(new Mark(new AABB(x + 0.08, hive.y() + 0.08, z + 0.08, x + 0.92, hive.y() + 0.92, z + 0.92), BLOCKED, 1F));
        }
    }

    private static void marker(Marker marker, List<Segment> lines, List<Mark> boxes) {
        MarkerKind kind = marker.kind();
        Layer layer = switch (kind) {
            case FLOWER -> Layer.FLOWERS;
            case WITHER_ROSE, CACTUS, FIRE, LAVA, POWDER_SNOW -> Layer.HAZARDS;
            case LOST, ROUTE_FAILED, LEFT_AREA, DEATH -> Layer.LOSSES;
        };
        if (!ApiaryClient.shown(layer)) return;
        float[] color = OverlayRenderer.rgb(color(kind));
        int x = marker.x(), y = marker.y(), z = marker.z();
        switch (kind) {
            // A flower bees fed on in the model is drawn brighter than one they never chose.
            case FLOWER -> boxes.add(new Mark(new AABB(x + 0.25, y + 0.04, z + 0.25, x + 0.75, y + 0.62, z + 0.75),
                    color, marker.count() > 0 ? 1F : 0.5F));
            case WITHER_ROSE, CACTUS, FIRE, LAVA, POWDER_SNOW -> boxes.add(new Mark(
                    new AABB(x + 0.06, y + 0.02, z + 0.06, x + 0.94, y + 0.94, z + 0.94), color, 1F));
            case DEATH -> {
                double mid = y + 0.5;
                lines.add(new Segment(new Point(x + 0.1, mid, z + 0.1), new Point(x + 0.9, mid, z + 0.9), color, 1F));
                lines.add(new Segment(new Point(x + 0.9, mid, z + 0.1), new Point(x + 0.1, mid, z + 0.9), color, 1F));
                boxes.add(new Mark(new AABB(x + 0.2, y + 0.2, z + 0.2, x + 0.8, y + 0.8, z + 0.8), color, 1F));
            }
            case LOST, ROUTE_FAILED, LEFT_AREA -> {
                // A pin: easy to spot from a distance, and its head sits above the cell where it happened.
                var foot = new Point(x + 0.5, y + 0.1, z + 0.5);
                var head = new Point(x + 0.5, y + PIN_HEIGHT, z + 0.5);
                lines.add(new Segment(foot, head, color, 0.85F));
                boxes.add(new Mark(AABB.ofSize(new Vec3(head.x(), head.y() + 0.15, head.z()), 0.3, 0.3, 0.3), color, 1F));
            }
        }
    }

    private static Point center(BlockPoint point) {
        return new Point(point.x() + 0.5, point.y() + 0.5, point.z() + 0.5);
    }
}
