package dev.observatory.client;

import dev.observatory.Observatory;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.LegGeometry;
import dev.observatory.network.NavigationSnapshotPayload;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Obstruction;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import dev.observatory.network.NavigationSnapshotPayload.Zone;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.MarkerOverlay;
import journeymap.api.v2.client.display.Overlay;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.model.MapImage;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.common.JourneyMapPlugin;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Discovered by JourneyMap. Observatory never links this class on its own. */
@JourneyMapPlugin(apiVersion = "2.0.0")
public final class JourneyMapNavigationPlugin implements IClientPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger(JourneyMapNavigationPlugin.class);
    private static final String GROUP = "Observatory Navigation";
    private static final ResourceLocation ICON = ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID,
            "textures/gui/navigation_pin.png");
    private static final int ICON_SIZE = 11;
    private static final double MAX_LEG = 512;
    private static final double LEG_HALF_WIDTH = 1.25;

    @Override public String getModId() { return Observatory.MOD_ID; }

    @Override public void initialize(IClientAPI api) {
        var mirror = new Mirror(api);
        Minecraft.getInstance().execute(() -> NavigationClient.registerMinimap(mirror));
    }

    private static final class Mirror implements BiConsumer<NavigationSnapshotPayload, Integer> {
        private final IClientAPI api;
        private final Map<PinKey, PinOverlay> pins = new HashMap<>();
        private final List<PolygonOverlay> areas = new ArrayList<>();
        private final List<PolygonOverlay> course = new ArrayList<>();
        private NavigationSnapshotPayload previous;
        private int previousGate = -1;
        private MarkerOverlay activeGate;
        private ResourceKey<Level> dimension;
        private List<List<BlockPos>> drawnLegs = List.of();
        private Areas drawnAreas;

        Mirror(IClientAPI api) { this.api = api; }

        @Override public void accept(NavigationSnapshotPayload chart, Integer gateIndex) {
            if (chart == previous && gateIndex == previousGate) return;
            previous = chart;
            previousGate = gateIndex;
            try {
                if (chart == null || chart.status() != Status.READY) {
                    clear();
                    return;
                }
                var chartDimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(chart.dimension()));
                if (!chartDimension.equals(dimension)) {
                    clear();
                    dimension = chartDimension;
                }
                syncPins(chart);
                syncAreas(new Areas(chart.zones(), chart.obstructions(),
                        chart.route() == null ? null : chart.route().landingZoneId()));
                var route = chart.route();
                if (route == null || gateIndex < 0) {
                    syncRoute(null, List.of());
                } else {
                    // The active gate's incoming leg and the final leg, as in the original final-leg overlay.
                    var legs = ChartShapes.legs(route);
                    var shown = new ArrayList<LegGeometry>();
                    if (gateIndex > 0) shown.add(legs.get(gateIndex - 1));
                    if (gateIndex != legs.size()) shown.add(legs.getLast());
                    syncRoute(route.gates().get(gateIndex), shown);
                }
            } catch (Exception | LinkageError failure) {
                LOGGER.warn("JourneyMap navigation overlays are unavailable. Switching to Observatory radar.", failure);
                try {
                    clear();
                } catch (RuntimeException | LinkageError cleanupFailure) {
                    LOGGER.debug("Could not clear JourneyMap navigation overlays", cleanupFailure);
                }
                NavigationClient.removeMinimap(this);
            }
        }

        private void syncPins(NavigationSnapshotPayload chart) throws Exception {
            Set<PinKey> present = new HashSet<>();
            for (var pin : chart.pins()) {
                PinKey key = new PinKey(pin.source(), pin.id());
                present.add(key);
                BlockPos point = block(pin.point());
                PinOverlay entry = pins.get(key);
                int color = NavigationHud.pinColor(pin.category());
                MarkerOverlay marker = entry == null ? createMarker(point, color) : entry.overlay();
                if (entry == null || entry.color() != color || !point.equals(marker.getPoint())
                        || !pin.name().equals(marker.getLabel())) {
                    if (entry != null && entry.color() != color) marker.setIcon(icon(color));
                    marker.setPoint(point);
                    marker.setTitle(pin.name()).setLabel(pin.name());
                    marker.flagForRerender();
                    pins.put(key, new PinOverlay(marker, color));
                    api.show(marker);
                }
            }
            pins.entrySet().removeIf(entry -> {
                if (present.contains(entry.getKey())) return false;
                api.remove(entry.getValue().overlay());
                return true;
            });
        }

        /** Zone circles and obstruction footprints, rebuilt only when their published definitions change. */
        private void syncAreas(Areas next) throws Exception {
            if (next.equals(drawnAreas)) return;
            drawnAreas = next;
            for (var overlay : areas) api.remove(overlay);
            areas.clear();
            for (Zone zone : next.zones()) {
                int color = zone.id().equals(next.landingZoneId()) ? NavigationHud.GATE : NavigationHud.ZONE;
                showArea(circle(zone.center().x(), zone.center().y(), zone.center().z(), zone.radius()), color, 0.15F);
            }
            for (Obstruction obstruction : next.obstructions()) {
                List<BlockPos> outline = switch (obstruction.shape()) {
                    case Cylinder cylinder -> circle(cylinder.x(), cylinder.maxY(), cylinder.z(), cylinder.radius());
                    case Box box -> List.of(BlockPos.containing(box.minX(), box.maxY(), box.minZ()),
                            BlockPos.containing(box.maxX(), box.maxY(), box.minZ()),
                            BlockPos.containing(box.maxX(), box.maxY(), box.maxZ()),
                            BlockPos.containing(box.minX(), box.maxY(), box.maxZ()));
                };
                showArea(outline, NavigationHud.HAZARD, 0.3F);
            }
        }

        private void showArea(List<BlockPos> outline, int color, float fill) throws Exception {
            var shape = new ShapeProperties().setFillColor(color & 0xFFFFFF).setFillOpacity(fill)
                    .setStrokeColor(color & 0xFFFFFF).setStrokeOpacity(0.9F).setStrokeWidth(1);
            var overlay = new PolygonOverlay(Observatory.MOD_ID, dimension, shape, new MapPolygon(outline));
            configure(overlay, 0);
            areas.add(overlay);
            api.show(overlay);
        }

        private void syncRoute(Gate gate, List<LegGeometry> legs) throws Exception {
            if (gate == null && activeGate != null) {
                api.remove(activeGate);
                activeGate = null;
            } else if (gate != null) {
                BlockPos point = block(gate.point());
                if (activeGate == null || !point.equals(activeGate.getPoint()) || !gate.name().equals(activeGate.getLabel())) {
                    if (activeGate == null) activeGate = createMarker(point, NavigationHud.GATE);
                    activeGate.setPoint(point);
                    activeGate.setDisplayOrder(3).setTitle(gate.name()).setLabel(gate.name());
                    activeGate.flagForRerender();
                    api.show(activeGate);
                }
            }
            var outlines = new ArrayList<List<BlockPos>>();
            for (LegGeometry leg : legs) {
                var ribbon = ChartShapes.ribbon(leg, MAX_LEG, LEG_HALF_WIDTH);
                if (ribbon.isEmpty()) continue;
                // Altitude only orders JourneyMap's layers; the leg's end height is enough.
                outlines.add(ribbon.stream().map(xz -> BlockPos.containing(xz[0], leg.end().y(), xz[1])).toList());
            }
            if (Objects.equals(drawnLegs, outlines)) return;
            drawnLegs = outlines;
            for (var overlay : course) api.remove(overlay);
            course.clear();
            for (var outline : outlines) {
                var shape = new ShapeProperties().setFillColor(NavigationHud.GATE & 0xFFFFFF).setFillOpacity(0.75F)
                        .setStrokeColor(NavigationHud.GATE & 0xFFFFFF).setStrokeOpacity(0.9F).setStrokeWidth(1);
                var overlay = new PolygonOverlay(Observatory.MOD_ID, dimension, shape, new MapPolygon(outline));
                configure(overlay, 1);
                course.add(overlay);
                api.show(overlay);
            }
        }

        private MarkerOverlay createMarker(BlockPos point, int color) {
            var marker = new MarkerOverlay(Observatory.MOD_ID, point, icon(color));
            configure(marker, 2);
            marker.getTextProperties().setActiveUIs(Context.UI.Fullscreen).setFontShadow(true).setOffsetY(-9);
            return marker;
        }

        private void configure(Overlay overlay, int order) {
            overlay.setDimension(dimension).setOverlayGroupName(GROUP).setDisplayOrder(order)
                    .setActiveUIs(Context.UI.Minimap, Context.UI.Fullscreen);
        }

        private void clear() {
            if (!pins.isEmpty() || activeGate != null || !course.isEmpty() || !areas.isEmpty()) {
                api.removeAll(Observatory.MOD_ID);
            }
            pins.clear();
            activeGate = null;
            course.clear();
            areas.clear();
            dimension = null;
            drawnLegs = List.of();
            drawnAreas = null;
        }
    }

    private static List<BlockPos> circle(double x, double y, double z, double radius) {
        double[][] points = ChartShapes.circle(x, z, radius);
        var outline = new ArrayList<BlockPos>(points.length - 1);
        // The ring's last point repeats its first, and a polygon closes itself.
        for (int index = 0; index < points.length - 1; index++) {
            outline.add(BlockPos.containing(points[index][0], y, points[index][1]));
        }
        return outline;
    }

    private static MapImage icon(int color) {
        return new MapImage(ICON, ICON_SIZE, ICON_SIZE).centerAnchors().setColor(color & 0xFFFFFF);
    }

    private static BlockPos block(Point point) { return BlockPos.containing(point.x(), point.y(), point.z()); }

    private record PinKey(String source, String id) {}
    private record PinOverlay(MarkerOverlay overlay, int color) {}
    private record Areas(List<Zone> zones, List<Obstruction> obstructions, String landingZoneId) {}
}
