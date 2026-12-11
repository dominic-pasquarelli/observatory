package dev.observatory.client;

import dev.observatory.api.ClientDisplay.Overlay;
import dev.observatory.api.ClientDisplay.Scope;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.WidgetRowList;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.network.ObservatoryNetwork;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** Overlays: inspection switches, overlay scope, radius, annotations and opacity. */
final class OverlaysSection extends AbstractSection {
    private final List<ToggleBinding> toggles = new ArrayList<>();
    private final Map<AbstractWidget, Tooltip> serverOverlays = new LinkedHashMap<>();
    private WidgetRowList overlays;
    private CycleButton<Boolean> scopeButton;
    private CycleButton<Integer> radiusButton;
    private CycleButton<WanderClient.Layer> wanderButton;
    private OpacitySlider opacitySlider;
    /** The server's applied radius last shown on the radius button; 0 when it isn't limiting. */
    private int shownLimit = -1;

    OverlaysSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        overlays = host.place(new WidgetRowList(minecraft(), innerLeft(), contentTop(), innerWidth(), footer() - contentTop() - 4));
        int half = (overlays.getRowWidth() - GAP) / 2;
        overlays.add(toggle("Inspection", () -> ClientState.enabled, ClientState::setEnabled, half),
                toggle("Inspect click", () -> ClientState.inspect, ClientState::setInspect, half));
        scopeButton = CycleButton.booleanBuilder(Component.literal("All nearby"),
                Component.literal("Selected + pinned")).displayOnlyValue().withInitialValue(ClientState.showAll)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Overlay scope"),
                        (widget, value) -> ClientState.setOverlayScope(value ? Scope.ALL_NEARBY : Scope.SELECTED_AND_PINNED));
        radiusButton = CycleButton.builder(OverlaysSection::radiusLabel)
                .withValues(16, 32, 48, 64).withInitialValue(ClientState.radius)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Radius"), (widget, value) -> ClientState.setRadius(value));
        overlays.add(scopeButton, radiusButton);
        var movement = toggle("Move targets", () -> ClientState.intents, value -> ClientState.setOverlay(Overlay.MOVE_TARGETS, value), half);
        movement.setTooltip(Tooltip.create(Component.literal("Magenta dashes lead to the intended movement block.")));
        var attacks = toggle("Attack targets", () -> ClientState.attackTargets, value -> ClientState.setOverlay(Overlay.ATTACK_TARGETS, value), half);
        attacks.setTooltip(Tooltip.create(Component.literal("Orange-red lines lead to the mob's active attack target.")));
        addServerOverlays(movement, attacks);
        var paths = toggle("Live paths", () -> ClientState.paths, value -> ClientState.setOverlay(Overlay.PATHS, value), half);
        paths.setTooltip(Tooltip.create(Component.empty()
                .append(swatch(OverlayRenderer.SELECTED_PATH_COLOR))
                .append(Component.translatable("observatory_debug.overlays.paths.tooltip"))));
        var assignments = toggle("Assignments", () -> ClientState.destinations,
                value -> ClientState.setOverlay(Overlay.ASSIGNMENTS, value), half);
        assignments.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.assignments.tooltip")
                .append("\n").append(swatch(OverlayRenderer.HOME_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.home"))
                .append("  ").append(swatch(OverlayRenderer.WORK_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.work"))
                .append("  ").append(swatch(OverlayRenderer.MEETING_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.meeting"))));
        addServerOverlays(paths, assignments);
        var terrain = toggle("Terrain", () -> ClientState.terrain, value -> ClientState.setOverlay(Overlay.TERRAIN, value), half);
        terrain.setTooltip(Tooltip.create(Component.literal("Green shows connected surfaces. Cyan shows added surfaces with gates open. Red marks blocked terrain. Amber marks unknown terrain.")));
        var extent = toggle("Scan extent", () -> ClientState.curtains, value -> ClientState.setOverlay(Overlay.SCAN_EXTENT, value), half);
        extent.setTooltip(Tooltip.create(Component.literal("Blue vertical lines mark the scan limit.")));
        addServerOverlays(terrain, extent);
        var bell = toggle("Bell range", () -> ClientState.bellRange, value -> ClientState.setOverlay(Overlay.BELL_RANGE, value), half);
        bell.setTooltip(Tooltip.create(Component.empty().append(swatch(OverlayRenderer.BELL_COLOR))
                .append(Component.literal("Outline the nominal hearing range of the selected villager's confirmed meeting bell."))));
        var pois = toggle("POI markers", () -> ClientState.pois, value -> ClientState.setOverlay(Overlay.POIS, value), half);
        pois.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.pois.tooltip")
                .append("\n").append(swatch(OverlayRenderer.FREE_POI_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.poi_free"))
                .append("  ").append(swatch(OverlayRenderer.CLAIMED_POI_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.poi_claimed"))));
        addServerOverlays(pois, bell);
        wanderButton = CycleButton.builder((WanderClient.Layer layer) -> Component.literal(WanderText.layerName(layer)))
                .withValues(WanderClient.Layer.values()).withInitialValue(WanderClient.layer())
                .withTooltip(layer -> Tooltip.create(Component.literal(WanderText.layerHelp(layer))))
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Wander heat"), (widget, value) -> WanderClient.setLayer(value));
        var reach = toggle("Reach marks", WanderClient::marks, WanderClient::setMarks, half);
        reach.setTooltip(Tooltip.create(Component.empty().append(swatch(WanderOverlay.UNREACHABLE_COLOR))
                .append(Component.literal("Wander picks it can't walk to.  "))
                .append(swatch(WanderOverlay.UNKNOWN_COLOR))
                .append(Component.literal("Picks whose reach is unknown."))));
        addServerOverlays(wanderButton, reach);
        opacitySlider = new OpacitySlider(overlays.getRowWidth());
        overlays.add(opacitySlider);
    }

    /** The radius the server applied when it is smaller than the request, otherwise 0. */
    private static int serverLimit(int requested) {
        int applied = ClientState.serverToolsAvailable() ? ObservatoryNetwork.effectiveRadius() : 0;
        return applied > 0 && applied < requested ? applied : 0;
    }

    private static Component radiusLabel(int requested) {
        int limit = serverLimit(requested);
        return Component.literal(limit == 0 ? requested + " blocks" : requested + " \u2192 " + limit);
    }

    private void addServerOverlays(AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) serverOverlays.put(widget, widget.getTooltip());
        overlays.add(widgets);
    }

    /** A coloured square that ties tooltip text to the colour drawn in the world. */
    private static Component swatch(int color) { return Component.literal("■ ").withColor(color); }

    private CycleButton<Boolean> toggle(String name, BooleanSupplier getter, Consumer<Boolean> setter, int width) {

        CycleButton<Boolean> button = CycleButton.onOffBuilder(getter.getAsBoolean())
                .create(0, 0, width, BUTTON_HEIGHT, Component.literal(name), (widget, value) -> setter.accept(value));
        toggles.add(new ToggleBinding(button, getter));
        return button;
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        Component restriction = Reasons.serverTools();
        scopeButton.setValue(ClientState.showAll);
        radiusButton.setValue(ClientState.radius);
        if (wanderButton.getValue() != WanderClient.layer()) wanderButton.setValue(WanderClient.layer());
        int limit = serverLimit(ClientState.radius);
        if (limit != shownLimit) {
            shownLimit = limit;
            radiusButton.setTooltip(limit == 0 ? null : Tooltip.create(Component.literal("You asked for "
                    + ClientState.radius + " blocks; this server limits inspection to " + limit + ".")));
        }
        opacitySlider.syncValue();
        for (var entry : serverOverlays.entrySet()) Availability.apply(entry.getKey(), restriction, entry.getValue());

        for (ToggleBinding toggle : toggles) {
            boolean value = toggle.getter().getAsBoolean();
            if (toggle.button().getValue() != value) toggle.button().setValue(value);
        }
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        int room = innerWidth() - 80;
        int y = footer() + 6;
        int x = legend(graphics, innerLeft(), y, "Connected", 0x5BDE91, room);
        x = legend(graphics, x, y, "Gates open", 0x68E5F8, innerLeft() + room - x);
        x = legend(graphics, x, y, "Blocked", 0xF48173, innerLeft() + room - x);
        legend(graphics, x, y, "Unknown", PanelStyle.WARNING, innerLeft() + room - x);
    }

    private int legend(GuiGraphics graphics, int x, int y, String name, int color, int room) {
        int width = font.width(name) + 14;
        if (width <= room) {
            graphics.fill(x, y + 1, x + 6, y + 7, color | 0xFF000000);
            graphics.drawString(font, name, x + 9, y, PanelStyle.MUTED);
        }
        return x + width;
    }

    private record ToggleBinding(CycleButton<Boolean> button, BooleanSupplier getter) {}

    private static final class OpacitySlider extends AbstractSliderButton {
        OpacitySlider(int width) {
            super(0, 0, width, BUTTON_HEIGHT, Component.empty(), (ClientState.opacity - 0.1) / 0.9);
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(Component.literal("Overlay opacity  " + Math.round(ClientState.opacity * 100) + "%"));
        }

        void syncValue() {
            value = (ClientState.opacity - 0.1) / 0.9;
            updateMessage();
        }

        @Override protected void applyValue() { ClientState.setOpacity((float) (0.1 + 0.9 * value)); }
    }
}
