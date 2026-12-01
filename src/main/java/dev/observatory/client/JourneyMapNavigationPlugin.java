package dev.observatory.client;

import dev.observatory.Observatory;
import dev.observatory.network.NavigationSnapshotPayload;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Status;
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
    private static final double MAX_FINAL_LEG = 512;

    @Override public String getModId() { return Observatory.MOD_ID; }

    @Override public void initialize(IClientAPI api) {
        var mirror = new Mirror(api);
        Minecraft.getInstance().execute(() -> NavigationClient.registerMinimap(mirror));
    }

    private static final class Mirror implements BiConsumer<NavigationSnapshotPayload, Integer> {
        private final IClientAPI api;
        private final Map<PinKey, PinOverlay> pins = new HashMap<>();
        private NavigationSnapshotPayload previous;
        private int previousGate = -1;
        private MarkerOverlay activeGate;
        private PolygonOverlay course;
        private ResourceKey<Level> dimension;
        private Course finalLeg;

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
                var route = chart.route();
                if (route == null || gateIndex < 0) {
                    syncRoute(null, null);
                } else {
                    var gates = route.gates();
                    syncRoute(gates.get(gateIndex), new Course(gates.get(gates.size() - 2).point(), gates.getLast().point()));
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

        private void syncRoute(Gate gate, Course leg) throws Exception {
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
            if (Objects.equals(finalLeg, leg)) return;
            finalLeg = leg;
            if (course != null) {
                api.remove(course);
                course = null;
            }
            if (leg == null) return;
            List<BlockPos> outline = leg.outline();
            if (outline.isEmpty()) return;
            var shape = new ShapeProperties().setFillColor(NavigationHud.GATE & 0xFFFFFF).setFillOpacity(0.75F)
                    .setStrokeColor(NavigationHud.GATE & 0xFFFFFF).setStrokeOpacity(0.9F).setStrokeWidth(1);
            course = new PolygonOverlay(Observatory.MOD_ID, dimension, shape, new MapPolygon(outline));
            configure(course, 0);
            api.show(course);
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
            if (!pins.isEmpty() || activeGate != null || course != null) api.removeAll(Observatory.MOD_ID);
            pins.clear();
            activeGate = null;
            course = null;
            dimension = null;
            finalLeg = null;
        }
    }

    private static MapImage icon(int color) {
        return new MapImage(ICON, ICON_SIZE, ICON_SIZE).centerAnchors().setColor(color & 0xFFFFFF);
    }

    private static BlockPos block(Point point) { return BlockPos.containing(point.x(), point.y(), point.z()); }

    private record PinKey(String source, String id) {}
    private record PinOverlay(MarkerOverlay overlay, int color) {}

    private record Course(Point start, Point end) {
        List<BlockPos> outline() {
            double dx = end.x() - start.x(), dz = end.z() - start.z();
            double length = Math.hypot(dx, dz);
            if (length < 1) return List.of();
            double legLength = Math.min(length, MAX_FINAL_LEG);
            double sx = end.x() - dx * legLength / length;
            double sz = end.z() - dz * legLength / length;
            double y = start.y() + (1 - legLength / length) * (end.y() - start.y());
            double wx = -1.25 * dz / length, wz = 1.25 * dx / length;
            return List.of(BlockPos.containing(sx + wx, y, sz + wz), BlockPos.containing(end.x() + wx, end.y(), end.z() + wz),
                    BlockPos.containing(end.x() - wx, end.y(), end.z() - wz), BlockPos.containing(sx - wx, y, sz - wz));
        }
    }
}
