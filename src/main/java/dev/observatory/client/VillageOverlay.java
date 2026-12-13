package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.client.VillageClient.Layer;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Marker;
import dev.observatory.model.VillageData.MarkerKind;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World marks for a village check: a ground map of the walk area, each villager's planned routes
 * colored by where they go, boxes on beds, workstations and bells, and pins where routes stop
 * short or walkable ground leaves the checked box. Routes from where villagers stand now are
 * drawn solid at foot height; routes between places through the day are fainter and higher.
 * Geometry is rebuilt only when the view, the layers or the selected villager change.
 */
final class VillageOverlay {
    static final int AREA_COLOR = 0xE6FFF5;
    static final int HOME_COLOR = 0x7DA7FF;
    static final int WORK_COLOR = 0xFFB347;
    static final int MEET_COLOR = 0xFFE45C;
    static final int SHORT_COLOR = 0xFF5446;
    static final int EXIT_COLOR = 0xC9A7FF;
    static final int UNKNOWN_COLOR = 0xF4B14C;
    private static final float[] SHORT = OverlayRenderer.rgb(SHORT_COLOR);
    private static final float[] EXIT = OverlayRenderer.rgb(EXIT_COLOR);
    private static final float[] UNKNOWN = OverlayRenderer.rgb(UNKNOWN_COLOR);
    private static final double MAP_RAISE = 0.04;
    private static final double NOW_HEIGHT = 0.15;
    private static final double DAY_HEIGHT = 0.45;
    private static final double PIN_HEIGHT = 1.6;
    /** Routes of villagers other than the selected one are drawn this much fainter. */
    private static final float OTHERS = 0.35F;

    private record Segment(Point from, Point to, float[] color, float strength) {}
    private record Mark(AABB box, float[] color, float strength) {}
    private record Name(double x, double y, double z, String text, int rgb) {}

    private static View built;
    private static int builtLayers = -1;
    private static UUID builtFocus;
    private static List<TileStrips.Strip> strips = List.of();
    private static List<Segment> segments = List.of();
    private static List<Mark> marks = List.of();
    private static List<Name> names = List.of();

    private VillageOverlay() {}

    /** True when a view should be drawn: a finished result, not one waiting to be replaced. */
    static boolean drawable(View view) {
        return view != null && view.status() == VillageData.Status.READY && !VillageClient.pending();
    }

    static boolean hasMap(View view) {
        prepare(view);
        return !strips.isEmpty();
    }

    /** Walk area quads; call inside a quad batch. */
    static void drawMap(PoseStack pose, VertexConsumer quads, Vec3 camera, View view, float alpha) {
        prepare(view);
        int argb = FastColor.ARGB32.color(Math.round(alpha * 92), AREA_COLOR);
        double inset = 0.04;
        for (TileStrips.Strip strip : strips) {
            OverlayRenderer.rect(pose, quads, camera, strip.fromX() + inset, strip.z() + inset, strip.toX() + 1 - inset,
                    strip.z() + 1 - inset, strip.y() + MAP_RAISE, argb);
        }
    }

    /** Routes, place boxes and pins; call inside the line batch. */
    static void draw(PoseStack pose, VertexConsumer lines, Vec3 camera, View view, float alpha) {
        prepare(view);
        for (Segment segment : segments) {
            OverlayRenderer.line(pose, lines, camera, segment.from(), segment.to(), segment.color(), alpha * segment.strength());
        }
        for (Mark mark : marks) OverlayRenderer.box(pose, lines, camera, mark.box(), mark.color(), alpha * mark.strength());
        if (ClientState.labels) for (Name name : names) WorldLabels.add(name.x(), name.y(), name.z(), name.text(), name.rgb(), false);
    }

    /** Forget the built geometry on disconnect or when the check is cleared. */
    static void reset() {
        built = null;
        builtLayers = -1;
        builtFocus = null;
        strips = List.of();
        segments = List.of();
        marks = List.of();
        names = List.of();
    }

    /** The color routes to a place, and the place's box, are drawn in. */
    static int color(Purpose purpose) {
        return switch (purpose) {
            case HOME -> HOME_COLOR;
            case WORK -> WORK_COLOR;
            case MEET -> MEET_COLOR;
        };
    }

    private static void prepare(View view) {
        int layers = 0;
        for (Layer layer : Layer.values()) if (VillageClient.shown(layer)) layers |= 1 << layer.ordinal();
        UUID focus = ClientState.selected();
        if (view == built && layers == builtLayers && Objects.equals(focus, builtFocus)) return;
        built = view;
        builtLayers = layers;
        builtFocus = focus;
        build(view, focus);
    }

