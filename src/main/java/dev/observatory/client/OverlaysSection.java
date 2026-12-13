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
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** Overlays: every switch for what the world shows, grouped by what it describes. */
final class OverlaysSection extends AbstractSection {
    private final List<ToggleBinding> toggles = new ArrayList<>();
    private final Map<AbstractWidget, Tooltip> serverOverlays = new LinkedHashMap<>();
    private WidgetRowList overlays;
    private CycleButton<Boolean> scopeButton;
    private CycleButton<Integer> radiusButton;
    private CycleButton<WanderClient.Layer> wanderButton;
    private CycleButton<TeleportClient.Layer> teleportButton;
    private OpacitySlider opacitySlider;
    /** The server's applied radius last shown on the radius button; 0 when it isn't limiting. */
    private int shownLimit = -1;

    OverlaysSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        overlays = host.place(new WidgetRowList(minecraft(), innerLeft(), contentTop(), innerWidth(), footer() - contentTop() - 4));
        // Three switches to a row when their labels fit, so every group shows without scrolling.
        int columns = overlays.columnWidth(3) >= font.width("Attack targets: OFF") + 26 ? 3 : 2;
        int cell = overlays.columnWidth(columns);

        var inspection = toggle("Inspection", () -> ClientState.enabled, ClientState::setEnabled, cell);
        inspection.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.inspection.tooltip")));
        var click = toggle("Inspect click", () -> ClientState.inspect, ClientState::setInspect, cell);
        click.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.inspect_click.tooltip",
                ClientModEvents.INSPECT.getTranslatedKeyMessage())));
        scopeButton = CycleButton.booleanBuilder(Component.literal("All nearby"),
                Component.literal("Selected + pinned")).displayOnlyValue().withInitialValue(ClientState.showAll)
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.overlays.scope.tooltip")))
                .create(0, 0, cell, BUTTON_HEIGHT, Component.literal("Overlay scope"),
                        (widget, value) -> ClientState.setOverlayScope(value ? Scope.ALL_NEARBY : Scope.SELECTED_AND_PINNED));
        radiusButton = CycleButton.builder(OverlaysSection::radiusLabel)
                .withValues(16, 32, 48, 64).withInitialValue(ClientState.radius)
                .create(0, 0, cell, BUTTON_HEIGHT, Component.literal("Radius"), (widget, value) -> ClientState.setRadius(value));
        overlays.group(group("inspection"), null, columns, List.of(inspection, click, radiusButton, scopeButton));

        var paths = toggle("Live paths", () -> ClientState.paths, value -> ClientState.setOverlay(Overlay.PATHS, value), cell);
        paths.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.paths.tooltip")));
        overlays.swatch(paths, OverlayRenderer.SELECTED_PATH_COLOR);
        var movement = toggle("Move targets", () -> ClientState.intents, value -> ClientState.setOverlay(Overlay.MOVE_TARGETS, value), cell);
        movement.setTooltip(Tooltip.create(Component.literal("Magenta dashes lead to the intended movement block.")));
        overlays.swatch(movement, OverlayRenderer.MOVE_TARGET_COLOR);
        var attacks = toggle("Attack targets", () -> ClientState.attackTargets, value -> ClientState.setOverlay(Overlay.ATTACK_TARGETS, value), cell);
        attacks.setTooltip(Tooltip.create(Component.literal("Orange-red lines lead to the mob's active attack target.")));
        overlays.swatch(attacks, OverlayRenderer.ATTACK_TARGET_COLOR);
        serverOverlay(movement, attacks, paths);
        overlays.group(group("mobs"), null, columns, List.of(paths, movement, attacks));

        var assignments = toggle("Assignments", () -> ClientState.destinations,
                value -> ClientState.setOverlay(Overlay.ASSIGNMENTS, value), cell);
        assignments.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.assignments.tooltip")));
        var pois = toggle("POI markers", () -> ClientState.pois, value -> ClientState.setOverlay(Overlay.POIS, value), cell);
        pois.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.pois.tooltip")
                .append("\n").append(swatch(OverlayRenderer.FREE_POI_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.poi_free"))
                .append("  ").append(swatch(OverlayRenderer.CLAIMED_POI_COLOR_RGB))
                .append(Component.translatable("observatory_debug.overlays.poi_claimed"))));
        overlays.swatch(pois, OverlayRenderer.FREE_POI_COLOR_RGB);
        var bell = toggle("Bell range", () -> ClientState.bellRange, value -> ClientState.setOverlay(Overlay.BELL_RANGE, value), cell);
        bell.setTooltip(Tooltip.create(Component.literal("Outline the nominal hearing range of the selected villager's confirmed meeting bell.")));
        overlays.swatch(bell, OverlayRenderer.BELL_COLOR);
        serverOverlay(assignments, pois, bell);
        overlays.group(group("villagers"), Component.empty()
                .append(swatch(OverlayRenderer.HOME_COLOR_RGB)).append(Component.translatable("observatory_debug.overlays.home"))
                .append("  ").append(swatch(OverlayRenderer.WORK_COLOR_RGB)).append(Component.translatable("observatory_debug.overlays.work"))
                .append("  ").append(swatch(OverlayRenderer.MEETING_COLOR_RGB)).append(Component.translatable("observatory_debug.overlays.meeting")),
                columns, List.of(assignments, pois, bell));

        var terrain = toggle("Terrain", () -> ClientState.terrain, value -> ClientState.setOverlay(Overlay.TERRAIN, value), cell);
        terrain.setTooltip(Tooltip.create(Component.literal("Green shows connected surfaces. Cyan shows added surfaces with gates open. Red marks blocked terrain. Amber marks unknown terrain.")));
        var extent = toggle("Scan extent", () -> ClientState.curtains, value -> ClientState.setOverlay(Overlay.SCAN_EXTENT, value), cell);
        extent.setTooltip(Tooltip.create(Component.literal("Blue vertical lines mark the scan limit.")));
        overlays.swatch(extent, OverlayRenderer.CURTAIN_COLOR_RGB);
        serverOverlay(terrain, extent);
        overlays.group(group("terrain"), Component.empty()
                .append(swatch(0x5BDE91)).append("Connected  ").append(swatch(0x68E5F8)).append("Gates open  ")
                .append(swatch(0xF48173)).append("Blocked  ").append(swatch(PanelStyle.WARNING)).append("Unknown"),
                columns, List.of(terrain, extent));

        wanderButton = CycleButton.builder((WanderClient.Layer layer) -> Component.literal(WanderText.layerName(layer)))
                .withValues(WanderClient.Layer.values()).withInitialValue(WanderClient.layer())
                .withTooltip(layer -> Tooltip.create(Component.literal(WanderText.layerHelp(layer))))
                .create(0, 0, cell, BUTTON_HEIGHT, Component.literal("Wander heat"), (widget, value) -> WanderClient.setLayer(value));
        var reach = toggle("Reach marks", WanderClient::marks, WanderClient::setMarks, cell);
        reach.setTooltip(Tooltip.create(Component.empty().append(swatch(WanderOverlay.UNREACHABLE_COLOR))
                .append(Component.literal("Wander picks it can't walk to.  "))
                .append(swatch(WanderOverlay.UNKNOWN_COLOR))
                .append(Component.literal("Picks whose reach is unknown."))));
        overlays.swatch(reach, WanderOverlay.UNREACHABLE_COLOR);
        serverOverlay(wanderButton, reach);
        overlays.group(group("wander"), null, columns, List.of(wanderButton, reach));

        teleportButton = CycleButton.builder((TeleportClient.Layer layer) -> Component.literal(TeleportText.layerName(layer)))
                .withValues(TeleportClient.Layer.values()).withInitialValue(TeleportClient.layer())
                .withTooltip(layer -> Tooltip.create(Component.literal(TeleportText.layerHelp(layer))))
                .create(0, 0, cell, BUTTON_HEIGHT, Component.literal("Teleport"), (widget, value) -> TeleportClient.setLayer(value));
        serverOverlay(teleportButton);
        overlays.group(group("teleport"), null, columns, List.of(teleportButton));

        opacitySlider = new OpacitySlider(cell);
        var labels = toggle("Labels", () -> ClientState.labels, value -> ClientState.labels = value, cell);
        labels.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.labels.tooltip")));
        var legend = toggle("HUD legend", () -> ClientState.hudLegend, value -> ClientState.hudLegend = value, cell);
        legend.setTooltip(Tooltip.create(Component.translatable("observatory_debug.overlays.hud_legend.tooltip")));
        overlays.group(group("display"), null, columns, List.of(opacitySlider, labels, legend));
    }

    private static Component group(String key) { return Component.translatable("observatory_debug.overlays.group." + key); }

    /** The radius the server applied when it is smaller than the request, otherwise 0. */
    private static int serverLimit(int requested) {
        int applied = ClientState.serverToolsAvailable() ? ObservatoryNetwork.effectiveRadius() : 0;
        return applied > 0 && applied < requested ? applied : 0;
    }

    private static Component radiusLabel(int requested) {
        int limit = serverLimit(requested);
        return Component.literal(limit == 0 ? requested + " blocks" : requested + " \u2192 " + limit);
    }

    /** Marks switches that need the server's data; they say why when it is unavailable. */
    private void serverOverlay(AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) serverOverlays.put(widget, widget.getTooltip());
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
        if (teleportButton.getValue() != TeleportClient.layer()) teleportButton.setValue(TeleportClient.layer());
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

    private record ToggleBinding(CycleButton<Boolean> button, BooleanSupplier getter) {}

    private static final class OpacitySlider extends AbstractSliderButton {
        OpacitySlider(int width) {
            super(0, 0, width, BUTTON_HEIGHT, Component.empty(), (ClientState.opacity - 0.1) / 0.9);
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(Component.literal("Opacity: " + Math.round(ClientState.opacity * 100) + "%"));
        }

        void syncValue() {
            value = (ClientState.opacity - 0.1) / 0.9;
            updateMessage();
        }

        @Override protected void applyValue() { ClientState.setOpacity((float) (0.1 + 0.9 * value)); }
    }
}
