package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EnclosureCell;
import dev.observatory.model.InspectionData.EnclosureCheck;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WeakSpot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World lines for a picked pen: each edge colored by what stops the walk there, and for a species
 * that can walk out, its shortest way out with the notable steps boxed. Geometry is rebuilt only
 * when the view changes, not every frame.
 */
final class EnclosureOverlay {
    /** Edges that hold only because the AI won't choose to cross them: rails, hazards and drops. */
    static final int AI_EDGE_COLOR = 0xFF9F43;
    static final int ESCAPE_COLOR = 0xFF5446;
    private static final int UNKNOWN_EDGE_COLOR = 0xB7C3D0;
    private static final float[] PHYSICAL = OverlayRenderer.rgb(OverlayRenderer.ENCLOSURE_BORDER_COLOR);
    private static final float[] AI_ONLY = OverlayRenderer.rgb(AI_EDGE_COLOR);
    private static final float[] ESCAPE = OverlayRenderer.rgb(ESCAPE_COLOR);
    private static final float[] UNKNOWN = OverlayRenderer.rgb(UNKNOWN_EDGE_COLOR);
    private static final double FLOOR = 0.045;
    /** A second, raised line marks an AI-only edge, like a fence that isn't there. */
    private static final double AI_RAISE = 0.55;
    private static final double ROUTE_RAISE = 0.2;

    private record Segment(Point from, Point to, float[] color, float strength) {}
    private record Marker(AABB box, float[] color) {}

    private static EnclosureView built;
    private static List<Segment> segments = List.of();
    private static List<Marker> markers = List.of();

    private EnclosureOverlay() {}

    static void draw(PoseStack pose, VertexConsumer lines, Vec3 camera, EnclosureView view, float alpha) {
        if (view != built) {
            if (!Objects.equals(view, built)) build(view);
            built = view;
        }
        for (Segment segment : segments) {
            OverlayRenderer.line(pose, lines, camera, segment.from(), segment.to(), segment.color(), alpha * segment.strength());
        }
        for (Marker marker : markers) OverlayRenderer.box(pose, lines, camera, marker.box(), marker.color(), alpha);
    }

    /** Forget the built geometry on disconnect. */
    static void reset() {
        built = null;
        segments = List.of();
        markers = List.of();
    }

    private static void build(EnclosureView view) {
        var lines = new ArrayList<Segment>();
        var boxes = new ArrayList<Marker>();
        if (view.status().enclosed()) {
            if (view.edges().isEmpty()) outline(view.cells(), lines);
            else for (EnclosureEdge edge : view.edges()) edge(edge, lines);
        }
        for (EnclosureCheck check : view.checks()) escape(check, lines, boxes);
        segments = List.copyOf(lines);
        markers = List.copyOf(boxes);
    }

    private static void edge(EnclosureEdge edge, List<Segment> out) {
        Direction side = Direction.from2DDataValue(edge.side());
        float[] color = edge.kind() == BarrierKind.UNKNOWN ? UNKNOWN : edge.kind().physical() ? PHYSICAL : AI_ONLY;
        face(edge.x(), edge.y() + FLOOR, edge.z(), side, color, 1F, out);
        if (!edge.kind().physical()) face(edge.x(), edge.y() + AI_RAISE, edge.z(), side, color, 0.6F, out);
    }

    /** A view from the fence-line fallback carries cells only, so its outline comes from them. */
    private static void outline(List<EnclosureCell> cells, List<Segment> out) {
        Set<EnclosureCell> inside = Set.copyOf(cells);
        for (EnclosureCell cell : cells) {
            for (Direction side : Direction.Plane.HORIZONTAL) {
                var next = new EnclosureCell(cell.x() + side.getStepX(), cell.y(), cell.z() + side.getStepZ());
                if (!inside.contains(next)) face(cell.x(), cell.y() + FLOOR, cell.z(), side, PHYSICAL, 1F, out);
            }
        }
    }

    private static void face(int x, double y, int z, Direction side, float[] color, float strength, List<Segment> out) {
        int startX = x + (side == Direction.EAST ? 1 : 0);
        int startZ = z + (side == Direction.SOUTH ? 1 : 0);
        var from = new Point(startX, y, startZ);
        var to = new Point(startX + Math.abs(side.getStepZ()), y, startZ + Math.abs(side.getStepX()));
        out.add(new Segment(from, to, color, strength));
    }

    private static void escape(EnclosureCheck check, List<Segment> lines, List<Marker> boxes) {
        List<BlockPoint> route = check.route();
        for (int i = 1; i < route.size(); i++) {
            lines.add(new Segment(center(route.get(i - 1)), center(route.get(i)), ESCAPE, 1F));
        }
        for (int i = 0; i < check.spots().size(); i++) {
            WeakSpot spot = check.spots().get(i);
            // The first spot is the most likely way through the boundary; it gets a taller mark.
            double top = i == 0 ? 2.0 : 1.0;
            boxes.add(new Marker(new AABB(spot.x() + 0.1, spot.y() + 0.02, spot.z() + 0.1,
                    spot.x() + 0.9, spot.y() + top, spot.z() + 0.9), ESCAPE));
        }
    }

    private static Point center(BlockPoint point) {
        return new Point(point.x() + 0.5, point.y() + ROUTE_RAISE, point.z() + 0.5);
    }
}