    private static void build(View view, UUID focus) {
        strips = VillageClient.shown(Layer.AREA) ? List.copyOf(TileStrips.of(view.cells())) : List.of();
        var lines = new ArrayList<Segment>();
        var boxes = new ArrayList<Mark>();
        var labels = new ArrayList<Name>();
        if (VillageClient.shown(Layer.PLACES)) {
            for (Poi poi : view.pois()) {
                place(poi, boxes);
                labels.add(name(poi));
            }
        }
        int focused = -1;
        for (int index = 0; index < view.residents().size(); index++) {
            if (view.residents().get(index).id().equals(focus)) focused = index;
        }
        for (Route route : view.routes()) {
            if (!VillageClient.shown(route.now() ? Layer.NOW : Layer.DAY)) continue;
            float strength = focused < 0 || route.resident() == focused ? 1F : OTHERS;
            route(route, strength, lines);
        }
        if (VillageClient.shown(Layer.MARKS)) {
            for (Marker marker : view.markers()) {
                marker(marker, lines, boxes);
                if (marker.kind() == MarkerKind.SHORT_END) {
                    labels.add(new Name(marker.x() + 0.5, marker.y() + PIN_HEIGHT + 0.55, marker.z() + 0.5, "Route stops here", SHORT_COLOR));
                }
            }
        }
        segments = List.copyOf(lines);
        marks = List.copyOf(boxes);
        names = List.copyOf(labels);
    }

    private static void route(Route route, float strength, List<Segment> out) {
        List<BlockPoint> nodes = route.nodes();
        float[] color = OverlayRenderer.rgb(color(route.to()));
        double height = route.now() ? NOW_HEIGHT : DAY_HEIGHT;
        float shade = route.now() ? strength : strength * 0.6F;
        for (int index = 1; index < nodes.size(); index++) {
            out.add(new Segment(at(nodes.get(index - 1), height), at(nodes.get(index), height), color, shade));
        }
    }

    private static void place(Poi poi, List<Mark> out) {
        int x = poi.x(), y = poi.y(), z = poi.z();
        // A bed's POI is its head; it is drawn at bed height, workstations and bells as whole blocks.
        double top = poi.kind() == PoiKind.BED ? 0.5625 : 1.0;
        float[] color = poi.has(VillageData.POI_UNKNOWN) ? UNKNOWN : OverlayRenderer.rgb(color(purpose(poi.kind())));
        float strength = poi.has(VillageData.POI_CLAIMED_HERE) || poi.has(VillageData.POI_CLICKED) ? 1F : 0.55F;
        out.add(new Mark(new AABB(x - 0.02, y - 0.02, z - 0.02, x + 1.02, y + top + 0.02, z + 1.02), color, strength));
        if (poi.has(VillageData.POI_CLICKED)) {
            out.add(new Mark(new AABB(x - 0.08, y - 0.08, z - 0.08, x + 1.08, y + top + 0.08, z + 1.08), color, 0.7F));
        }
        if (poi.has(VillageData.POI_UNREACHED)) {
            out.add(new Mark(new AABB(x - 0.12, y - 0.04, z - 0.12, x + 1.12, y + top + 0.12, z + 1.12), SHORT, 1F));
        }
    }

    /** The name floated over a place: what it is, and that nothing can walk to it when that is so. */
    private static Name name(Poi poi) {
        boolean unreached = poi.has(VillageData.POI_UNREACHED);
        String what = switch (poi.kind()) {
            case BED -> "Bed";
            case JOB -> "Workstation";
            case BELL -> "Bell";
        };
        int rgb = unreached ? SHORT_COLOR : poi.has(VillageData.POI_UNKNOWN) ? UNKNOWN_COLOR : color(purpose(poi.kind()));
        double top = poi.kind() == PoiKind.BED ? 0.5625 : 1.0;
        return new Name(poi.x() + 0.5, poi.y() + top + 0.4, poi.z() + 0.5, unreached ? what + " · not reached" : what, rgb);
    }

    private static void marker(Marker marker, List<Segment> lines, List<Mark> boxes) {
        int x = marker.x(), y = marker.y(), z = marker.z();
        boolean stop = marker.kind() == MarkerKind.SHORT_END;
        float[] color = stop ? SHORT : EXIT;
        double height = stop ? PIN_HEIGHT : 0.8;
        var foot = new Point(x + 0.5, y + 0.05, z + 0.5);
        var head = new Point(x + 0.5, y + height, z + 0.5);
        lines.add(new Segment(foot, head, color, 0.85F));
        double size = stop ? 0.3 : 0.2;
        boxes.add(new Mark(AABB.ofSize(new Vec3(head.x(), head.y() + size / 2, head.z()), size, size, size), color, 1F));
    }

    private static Purpose purpose(PoiKind kind) {
        return switch (kind) {
            case BED -> Purpose.HOME;
            case JOB -> Purpose.WORK;
            case BELL -> Purpose.MEET;
        };
    }

    private static Point at(BlockPoint point, double height) {
        return new Point(point.x() + 0.5, point.y() + height, point.z() + 0.5);
    }
}
