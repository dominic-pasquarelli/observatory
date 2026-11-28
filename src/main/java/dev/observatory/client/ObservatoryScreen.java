package dev.observatory.client;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.AllayView;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.TradeItem;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.TradeOffer;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.HorseBreeding;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.RouteHistory;
import dev.observatory.network.ObservatoryNetwork;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** In-world inspector using the same widgets and textures as Minecraft menus. */
public final class ObservatoryScreen extends Screen {
    private static final int WHITE = 0xFFFFFF;
    private static final int MUTED = 0xB8B8B8;
    private static final int WARNING = 0xFFCE74;
    private static final int GAP = 5;
    private static final int BUTTON_HEIGHT = 20;

    private Tab tab = ClientState.selected() == null ? Tab.NEARBY : Tab.INSPECTOR;
    private Tab nextTab;
    private Category category = Category.ALL;
    private String search = "";
    private int previewTick = 6000;
    private int left, top, panelWidth, bottom, contentTop, footer;
    private WorldLayer worldDraft = ClientState.worldLayer == WorldLayer.NONE
            ? WorldLayer.HOSTILE_SPAWN : ClientState.worldLayer;
    private int worldDraftOffset = ClientState.worldLayer == WorldLayer.GOLEM_SPAWN
            || ClientState.worldLayer == WorldLayer.SPAWNER ? 0 : ClientState.worldOffset;
    private int golemDraftOffset = ClientState.worldLayer == WorldLayer.GOLEM_SPAWN
            ? Math.clamp(ClientState.worldOffset, -InspectionLimits.GOLEM_VERTICAL_RANGE, InspectionLimits.GOLEM_VERTICAL_RANGE) : 0;
    private int spawnerDraftOffset = ClientState.worldLayer == WorldLayer.SPAWNER ? ClientState.worldOffset : 0;
    private Snapshot displayed;
    private MobList nearby;
    private DetailPane details;
    private DetailPane worldDetails;
    private DetailPane routeDetails;
    private OverlayList overlays;
    private PreviewSlider preview;
    private RouteSlider routeSlider;
    private Button inspectButton, pinButton, terrainButton, gatesButton, tradeButton;
    private Button horseMateButton;
    private UUID primaryHorse;
    private UUID horseMate;
    private List<MobView> horseCandidates = List.of();
    private Button worldScanButton, worldClearButton;
    private Button routeStartButton, routeStopButton, routeClearButton;
    private boolean displayedWorldPending, displayedWorldFresh;
    private RouteHistory.Status displayedRouteStatus;
    private boolean displayedRouteFresh;
    private final List<ToggleBinding> toggles = new ArrayList<>();

    public ObservatoryScreen() {
        super(Component.literal("Observatory"));
        if ("ok".equals(ClientState.snapshot().status())) {
            previewTick = (int) Math.floorMod(ClientState.snapshot().dayTime(), 24000);
        }
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 12, 432);
        left = (width - panelWidth) / 2;
        int panelHeight = Math.min(height - 12, 338);
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        contentTop = top + 49;
        footer = bottom - 26;
        nearby = null;
        details = null;
        worldDetails = null;
        routeDetails = null;
        overlays = null;
        preview = null;
        pinButton = null;
        inspectButton = null;
        tradeButton = null;
        horseMateButton = null;
        displayed = null;
        worldScanButton = null;
        worldClearButton = null;
        toggles.clear();

        Tab[] tabs = Tab.values();
        int segment = (innerWidth() - (tabs.length - 1) * GAP) / tabs.length;
        for (Tab value : tabs) {
            int x = innerLeft() + value.ordinal() * (segment + GAP);
            Button button = addRenderableWidget(button(lowerTitle(value), x, top + 23, segment,
                    () -> nextTab = value));
            button.active = tab != value;
        }

        switch (tab) {
            case NEARBY -> initNearby();
            case INSPECTOR -> initInspector();
            case OVERLAYS -> initOverlays();
            case WORLD -> initWorld();
            case ROUTES -> initRoutes();
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(innerRight() - 72, footer, 72, BUTTON_HEIGHT).build());
        refresh();
    }

    private void initNearby() {
        int categoryWidth = Math.min(108, innerWidth() / 2);
        addRenderableWidget(CycleButton.builder(Category::label).withValues(Category.values())
                .withInitialValue(category).displayOnlyValue()
                .create(innerLeft(), contentTop, categoryWidth, BUTTON_HEIGHT, Component.literal("Mob category"),
                        (button, selected) -> { category = selected; updateNearby(true); }));
        int x = innerLeft() + categoryWidth + GAP;
        EditBox field = addRenderableWidget(new EditBox(font, x, contentTop, innerRight() - x, BUTTON_HEIGHT,
                Component.literal("Search nearby mobs")));
        field.setMaxLength(64);
        field.setHint(Component.literal("Search name or type"));
        field.setValue(search);
        field.setResponder(value -> { search = value; updateNearby(true); });
        int listTop = contentTop + 37;
        nearby = addRenderableWidget(new MobList(listTop, footer - listTop - 4));
        inspectButton = addRenderableWidget(button("Inspect", innerRight() - 150, footer, 72, this::inspectHighlighted));
    }

    private void initInspector() {
        int detailTop = contentTop + 24;
        details = addRenderableWidget(new DetailPane(detailTop, "Mob details"));
        tradeButton = addRenderableWidget(button("Trades", innerRight() - 64, contentTop, 64, details::scrollToAnchor));
        tradeButton.setTooltip(Tooltip.create(Component.literal("Jump to the villager's stored trade offers.")));
        int mateWidth = Math.min(136, innerWidth() / 2);
        horseMateButton = addRenderableWidget(button("Choose mate", innerRight() - mateWidth, contentTop,
                mateWidth, this::cycleHorseMate));
        preview = addRenderableWidget(new PreviewSlider(innerLeft(), footer - 46, innerWidth()));
        int half = (innerWidth() - GAP) / 2;
        terrainButton = addRenderableWidget(button("Scan terrain", innerLeft(), footer - 23, half,
                () -> startScan(false)));
        terrainButton.setTooltip(Tooltip.create(Component.literal("Estimate connected walking surfaces around the selected mob.")));
        gatesButton = addRenderableWidget(button("Compare open gates", innerLeft() + half + GAP, footer - 23,
                innerWidth() - half - GAP, () -> startScan(true)));
        gatesButton.setTooltip(Tooltip.create(Component.literal("Show the additional surfaces that opening nearby fence gates could connect.")));
        pinButton = addRenderableWidget(button("Pin mob", innerLeft(), footer, 88, ClientState::togglePin));
        pinButton.setTooltip(Tooltip.create(Component.literal("Keep this mob's overlays visible in selected and pinned scope.")));
    }

    private void initOverlays() {
        overlays = addRenderableWidget(new OverlayList(contentTop, footer - contentTop - 4));
        int half = (overlays.getRowWidth() - GAP) / 2;
        overlays.add(toggle("Inspection", () -> ClientState.enabled, ClientState::setEnabled, half),
                toggle("Inspect click", () -> ClientState.inspect, ClientState::setInspect, half));
        CycleButton<Boolean> scope = CycleButton.booleanBuilder(Component.literal("All nearby"),
                Component.literal("Selected + pinned")).displayOnlyValue().withInitialValue(ClientState.showAll)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Overlay scope"),
                        (widget, value) -> ClientState.showAll = value);
        CycleButton<Integer> radius = CycleButton.builder((Integer value) -> Component.literal(value + " blocks"))
                .withValues(16, 32, 48, 64).withInitialValue(ClientState.radius)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Radius"), (widget, value) -> {
                    ClientState.radius = value;
                    ClientState.request();
                });
        overlays.add(scope, radius);
        var targets = toggle("Move targets", () -> ClientState.intents, value -> ClientState.intents = value, half);
        targets.setTooltip(Tooltip.create(Component.literal("Magenta markers show observed movement targets.")));
        overlays.add(toggle("Live paths", () -> ClientState.paths, value -> ClientState.paths = value, half), targets);
        overlays.add(toggle("Assignments", () -> ClientState.destinations, value -> ClientState.destinations = value, half),
                toggle("POI markers", () -> ClientState.pois, value -> ClientState.pois = value, half));
        var terrain = toggle("Terrain", () -> ClientState.terrain, value -> ClientState.terrain = value, half);
        terrain.setTooltip(Tooltip.create(Component.literal("Green shows connected surfaces. Cyan shows added surfaces with gates open. Red marks blocked terrain. Amber marks unknown terrain.")));
        var extent = toggle("Scan extent", () -> ClientState.curtains, value -> ClientState.curtains = value, half);
        extent.setTooltip(Tooltip.create(Component.literal("Blue vertical lines mark the scan limit.")));
        overlays.add(terrain, extent);
        var bell = toggle("Bell range", () -> ClientState.bellRange, value -> ClientState.bellRange = value, half);
        bell.setTooltip(Tooltip.create(Component.literal("Outline the nominal hearing range of the selected villager's confirmed meeting bell.")));
        overlays.add(bell);
        overlays.add(new OpacitySlider(overlays.getRowWidth()));
    }

    private void initWorld() {
        int stepWidth = 20;
        int controlWidth = innerWidth() - 3 * GAP - 2 * stepWidth;
        int layerWidth = controlWidth / 2;
        int stepX = innerLeft() + layerWidth + GAP;
        WorldHeightSlider height = new WorldHeightSlider(stepX + stepWidth + GAP,
                contentTop, controlWidth - layerWidth);
        var lower = button("−", stepX, contentTop, stepWidth, () -> height.adjust(-1));
        var raise = button("+", innerRight() - stepWidth, contentTop, stepWidth, () -> height.adjust(1));
        Runnable syncHeight = () -> {
            height.syncLayer();
            lower.active = height.active;
            raise.active = height.active;
        };
        var layer = addRenderableWidget(CycleButton.builder(ObservatoryScreen::worldLayerLabel)
                .withValues(WorldLayer.HOSTILE_SPAWN, WorldLayer.BLOCK_LIGHT, WorldLayer.SKY_LIGHT,
                        WorldLayer.CHUNKS, WorldLayer.SLIME_CHUNKS, WorldLayer.GOLEM_SPAWN,
                        WorldLayer.GUARDIAN_SPAWN, WorldLayer.PILLAGER_SPAWN, WorldLayer.PASSIVE_SPAWN,
                        WorldLayer.SPAWNER, WorldLayer.STRUCTURES)
                .withInitialValue(worldDraft).displayOnlyValue()
                .create(innerLeft(), contentTop, layerWidth, BUTTON_HEIGHT, Component.literal("Heatmap layer"),
                        (button, value) -> {
                            worldDraft = value;
                            syncHeight.run();
                            updateWorldDetails();
                            updateWorldScanTooltip();
                            updateWorldActions();
                        }));
        layer.setTooltip(Tooltip.create(Component.literal("Choose a layer, then scan. Shift-click cycles backward.")));
        lower.setTooltip(Tooltip.create(Component.literal("Lower the sample by one block.")));
        addRenderableWidget(lower);
        addRenderableWidget(height);
        raise.setTooltip(Tooltip.create(Component.literal("Raise the sample by one block.")));
        addRenderableWidget(raise);
        syncHeight.run();

        int detailTop = contentTop + 24;
        worldDetails = addRenderableWidget(new DetailPane(detailTop, "Heatmap details"));
        worldDetails.setHeight(Math.max(1, footer - detailTop - GAP));

        int actionWidth = (innerWidth() - 2 * GAP - 72) / 2;
        worldScanButton = addRenderableWidget(button("Scan area", innerLeft(), footer, actionWidth, this::scanWorld));
        updateWorldScanTooltip();
        worldClearButton = addRenderableWidget(button("Clear", innerLeft() + actionWidth + GAP, footer,
                actionWidth, this::clearWorldScan));
        worldClearButton.setTooltip(Tooltip.create(Component.literal("Hide the current World overlay.")));
    }

    private void initRoutes() {
        int modeWidth = 84;
        routeSlider = addRenderableWidget(new RouteSlider(innerLeft(), contentTop, innerWidth() - modeWidth - GAP));
        RouteDisplay initial = !ClientState.routeTrace ? RouteDisplay.OFF
                : ClientState.routeHeatmap ? RouteDisplay.HEATMAP : RouteDisplay.TRAIL;
        var display = addRenderableWidget(CycleButton.builder((RouteDisplay value) -> Component.literal(titleCase(value.name())))
                .withValues(RouteDisplay.values()).withInitialValue(initial).displayOnlyValue()
                .create(innerRight() - modeWidth, contentTop, modeWidth, BUTTON_HEIGHT, Component.literal("Recorded route display"),
                        (button, value) -> {
                            ClientState.routeTrace = value != RouteDisplay.OFF;
                            if (ClientState.routeTrace) ClientState.routeHeatmap = value == RouteDisplay.HEATMAP;
                            updateRoutes();
                        }));
        display.setTooltip(Tooltip.create(Component.literal("Choose a trail, a visit heatmap, or no recorded route overlay.")));

        int detailTop = contentTop + 24;
        routeDetails = addRenderableWidget(new DetailPane(detailTop, "Route recording details"));
        routeDetails.setHeight(Math.max(1, footer - detailTop - GAP));

        int actionWidth = (innerWidth() - 3 * GAP - 72) / 3;
        routeStartButton = addRenderableWidget(button("Record", innerLeft(), footer, actionWidth, () -> {
            ClientState.startRouteRecording();
            routeDetails.scrollToTop();
            updateRoutes();
        }));
        routeStopButton = addRenderableWidget(button("Stop", innerLeft() + actionWidth + GAP,
                footer, actionWidth, () -> {
                    ClientState.stopRouteRecording();
                    updateRoutes();
                }));
        routeClearButton = addRenderableWidget(button("Clear", innerLeft() + 2 * (actionWidth + GAP),
                footer, actionWidth, () -> {
                    ClientState.clearRouteRecording();
                    updateRoutes();
                }));
        routeStartButton.setTooltip(Tooltip.create(Component.literal("Capture positions from the selected mob.")));
        routeStopButton.setTooltip(Tooltip.create(Component.literal("Finish recording and keep the captured route.")));
        routeClearButton.setTooltip(Tooltip.create(Component.literal("Discard the current recording.")));
    }

    private void updateRoutes() {
        RouteHistory route = ClientState.routeHistory();
        MobView selected = ClientState.selectedView();
        displayedRouteStatus = route.status();
        displayedRouteFresh = ClientState.isFresh();
        boolean recording = displayedRouteStatus == RouteHistory.Status.RECORDING;
        boolean empty = displayedRouteStatus == RouteHistory.Status.EMPTY;
        routeStartButton.active = !recording && selected != null && displayedRouteFresh && ObservatoryNetwork.canQuery();
        routeStartButton.setMessage(Component.literal(empty || recording ? "Record" : "Replace"));
        routeStartButton.setTooltip(Tooltip.create(Component.literal(empty ? "Capture positions from the selected mob."
                : "Start a recording for the selected mob and replace this capture.")));
        routeStopButton.active = recording;
        routeClearButton.active = !empty;
        routeSlider.sync(route);

        List<Component> lines = new ArrayList<>();
        if (empty) {
            lines.add(Component.literal(selected == null ? "Select a mob from Nearby or with Inspect click."
                    : "Selected mob  " + selected.name()));
            lines.add(Component.literal("Record up to five minutes of observed movement for one mob.").withColor(MUTED));
        } else {
            heading(lines, "Recording for " + route.name());
            String status = switch (displayedRouteStatus) {
                case RECORDING -> "Recording";
                case STOPPED -> "Stopped";
                case LIMIT_REACHED -> "Capture limit reached";
                case EMPTY -> "No recording";
            };
            List<RouteHistory.Sample> samples = route.samples();
            lines.add(Component.literal(status + " · " + duration(route.elapsedTicks()) + " · "
                    + samples.size() + (samples.size() == 1 ? " sample" : " samples") + " · " + route.gaps()
                    + (route.gaps() == 1 ? " gap" : " gaps")));
            if (recording && (!displayedRouteFresh || ClientState.snapshot().mobs().stream()
                    .noneMatch(mob -> mob.id().equals(route.target())))) {
                lines.add(Component.literal("Waiting for a new observation of this mob.").withColor(WARNING));
            }
            if (!samples.isEmpty()) {
                int index = routeSampleIndex(samples.size());
                RouteHistory.Sample sample = samples.get(index);
                lines.add(Component.empty());
                String title = ClientState.routePlaybackIndex < 0 ? "Latest sample" : "Sample " + (index + 1);
                heading(lines, title + " · " + duration(sample.tick()));
                lines.add(Component.literal("Position  " + coords(sample.position())));
                if (!sample.activity().isBlank()) {
                    lines.add(Component.literal("Activity  " + titleCase(sample.activity())));
                }
                if (index > 0 && !sample.connectedToPrevious()) {
                    lines.add(Component.literal("Gap before this position").withColor(WARNING));
                }
            }
        }
        if (!empty && ClientState.routeTrace) {
            lines.add(Component.empty());
            if (ClientState.routeHeatmap) {
                var heatmap = route.visitHeatmap(ClientState.routePlaybackIndex);
                heading(lines, "Visit heatmap");
                lines.add(Component.literal(heatmap.cells().size() + " blocks sampled · " + heatmap.peakSamples()
                        + " at the busiest block"));
                var low = Component.literal("Low").withColor(OverlayRenderer.VISITS_LOW_COLOR);
                var high = Component.literal("High").withColor(OverlayRenderer.VISITS_HIGH_COLOR);
                lines.add(low.append(Component.literal(" → ").withColor(MUTED)).append(high)
                        .append(Component.literal(" observation count").withColor(MUTED)));
                lines.add(Component.literal("Includes samples through the selected point on the timeline.").withColor(MUTED));
            } else {
                lines.add(Component.literal("White trace joins sampled positions. Breaks mark gaps in observation.")
                        .withColor(OverlayRenderer.ROUTE_COLOR));
            }
        }
        if (!displayedRouteFresh && !ClientState.snapshot().message().isBlank()) {
            lines.add(Component.literal(ClientState.snapshot().message()).withColor(MUTED));
        }
        routeDetails.setLines(lines);
    }

    private static int routeSampleIndex(int count) {
        int last = count - 1;
        return ClientState.routePlaybackIndex < 0 ? last : Math.min(last, ClientState.routePlaybackIndex);
    }

    private void scanWorld() {
        if (worldDraft == WorldLayer.GOLEM_SPAWN && !hasGolemTarget()) return;
        if (!ClientState.enabled) ClientState.setEnabled(true);
        ClientState.worldLayer = worldDraft;
        ClientState.worldOffset = selectedWorldOffset();
        ClientState.requestWorldScan();
        worldDetails.scrollToTop();
        updateWorldDetails();
    }

    private void clearWorldScan() {
        ClientState.worldLayer = WorldLayer.NONE;
        ClientState.requestWorldScan();
        worldDetails.scrollToTop();
        updateWorldDetails();
    }

    private int selectedWorldOffset() {
        return switch (worldDraft) {
            case GOLEM_SPAWN -> golemDraftOffset;
            case SPAWNER -> spawnerDraftOffset;
            case STRUCTURES -> 0;
            default -> worldDraftOffset;
        };
    }

    private boolean hasGolemTarget() {
        MobView selected = ClientState.selectedView();
        return ClientState.isFresh() && selected != null && "villager".equals(selected.category());
    }

    private void updateWorldDetails() {
        displayedWorldPending = ClientState.worldScanPending();
        displayedWorldFresh = ClientState.isFresh();
        WorldOverlay world = displayed == null ? null : displayed.world();
        if (world != null && world.layer() != ClientState.worldLayer) world = null;
        boolean changes = worldDraft != ClientState.worldLayer || selectedWorldOffset() != ClientState.worldOffset;

        List<Component> lines = new ArrayList<>();
        if (!ObservatoryNetwork.canQuery()) {
            lines.add(Component.literal("The server needs the matching Observatory build.").withColor(WARNING));
        } else if (displayed != null && !"ok".equals(displayed.status()) && !"waiting".equals(displayed.status())
                && !displayed.message().isBlank()) {
            lines.add(Component.literal(displayed.message()).withColor(WARNING));
        } else if (displayedWorldPending && ClientState.worldLayer != WorldLayer.NONE) {
            lines.add(Component.literal("Scanning " + worldLayerLabel(ClientState.worldLayer).getString()
                    + switch (ClientState.worldLayer) {
                        case GOLEM_SPAWN -> " around the selected villager…";
                        case SPAWNER -> " near you…";
                        default -> " around your position…";
                    })
                    .withColor(WARNING));
        } else if (world != null && displayedWorldFresh) {
            Point origin = world.origin();
            boolean structures = world.layer() == WorldLayer.STRUCTURES;
            String center = "Center X " + (int) Math.floor(origin.x()) + ", Z " + (int) Math.floor(origin.z());
            String range = world.radius() + "-block scan radius";
            lines.add(Component.literal(structures ? range + " · " + center
                    : "Sample Y " + (int) Math.floor(origin.y()) + " · " + range + " · " + center));
            if (world.tiles().isEmpty() && world.structures().isEmpty() && world.attemptBounds() == null
                    && world.spawner() == null && world.complete() && !world.note().isBlank() && !structures) {
                lines.add(Component.literal(world.note()).withColor(WARNING));
                worldDetails.setLines(lines);
                return;
            }
            String unit = world.layer().chunkTiles() ? " chunks" : " cells";
            long elapsed = Math.max(0, displayed.gameTick() - world.sampledAt());
            String age = elapsed < 20 ? "just now" : duration(elapsed) + " ago";
            long wholeStructures = world.structures().stream().filter(box -> !box.piece()).count();
            long pieces = world.structures().size() - wholeStructures;
            String summary = structures ? wholeStructures + (wholeStructures == 1 ? " structure" : " structures")
                    + " · " + pieces + (pieces == 1 ? " piece" : " pieces")
                    : world.tiles().size() + unit + " sampled";
            lines.add(Component.literal(world.complete() ? summary + " · " + age
                    : "Scanning… " + summary).withColor(world.complete() ? MUTED : WARNING));
            if (changes) lines.add(Component.literal("Scan again to apply the selected layer or Y offset.").withColor(MUTED));
        } else if (ClientState.worldLayer != WorldLayer.NONE) {
            lines.add(Component.literal("Sample unavailable. Run another scan.").withColor(WARNING));
        } else if (worldDraft != WorldLayer.GOLEM_SPAWN && worldDraft != WorldLayer.STRUCTURES
                && worldDraft != WorldLayer.SPAWNER) {
            lines.add(Component.literal("Scans use your current position. Y offset is relative to your feet.").withColor(MUTED));
        }
        if (worldDraft == WorldLayer.GOLEM_SPAWN) {
            MobView selected = ClientState.selectedView();
            lines.add(hasGolemTarget() && selected != null
                    ? Component.literal("Y offset is relative to " + selected.name() + "'s feet.").withColor(MUTED)
                    : Component.literal("Select a nearby villager to enable this scan.").withColor(WARNING));
        } else if (worldDraft == WorldLayer.SPAWNER) {
            lines.add(Component.literal("Y offset is relative to the nearest loaded monster spawner.").withColor(MUTED));
        }
        lines.add(Component.empty());

        WorldLayer legend = world != null || (displayedWorldPending && ClientState.worldLayer != WorldLayer.NONE)
                ? ClientState.worldLayer : worldDraft;
        int[] counts = world != null && displayedWorldFresh ? tileCounts(world) : null;
        heading(lines, worldLayerLabel(legend).getString());
        switch (legend) {
            case HOSTILE_SPAWN -> {
                worldLegend(lines, legend, 3, "Candidate", counts);
                worldLegend(lines, legend, 2, "Too bright", counts);
                worldLegend(lines, legend, 1, "Blocked terrain", counts);
                worldLegend(lines, legend, 4, "Spawn rules suppressed or unavailable", counts);
                worldLegend(lines, legend, 0, "Unknown", counts);
                if (world == null) {
                    lines.add(Component.literal("Checks placement and light for a standard ground hostile.")
                            .withColor(MUTED));
                }
            }
            case GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN -> describeFarmLayer(legend, counts, lines);
            case SPAWNER -> describeSpawner(world != null && displayedWorldFresh ? world.spawner() : null, counts, lines);
            case GOLEM_SPAWN -> {
                worldLegend(lines, legend, 4, "Terrain candidate", counts);
                worldLegend(lines, legend, 3, "Blocked support or clearance", counts);
                worldLegend(lines, legend, 2, "Higher surface checked first", counts);
                worldLegend(lines, legend, 1, "No surface at this height", counts);
                worldLegend(lines, legend, 0, "Unknown", counts);
                colorLegend(lines, OverlayRenderer.GOLEM_BOUNDS_COLOR, "Vanilla attempt bounds");
            }
            case BLOCK_LIGHT, SKY_LIGHT -> {
                if (counts != null) lines.add(Component.literal(lightSummary(counts)));
                worldLegend(lines, legend, 0, "0 · Dark", null);
                worldLegend(lines, legend, 8, "8 · Medium", null);
                worldLegend(lines, legend, 15, "15 · Bright", null);
                worldLegend(lines, legend, 16, "Unknown", counts);
                if (world == null) {
                    lines.add(Component.literal(legend == WorldLayer.BLOCK_LIGHT
                            ? "Shows light from blocks at the sampled height."
                            : "Shows light from the sky at the sampled height.").withColor(MUTED));
                }
            }
            case CHUNKS -> {
                worldLegend(lines, legend, 3, "Entity ticking", counts);
                worldLegend(lines, legend, 2, "Block ticking", counts);
                worldLegend(lines, legend, 1, "Loaded", counts);
                worldLegend(lines, legend, 0, "Unavailable", counts);
                if (world == null) {
                    lines.add(Component.literal("Y offset sets the height of the chunk map.").withColor(MUTED));
                }
            }
            case SLIME_CHUNKS -> {
                worldLegend(lines, legend, 2, "Slime chunk", counts);
                worldLegend(lines, legend, 1, "Ordinary chunk", counts);
                worldLegend(lines, legend, 0, "Unavailable", counts);
                if (world != null && world.origin().y() >= 40) {
                    lines.add(Component.literal("Spawn positions in slime chunks must be below Y 40.").withColor(WARNING));
                }
            }
            case STRUCTURES -> {
                colorLegend(lines, OverlayRenderer.STRUCTURE_COLOR, "Stored structure bounds");
                colorLegend(lines, OverlayRenderer.PIECE_COLOR, "Stored piece bounds");
                if (world == null) {
                    lines.add(Component.literal("Inspect generated structure bounds around your position at all heights.")
                            .withColor(MUTED));
                } else if (displayedWorldFresh) {
                    Map<String, Integer> kinds = new LinkedHashMap<>();
                    for (StructureBox box : world.structures()) {
                        if (!box.piece()) kinds.merge(box.kind(), 1, Integer::sum);
                    }
                    if (kinds.isEmpty()) lines.add(Component.literal("No structure bounds returned.").withColor(MUTED));
                    kinds.forEach((kind, count) -> lines.add(Component.literal(kind + " · " + count)));
                    long sources = world.structures().stream().filter(StructureBox::allaySource).count();
                    if (sources > 0) {
                        colorLegend(lines, OverlayRenderer.ALLAY_SOURCE_COLOR, "Allay generation pieces · " + sources);
                        lines.add(Component.literal("Current occupants unverified.").withColor(MUTED));
                    }
                }
            }
            case NONE -> { }
        }
        if (world != null && displayedWorldFresh && !world.note().isBlank()) {
            lines.add(Component.literal(world.note()).withColor(MUTED));
        }
        worldDetails.setLines(lines);
    }

    private static int[] tileCounts(WorldOverlay world) {
        int[] counts = new int[17];
        for (WorldTile tile : world.tiles()) counts[tile.value()]++;
        return counts;
    }

    private void describeFarmLayer(WorldLayer layer, int[] counts, List<Component> lines) {
        worldLegend(lines, layer, 3, farmTileLabel(layer, 3), counts);
        if (layer == WorldLayer.GUARDIAN_SPAWN) worldLegend(lines, layer, 6, farmTileLabel(layer, 6), counts);
        worldLegend(lines, layer, 1, farmTileLabel(layer, 1), counts);
        if (layer != WorldLayer.GUARDIAN_SPAWN || counts != null && counts[2] > 0) {
            worldLegend(lines, layer, 2, farmTileLabel(layer, 2), counts);
        }
        if (layer != WorldLayer.PASSIVE_SPAWN) worldLegend(lines, layer, 5, farmTileLabel(layer, 5), counts);
        worldLegend(lines, layer, 4, farmTileLabel(layer, 4), counts);
        worldLegend(lines, layer, 0, farmTileLabel(layer, 0), counts);
        if (counts == null) lines.add(Component.literal(switch (layer) {
            case GUARDIAN_SPAWN -> "Checks the monument spawn area, water, and the block above.";
            case PILLAGER_SPAWN -> "Checks natural outpost spawning. Raids and patrols follow separate rules.";
            default -> "Checks cows as a specific passive species. Other animals may need different conditions.";
        }).withColor(MUTED));
    }

    private void describeSpawner(SpawnerView spawner, int[] counts, List<Component> lines) {
        if (spawner != null) {
            Component type = spawner.entityId().isBlank() ? Component.literal("Mob type unavailable")
                    : Component.translatableWithFallback("entity." + spawner.entityId().replace(':', '.'),
                            titleCase(spawner.entityId()));
            lines.add(Component.empty().append(type).append(" · " + coords(spawner.center())).withColor(WHITE));
            lines.add(Component.literal(spawner.active() ? "Player within activation range"
                    : "Waiting for a player within " + spawner.activationRange() + " blocks")
                    .withColor(spawner.active() ? MUTED : WARNING));
            String delay = spawner.delay() < 0 ? "Delay resetting" : "Delay " + spawner.delay() + " ticks";
            lines.add(Component.literal(delay + " · reset " + spawner.minDelay() + "–" + spawner.maxDelay() + " ticks"));
            lines.add(Component.literal("Up to " + spawner.spawnCount() + " attempts · " + spawner.spawnRange() + "-block range"));
            if (spawner.nearbyCount() >= 0) {
                boolean full = spawner.nearbyCount() >= spawner.nearbyLimit();
                lines.add(Component.literal("Nearby mobs of this kind " + spawner.nearbyCount() + " / " + spawner.nearbyLimit()
                        + (full ? " · at cap" : "")).withColor(full ? WARNING : MUTED));
            } else {
                lines.add(Component.literal("Nearby mob count unavailable · limit " + spawner.nearbyLimit()).withColor(MUTED));
            }
            if (spawner.customPosition()) lines.add(Component.literal("Stored spawn positions affect this spawner.").withColor(WARNING));
            if (spawner.customRules()) lines.add(Component.literal("Stored light rules affect this spawner.").withColor(MUTED));
            lines.add(Component.empty());
        } else {
            lines.add(Component.literal("Finds the nearest loaded vanilla monster spawner within inspection range.")
                    .withColor(MUTED));
        }
        worldLegend(lines, WorldLayer.SPAWNER, 3, farmTileLabel(WorldLayer.SPAWNER, 3), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 1, farmTileLabel(WorldLayer.SPAWNER, 1), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 5, farmTileLabel(WorldLayer.SPAWNER, 5), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 6, farmTileLabel(WorldLayer.SPAWNER, 6), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 2, farmTileLabel(WorldLayer.SPAWNER, 2), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 4, farmTileLabel(WorldLayer.SPAWNER, 4), counts);
        worldLegend(lines, WorldLayer.SPAWNER, 0, farmTileLabel(WorldLayer.SPAWNER, 0), counts);
        colorLegend(lines, OverlayRenderer.SPAWNER_ATTEMPT_COLOR, "Spawn attempt bounds");
        colorLegend(lines, OverlayRenderer.SPAWNER_ACTIVATION_COLOR, "Player activation range");
    }

    static String farmTileLabel(WorldLayer layer, int value) {
        if (layer == WorldLayer.SPAWNER) return switch (value) {
            case 1 -> "Blocked by blocks";
            case 2 -> "Light or spawn rules";
            case 3 -> "Candidate at cell center";
            case 4 -> "Outside spawn attempts";
            case 5 -> "Blocked by an entity";
            case 6 -> "Blocked by liquid";
            default -> "Unknown";
        };
        return switch (value) {
            case 1 -> layer == WorldLayer.GUARDIAN_SPAWN ? "Water or overhead space blocked" : "Floor or clearance blocked";
            case 2 -> switch (layer) {
                case PILLAGER_SPAWN -> "Light or outpost spawn list unsuitable";
                case PASSIVE_SPAWN -> "Light or local spawn list unsuitable";
                default -> "Environment unsuitable";
            };
            case 3 -> "Candidate";
            case 4 -> "Spawning disabled or placement unsupported";
            case 5 -> layer == WorldLayer.GUARDIAN_SPAWN ? "Outside monument spawn area" : "Outside outpost spawn area";
            case 6 -> "Sky-exposed candidate, reduced chance";
            default -> "Unknown";
        };
    }

    private static String lightSummary(int[] counts) {
        int low = 0;
        while (low < 16 && counts[low] == 0) low++;
        if (low == 16) return "No light readings available";
        int high = 15;
        while (counts[high] == 0) high--;
        return (low == high ? "Light level " + low : "Light range " + low + "–" + high)
                + " · " + counts[0] + " dark cells";
    }

    private void worldLegend(List<Component> lines, WorldLayer layer, int value, String label, int[] counts) {
        Component text = Component.literal(label).withColor(WHITE);
        lines.add(Component.literal("■ ").withColor(OverlayRenderer.worldColor(layer, value))
                .append(text).append(counts == null ? Component.empty()
                        : Component.literal(" · " + counts[value]).withColor(MUTED)));
    }

    private void colorLegend(List<Component> lines, int color, String label) {
        lines.add(Component.literal("■ ").withColor(color).append(Component.literal(label).withColor(WHITE)));
    }

    private static Component worldLayerLabel(WorldLayer layer) {
        return Component.literal(switch (layer) {
            case HOSTILE_SPAWN -> "Hostile spawn";
            case BLOCK_LIGHT -> "Block light";
            case SKY_LIGHT -> "Skylight";
            case CHUNKS -> "Chunk status";
            case SLIME_CHUNKS -> "Slime chunks";
            case GOLEM_SPAWN -> "Iron golem spawn";
            case GUARDIAN_SPAWN -> "Guardian spawn";
            case PILLAGER_SPAWN -> "Pillager outpost";
            case PASSIVE_SPAWN -> "Cow spawn";
            case SPAWNER -> "Mob spawner";
            case STRUCTURES -> "Structure borders";
            case NONE -> "Off";
        });
    }

    private CycleButton<Boolean> toggle(String name, BooleanSupplier getter, Consumer<Boolean> setter, int width) {
        CycleButton<Boolean> button = CycleButton.onOffBuilder(getter.getAsBoolean())
                .create(0, 0, width, BUTTON_HEIGHT, Component.literal(name), (widget, value) -> setter.accept(value));
        toggles.add(new ToggleBinding(button, getter));
        return button;
    }

    private Button button(String label, int x, int y, int width, Runnable action) {
        return Button.builder(Component.literal(label), button -> action.run()).bounds(x, y, width, BUTTON_HEIGHT).build();
    }

    private void startScan(boolean openGates) {
        if (!ClientState.enabled) ClientState.setEnabled(true);
        ClientState.terrain = true;
        ClientState.requestScan(openGates);
    }

    private void inspectHighlighted() {
        MobRow row = nearby.getSelected();
        if (row == null) return;
        ClientState.select(row.mob.id());
        nextTab = Tab.INSPECTOR;
    }

    @Override
    public void tick() {
        if (nextTab != null) {
            tab = nextTab;
            nextTab = null;
            rebuildWidgets();
        }
        refresh();
    }

    private void refresh() {
        Snapshot snapshot = ClientState.snapshot();
        boolean newSnapshot = snapshot != displayed;
        if (newSnapshot) {
            displayed = snapshot;
            if (nearby != null) updateNearby(false);
            if (details != null) updateDetails();
            if (worldDetails != null) updateWorldDetails();
        }
        if (routeDetails != null && (newSnapshot || displayedRouteStatus != ClientState.routeHistory().status()
                || displayedRouteFresh != ClientState.isFresh())) {
            updateRoutes();
        }
        if (inspectButton != null) inspectButton.active = nearby.getSelected() != null && ClientState.isFresh();
        if (details != null) {
            MobView mob = ClientState.selectedView();
            UUID selection = ClientState.selected();
            pinButton.active = selection != null;
            boolean pinned = selection != null && ClientState.pinned().contains(selection);
            pinButton.setMessage(Component.literal(pinned ? "Unpin mob" : "Pin mob"));
            boolean canScan = mob != null && "ground".equals(mob.navigation())
                    && ObservatoryNetwork.canQuery() && ClientState.isFresh();
            terrainButton.active = canScan;
            gatesButton.active = canScan;
            horseMateButton.active = horseMateButton.visible && !horseCandidates.isEmpty() && ClientState.isFresh();
        }
        if (worldDetails != null) {
            if (ClientState.worldScanPending() != displayedWorldPending || ClientState.isFresh() != displayedWorldFresh) {
                updateWorldDetails();
            }
            updateWorldActions();
        }
        for (ToggleBinding toggle : toggles) {
            boolean value = toggle.getter.getAsBoolean();
            if (toggle.button.getValue() != value) toggle.button.setValue(value);
        }
    }

    private void updateWorldActions() {
        worldScanButton.active = ObservatoryNetwork.canQuery() && !"denied".equals(ClientState.snapshot().status())
                && (worldDraft != WorldLayer.GOLEM_SPAWN || hasGolemTarget());
        boolean sameLayer = ClientState.worldLayer == worldDraft && ClientState.worldOffset == selectedWorldOffset();
        worldScanButton.setMessage(Component.literal(sameLayer ? "Refresh" : "Scan area"));
        worldClearButton.active = ClientState.worldLayer != WorldLayer.NONE;
    }

    private void updateWorldScanTooltip() {
        worldScanButton.setTooltip(Tooltip.create(Component.literal(switch (worldDraft) {
            case GOLEM_SPAWN -> "Sample around the selected villager.";
            case SPAWNER -> "Find the nearest loaded monster spawner and sample around it.";
            default -> "Sample around your position.";
        })));
    }

    private void updateNearby(boolean resetScroll) {
        if (nearby != null) nearby.update(ClientState.snapshot().mobs().stream().filter(this::matches).toList(), resetScroll);
    }

    private boolean matches(MobView mob) {
        if (category != Category.ALL && !category.id.equals(mob.category())) return false;
        String query = search.strip().toLowerCase(Locale.ROOT);
        return query.isEmpty() || mob.name().toLowerCase(Locale.ROOT).contains(query)
                || mob.type().toLowerCase(Locale.ROOT).contains(query)
                || typeName(mob).toLowerCase(Locale.ROOT).contains(query)
                || (!mob.profession().isBlank() && titleCase(mob.profession()).toLowerCase(Locale.ROOT).contains(query));
    }

    private void updateDetails() {
        MobView mob = ClientState.selectedView();
        updateHorseMateButton(mob);
        preview.visible = mob != null && !mob.schedule().isEmpty();
        details.setHeight(Math.max(17, (preview.visible ? footer - 50 : footer - 27) - details.getY()));
        List<Component> lines = new ArrayList<>();
        int detailsAnchor = -1;
        if (mob == null) {
            lines.add(Component.literal(ClientState.selected() == null
                    ? "Choose a mob from Nearby or use Inspect click in the world."
                    : "The selected mob is unloaded or outside the inspection radius.").withColor(WARNING));
            if (!"ok".equals(displayed.status()) && !displayed.message().isBlank()) {
                lines.add(Component.literal(displayed.message()).withColor(MUTED));
            }
        } else {
            describeMovement(mob, lines);
            describeTerrain(mob, lines);
            describeVillager(mob, lines);
            if (mob.allay() != null) {
                lines.add(Component.empty());
                describeAllay(mob.allay(), lines);
            }
            if (mob.horse() != null) {
                lines.add(Component.empty());
                detailsAnchor = lines.size();
                describeHorse(mob, lines);
            }
            if (!mob.notes().isEmpty()) {
                lines.add(Component.empty());
                for (String note : mob.notes()) lines.add(Component.literal(note).withColor(MUTED));
            }
            if (mob.trades() != null) {
                lines.add(Component.empty());
                detailsAnchor = lines.size();
                describeTrades(mob.trades(), lines);
            }
        }
        tradeButton.visible = mob != null && mob.trades() != null;
        details.setLines(lines, detailsAnchor);
    }

    private void updateHorseMateButton(MobView selected) {
        horseMateButton.visible = selected != null && selected.horse() != null;
        UUID primary = horseMateButton.visible ? selected.id() : null;
        if (!java.util.Objects.equals(primaryHorse, primary)) horseMate = null;
        primaryHorse = primary;
        if (primary == null || selected.age() < 0) {
            horseCandidates = List.of();
        } else {
            horseCandidates = displayed.mobs().stream()
                    .filter(mob -> mob.horse() != null && mob.age() >= 0 && !mob.id().equals(primary))
                    .sorted(Comparator.comparing(MobView::name, String.CASE_INSENSITIVE_ORDER).thenComparing(MobView::id))
                    .toList();
        }
        MobView mate = currentHorseMate();
        String text = mate != null ? "Mate " + (horseCandidates.indexOf(mate) + 1) + "/" + horseCandidates.size() + " · " + mate.name()
                : horseCandidates.isEmpty() ? "No mate reported" : "Choose mate";
        horseMateButton.setMessage(Component.literal(fit(text, horseMateButton.getWidth() - 10)));
        String tip = mate == null ? "Click to cycle nearby adult horses. Shift-click goes back."
                : mate.name() + " at " + coords(mate.position()) + ". Click to cycle, or Shift-click to go back.";
        horseMateButton.setTooltip(Tooltip.create(Component.literal(tip)));
    }

    private MobView currentHorseMate() {
        return horseCandidates.stream().filter(mob -> mob.id().equals(horseMate)).findFirst().orElse(null);
    }

    private void cycleHorseMate() {
        if (horseCandidates.isEmpty()) return;
        MobView mate = currentHorseMate();
        int current = mate == null ? 0 : horseCandidates.indexOf(mate) + 1;
        int next = Math.floorMod(current + (hasShiftDown() ? -1 : 1), horseCandidates.size() + 1);
        horseMate = next == 0 ? null : horseCandidates.get(next - 1).id();
        updateDetails();
        details.scrollToAnchor();
    }

    private void describeHorse(MobView mob, List<Component> lines) {
        HorseView horse = mob.horse();
        heading(lines, "Horse breeding");
        lines.add(Component.literal(String.format(Locale.ROOT, "Base health %.1f HP · speed %.3f · jump %.3f",
                horse.baseHealth(), horse.baseSpeed(), horse.baseJump())));
        lines.add(horseReadiness(mob));
        MobView mate = currentHorseMate();
        if (mate == null) {
            if (mob.age() >= 0) lines.add(Component.literal(horseMate != null
                    ? "The chosen horse is outside the current observations."
                    : "Choose a nearby adult horse to see potential foal stats.").withColor(MUTED));
            return;
        }
        lines.add(Component.empty());
        heading(lines, "Pair with " + mate.name());
        lines.add(Component.literal("Mate position  " + coords(mate.position())).withColor(MUTED));
        HorseView other = mate.horse();
        lines.add(Component.literal(String.format(Locale.ROOT, "Base health %.1f HP · speed %.3f · jump %.3f",
                other.baseHealth(), other.baseSpeed(), other.baseJump())));
        lines.add(horseReadiness(mate));
        lines.add(Component.literal("Estimated foal range and chance of exceeding the higher parent stat").withColor(MUTED));
        var breeding = HorseBreeding.compare(horse, other);
        describeOffspringStat(lines, "Health", breeding.health(), "%.1f", " HP");
        describeOffspringStat(lines, "Speed", breeding.speed(), "%.3f", "");
        describeOffspringStat(lines, "Jump", breeding.jump(), "%.3f", "");
    }

    private static Component horseReadiness(MobView mob) {
        HorseView horse = mob.horse();
        List<String> blockers = new ArrayList<>();
        if (mob.age() < 0) blockers.add("foal");
        if (mob.age() > 0) blockers.add("cooldown " + duration(mob.age()));
        if (!horse.tamed()) blockers.add("untamed");
        if (!horse.fullHealth()) blockers.add("needs full health");
        if (horse.mounted()) blockers.add("mounted");
        if (horse.loveTicks() <= 0 && mob.age() == 0) blockers.add("needs breeding food");
        return blockers.isEmpty()
                ? Component.literal("Ready to breed · in love for " + duration(horse.loveTicks()) + " more").withColor(0xA7F3BA)
                : Component.literal("Waiting · " + String.join(" · ", blockers)).withColor(WARNING);
    }

    private static void describeOffspringStat(List<Component> lines, String label, HorseBreeding.Prediction stat,
            String format, String unit) {
        String range = String.format(Locale.ROOT, format + "–" + format, stat.minimum(), stat.maximum());
        double chance = 100 * stat.chanceAboveBetterParent();
        String odds = chance > 0 && chance < 0.1 ? "<0.1%" : String.format(Locale.ROOT, "%.1f%%", chance);
        lines.add(Component.literal(label + " " + range + unit + " · " + odds));
    }

    private void describeAllay(AllayView allay, List<Component> lines) {
        heading(lines, "Allay duplication");
        String state = allay.cooldownTicks() > 0 ? "Cooldown " + duration(allay.cooldownTicks())
                : !allay.canDuplicate() ? "Duplication unavailable" : !allay.dancing() ? "Waiting for a dance"
                : "Ready to duplicate";
        lines.add(Component.literal((allay.dancing() ? "Dancing" : "Idle") + " · " + state)
                .withColor(allay.dancing() && allay.canDuplicate() ? 0xA7F3BA : MUTED));
        lines.add(Component.literal("Use an amethyst shard on a dancing allay when duplication is ready.").withColor(MUTED));
        lines.add(Component.literal("Outpost cages and mansion jail rooms can contain allays from world generation.").withColor(MUTED));
    }

    private void describeMovement(MobView mob, List<Component> lines) {
        heading(lines, "Movement");
        lines.add(Component.literal(mob.intent().isBlank() ? "No active movement target" : mob.intent()));
        if (mob.target() != null) lines.add(Component.literal("Target  " + coords(mob.target())).withColor(0xF59AF4));
        lines.add(Component.literal(mob.path().isEmpty() ? "No active route"
                : "Live route  " + Math.max(0, mob.path().size() - mob.pathIndex()) + " nodes remaining"));
        lines.add(Component.literal("Position  " + coords(mob.position())).withColor(MUTED));
        String age = mob.age() < 0 ? " · matures in " + (-(long) mob.age() + 19) / 20 + "s"
                : mob.age() > 0 ? " · breeding cooldown " + ((long) mob.age() + 19) / 20 + "s" : "";
        lines.add(Component.literal(String.format(Locale.ROOT, "Health  %.1f / %.1f%s", mob.health(), mob.maxHealth(), age)));
    }

    private void describeTerrain(MobView mob, List<Component> lines) {
        lines.add(Component.empty());
        heading(lines, "Terrain estimate");
        if (!"ground".equals(mob.navigation())) {
            lines.add(Component.literal("Terrain scans are available for ground navigation.").withColor(MUTED));
            return;
        }
        AreaScan scan = displayed.scan();
        if (scan == null || !mob.id().equals(scan.mob())) {
            lines.add(Component.literal("Scan terrain around this mob or compare with nearby fence gates open.").withColor(MUTED));
            return;
        }
        lines.add(Component.literal(scan.connected() + " connected surfaces · " + scan.radius() + "-block scan"));
        if ("open_gates".equals(scan.mode())) {
            if (!scan.complete()) {
                lines.add(Component.literal("Comparing…").withColor(WARNING));
            } else if (scan.comparisonAvailable()) {
                lines.add(Component.literal("+" + scan.additional() + " with gates open · "
                        + scan.gates() + " newly passable gates").withColor(0x68E5F8));
            } else {
                lines.add(Component.literal("Gate comparison unavailable").withColor(WARNING));
            }
        } else if (!scan.complete()) {
            lines.add(Component.literal("Scanning…").withColor(WARNING));
        }
        if (scan.complete() && scan.truncated()) {
            lines.add(Component.literal("Some terrain is unknown or outside the scan.").withColor(WARNING));
        }
        if (!scan.note().isBlank()) lines.add(Component.literal(scan.note()).withColor(MUTED));
        lines.add(Component.literal("Rescan after changing gates, paths, or trenches.").withColor(MUTED));
    }

    private void describeVillager(MobView mob, List<Component> lines) {
        if (!"villager".equals(mob.category())) return;
        lines.add(Component.empty());
        heading(lines, "Villager");
        lines.add(Component.literal("Activity  " + titleCase(mob.activity())));
        lines.add(Component.literal("Carried food points  " + mob.inventoryFoodUnits()
                + " · " + (mob.sleeping() ? "Sleeping" : "Awake")));
        lines.add(Component.literal("Individual breeding check  " + (mob.canBreed() ? "Passed" : "Waiting")));
        if (mob.bell() != null) {
            lines.add(Component.literal("Meeting bell  " + coords(mob.bell().center()) + " · "
                    + Math.round(mob.bell().hearingRadius()) + "-block nominal hearing range").withColor(MUTED));
        }
        if (!mob.destinations().isEmpty()) {
            lines.add(Component.empty());
            heading(lines, "Remembered destinations");
            for (Destination destination : mob.destinations()) {
                String dim = destination.dimension().equals(displayed.dimension()) ? "" : " · " + destination.dimension();
                lines.add(Component.literal(titleCase(destination.kind()) + "  "
                        + destination.x() + ", " + destination.y() + ", " + destination.z() + dim));
            }
        }
        if (!mob.schedule().isEmpty()) {
            lines.add(Component.empty());
            heading(lines, "Schedule preview");
            String activity = scheduled(mob.schedule());
            lines.add(Component.literal(clock(previewTick) + "  " + titleCase(activity)));
            String kind = switch (shortId(activity)) {
                case "rest" -> "home";
                case "work" -> "work";
                case "meet" -> "meeting";
                default -> "";
            };
            if (!kind.isEmpty()) {
                mob.destinations().stream().filter(destination -> kind.equals(destination.kind())).findFirst().ifPresent(destination ->
                        lines.add(Component.literal("Current " + kind + " assignment  " + destination.x()
                                + ", " + destination.y() + ", " + destination.z())));
            }
            lines.add(Component.literal("Hourly schedule sample. Live events can interrupt it.").withColor(MUTED));
        }
    }

    private void describeTrades(TradeListing trades, List<Component> lines) {
        heading(lines, "Trades");
        lines.add(Component.literal("Level " + trades.level() + " · " + trades.experience() + " experience"));
        if (trades.offers().isEmpty()) {
            lines.add(Component.literal(trades.generated() ? "This villager has no stored offers."
                    : "The game hasn't generated offers for this villager yet.").withColor(MUTED));
            return;
        }
        lines.add(Component.literal("Base prices. Demand and player discounts can change the trading screen price.")
                .withColor(MUTED));
        for (TradeOffer offer : trades.offers()) {
            lines.add(Component.empty());
            MutableComponent row = Component.literal("• ").append(tradeItem(offer.first()));
            if (offer.second() != null) row.append(Component.literal(" + ").withColor(MUTED)).append(tradeItem(offer.second()));
            row.append(Component.literal(" → ").withColor(MUTED)).append(tradeItem(offer.result()).withColor(0xA7F3BA));
            lines.add(row);
            String stock = offer.outOfStock() ? "Out of stock" : (offer.maxUses() - offer.uses()) + " remaining";
            lines.add(Component.literal(stock + " · " + offer.uses() + "/" + offer.maxUses() + " used")
                    .withColor(offer.outOfStock() ? WARNING : MUTED));
        }
        if (trades.truncated()) lines.add(Component.literal("Additional offers were omitted from this sample.").withColor(WARNING));
    }

    private static MutableComponent tradeItem(TradeItem item) {
        ResourceLocation id = ResourceLocation.tryParse(item.item());
        Component name = id == null ? Component.literal(item.item())
                : BuiltInRegistries.ITEM.getOptional(id).map(Item::getDescription)
                        .orElseGet(() -> Component.literal(item.item()));
        MutableComponent label = Component.literal(item.count() + " × ").append(name);
        if (!item.detail().isBlank()) label.append(Component.literal(" (" + item.detail() + ")").withColor(MUTED));
        return label;
    }

    private String scheduled(List<ScheduleEntry> entries) {
        String activity = entries.getLast().activity();
        int latest = -1;
        for (ScheduleEntry entry : entries) {
            if (entry.tick() <= previewTick && entry.tick() > latest) {
                activity = entry.activity();
                latest = entry.tick();
            }
        }
        return activity;
    }

    private void heading(List<Component> lines, String title) {
        lines.add(Component.literal(title).withStyle(ChatFormatting.BOLD));
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Use vanilla in-world texture, with the world and overlays still visible around it.
        graphics.fill(left - 1, top - 1, left + panelWidth + 1, bottom + 1, 0xDD111111);
        renderMenuBackground(graphics, left, top, panelWidth, bottom - top);
        graphics.drawString(font, getTitle(), innerLeft(), top + 9, WHITE);
        String status = !ClientState.enabled ? "Inspection off"
                : !ObservatoryNetwork.canQuery() ? "Server unavailable"
                : ClientState.isFresh() ? "Live · " + snapshotAge() : titleCase(ClientState.statusLabel());
        drawRight(graphics, status, innerRight(), top + 9, ClientState.isFresh() && ClientState.enabled ? MUTED : WARNING);
        if (nearby != null) renderNearbyHeader(graphics, mouseX, mouseY);
        if (details != null) renderInspectorHeader(graphics);
        if (overlays != null) renderOverlayLegend(graphics);
        if (tab == Tab.NEARBY) {
            String hint = ClientState.inspect ? "Click a mob in the world" : ClientModEvents.INSPECT.getTranslatedKeyMessage().getString() + " • Inspect click";
            graphics.drawString(font, fit(hint, innerWidth() - 156), innerLeft(), footer + 6, MUTED);
        }
    }

    private void renderNearbyHeader(GuiGraphics graphics, int mouseX, int mouseY) {
        int count = nearby.children().size();
        int total = displayed.mobs().size();
        String summary = count == total ? total + " reported" : count + " of " + total + " reported";
        int y = contentTop + 24;
        graphics.drawString(font, summary, innerLeft(), y, MUTED);
        if (mouseX >= innerLeft() && mouseX <= innerLeft() + font.width(summary) && mouseY >= y && mouseY < y + 10
                && !displayed.message().isBlank()) {
            setTooltipForNextRenderPass(Component.literal(displayed.message()));
        }
    }

    private void renderInspectorHeader(GuiGraphics graphics) {
        MobView mob = ClientState.selectedView();
        if (mob == null) return;
        Category kind = Category.fromId(mob.category());
        graphics.renderItem(kind.icon(), innerLeft(), contentTop + 2);
        int actionRoom = tradeButton.visible ? tradeButton.getWidth() + GAP
                : horseMateButton.visible ? horseMateButton.getWidth() + GAP : 0;
        int available = innerWidth() - 23 - actionRoom;
        graphics.drawString(font, fit(mob.name(), available), innerLeft() + 22, contentTop, WHITE);
        String subtitle = typeName(mob) + (mob.profession().isBlank() ? "" : " · " + titleCase(mob.profession()));
        graphics.drawString(font, fit(subtitle, available), innerLeft() + 22, contentTop + 11, MUTED);
        if (ClientState.scanPending()) {
            String queued = "open_gates".equals(ClientState.scanMode()) ? "Sending comparison…" : "Sending scan…";
            graphics.drawString(font, fit(queued, innerWidth() - 164), innerLeft() + 94, footer + 6, WARNING);
        }
    }

    private void renderOverlayLegend(GuiGraphics graphics) {
        int room = innerWidth() - 80;
        int x = legend(graphics, innerLeft(), footer + 6, "Connected", 0x5BDE91, room);
        x = legend(graphics, x, footer + 6, "Gates open", 0x68E5F8, innerLeft() + room - x);
        x = legend(graphics, x, footer + 6, "Blocked", 0xF48173, innerLeft() + room - x);
        legend(graphics, x, footer + 6, "Unknown", WARNING, innerLeft() + room - x);
    }

    private int legend(GuiGraphics graphics, int x, int y, String name, int color, int room) {
        int width = font.width(name) + 14;
        if (width <= room) {
            graphics.fill(x, y + 1, x + 6, y + 7, color | 0xFF000000);
            graphics.drawString(font, name, x + 9, y, MUTED);
        }
        return x + width;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void removed() {
        ClientPreferences.save();
        super.removed();
    }

    private int innerLeft() { return left + 8; }
    private int innerRight() { return left + panelWidth - 8; }
    private int innerWidth() { return panelWidth - 16; }
    private String fit(String value, int available) { return font.plainSubstrByWidth(value, Math.max(0, available)); }
    private void drawRight(GuiGraphics graphics, String value, int x, int y, int color) {
        graphics.drawString(font, value, x - font.width(value), y, color);
    }
    private static String typeName(MobView mob) {
        return Component.translatableWithFallback("entity." + mob.type().replace(':', '.'), titleCase(mob.type())).getString();
    }
    private static String shortId(String value) {
        int namespace = value.indexOf(':');
        return namespace < 0 ? value : value.substring(namespace + 1);
    }
    private static String coords(Point point) {
        return (int) Math.floor(point.x()) + ", " + (int) Math.floor(point.y()) + ", " + (int) Math.floor(point.z());
    }
    private static String titleCase(String key) {
        String name = shortId(key).toLowerCase(Locale.ROOT).replace('_', ' ');
        return name.isBlank() ? "Unknown" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
    private static String lowerTitle(Tab tab) { return titleCase(tab.name()); }
    private static String clock(int tick) {
        int minutes = Math.floorMod(tick + 6000, 24000) * 60 / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }
    private static String snapshotAge() {
        long age = ClientState.ageMillis();
        return age < 1000 ? "just now" : age / 1000 + "s ago";
    }

    private static String duration(long ticks) {
        long seconds = ticks / 20;
        return seconds < 60 ? seconds + "s" : seconds / 60 + "m " + seconds % 60 + "s";
    }

    private enum Tab { NEARBY, INSPECTOR, OVERLAYS, WORLD, ROUTES }

    private enum RouteDisplay { TRAIL, HEATMAP, OFF }

    private enum Category {
        ALL("all", "All mobs"), VILLAGER("villager", "Villagers"), LIVESTOCK("livestock", "Livestock"),
        HOSTILE("hostile", "Hostiles"), OTHER("other", "Other mobs");
        final String id;
        final Component label;
        Category(String id, String name) { this.id = id; this.label = Component.literal(name); }
        Component label() { return label; }
        ItemStack icon() {
            return new ItemStack(switch (this) {
                case VILLAGER -> Items.EMERALD;
                case LIVESTOCK -> Items.WHEAT;
                case HOSTILE -> Items.ROTTEN_FLESH;
                default -> Items.COMPASS;
            });
        }
        static Category fromId(String id) {
            for (Category value : values()) if (value.id.equals(id)) return value;
            return OTHER;
        }
    }

    private record ToggleBinding(CycleButton<Boolean> button, BooleanSupplier getter) {}

    private final class MobList extends ObjectSelectionList<MobRow> {
        MobList(int y, int height) {
            super(ObservatoryScreen.this.minecraft, innerWidth(), Math.max(16, height), y, 26);
            setX(innerLeft());
            centerListVertically = false;
        }
        @Override public int getRowWidth() { return getWidth() - 24; }
        @Override protected int getScrollbarPosition() { return getRight() - 7; }
        void update(List<MobView> mobs, boolean resetScroll) {
            Map<UUID, MobRow> old = new HashMap<>();
            for (MobRow entry : children()) old.put(entry.mob.id(), entry);
            List<MobRow> next = new ArrayList<>(mobs.size());
            UUID selected = getSelected() == null ? ClientState.selected() : getSelected().mob.id();
            for (MobView mob : mobs) {
                MobRow entry = old.get(mob.id());
                if (entry == null) entry = new MobRow(mob);
                entry.mob = mob;
                next.add(entry);
            }
            if (getFocused() != null && !next.contains(getFocused())) setFocused(null);
            replaceEntries(next);
            next.stream().filter(entry -> entry.mob.id().equals(selected)).findFirst().ifPresent(this::setSelected);
            if (resetScroll) setScrollAmount(0);
            else clampScrollAmount();
        }
        @Override
        protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
            if (!children().isEmpty()) return;
            boolean ready = "ok".equals(displayed.status());
            String message = ready ? "No reported mobs match this filter." : displayed.message();
            if (message.isBlank()) message = "Waiting for nearby mobs…";
            int y = getY() + 8;
            int center = getX() + getWidth() / 2;
            for (FormattedCharSequence line : font.split(Component.literal(message), getWidth() - 12)) {
                if (y + 9 > getBottom()) return;
                graphics.drawCenteredString(font, line, center, y, MUTED);
                y += 11;
            }
            if (ready && y + 11 <= getBottom()) {
                String hint = displayed.mobs().isEmpty() ? "Move closer to a mob or increase the overlay radius."
                        : "Try a different category or search.";
                graphics.drawCenteredString(font, fit(hint, getWidth() - 12), center, y + 2, MUTED);
            }
        }
        @Override
        public boolean keyPressed(int key, int scanCode, int modifiers) {
            if (inspectButton.active && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE)) {
                inspectHighlighted();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }
    }

    private final class MobRow extends ObjectSelectionList.Entry<MobRow> {
        private MobView mob;
        private final ItemStack icon;
        MobRow(MobView mob) {
            this.mob = mob;
            icon = Category.fromId(mob.category()).icon();
        }
        @Override public Component getNarration() {
            return Component.literal(mob.name() + ", " + typeName(mob) + ". Press Enter to inspect.");
        }
        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && nearby.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            graphics.renderItem(icon, x + 1, y + 3);
            boolean pinned = ClientState.pinned().contains(mob.id());
            graphics.drawString(font, fit(mob.name() + (pinned ? "  •  Pinned" : ""), width - 24), x + 22, y + 2, WHITE);
            String info = typeName(mob) + " · " + (mob.target() != null ? "Has target" : mob.path().isEmpty() ? "No active route" : "Following route");
            graphics.drawString(font, fit(info, width - 24), x + 22, y + 13, MUTED);
        }
    }

    private final class OverlayList extends ContainerObjectSelectionList<OverlayRow> {
        OverlayList(int y, int height) {
            super(ObservatoryScreen.this.minecraft, innerWidth(), Math.max(16, height), y, 24);
            setX(innerLeft());
            centerListVertically = false;
        }
        @Override public int getRowWidth() { return getWidth() - 24; }
        @Override protected int getScrollbarPosition() { return getRight() - 7; }
        void add(AbstractWidget... widgets) { addEntry(new OverlayRow(List.of(widgets))); }
    }

    private static final class OverlayRow extends ContainerObjectSelectionList.Entry<OverlayRow> {
        private final List<AbstractWidget> widgets;
        OverlayRow(List<AbstractWidget> widgets) { this.widgets = widgets; }
        @Override public List<? extends GuiEventListener> children() { return widgets; }
        @Override public List<? extends NarratableEntry> narratables() { return widgets; }
        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            int widgetX = x - 2;
            for (AbstractWidget widget : widgets) {
                widget.setPosition(widgetX, y);
                widget.render(graphics, mouseX, mouseY, partialTick);
                widgetX += widget.getWidth() + GAP;
            }
        }
    }

    private final class DetailPane extends AbstractScrollWidget {
        private List<FormattedCharSequence> lines = List.of();
        private Component narration = Component.empty();
        private int anchor;
        DetailPane(int y, String narration) { super(innerLeft(), y, innerWidth() - 8, 30, Component.literal(narration)); }
        void scrollToTop() { setScrollAmount(0); }
        void scrollToAnchor() { setScrollAmount(anchor); }
        void setLines(List<Component> content) {
            setLines(content, -1);
        }
        void setLines(List<Component> content, int anchorLine) {
            List<FormattedCharSequence> formatted = new ArrayList<>();
            anchor = 0;
            for (int index = 0; index < content.size(); index++) {
                if (index == anchorLine) anchor = formatted.size() * 12;
                Component line = content.get(index);
                if (line.getString().isEmpty()) formatted.add(FormattedCharSequence.EMPTY);
                else formatted.addAll(font.split(line, getWidth() - totalInnerPadding()));
            }
            lines = List.copyOf(formatted);
            narration = Component.literal(String.join(". ", content.stream().map(Component::getString)
                    .filter(value -> !value.isBlank()).toList()));
            setScrollAmount(scrollAmount());
        }
        @Override protected int getInnerHeight() { return lines.size() * 12; }
        @Override protected double scrollRate() { return 24; }
        @Override protected boolean scrollbarVisible() { return getHeight() > 32 && super.scrollbarVisible(); }
        @Override protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int y = getY() + innerPadding();
            for (FormattedCharSequence line : lines) {
                if (withinContentAreaTopBottom(y, y + 12)) graphics.drawString(font, line, getX() + innerPadding(), y, WHITE, false);
                y += 12;
            }
        }
        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
            output.add(NarratedElementType.HINT, narration);
        }
    }

    private final class WorldHeightSlider extends AbstractSliderButton {
        WorldHeightSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), 0.5);
        }

        void syncLayer() {
            active = worldDraft != WorldLayer.STRUCTURES;
            int limit = limit();
            value = (selectedWorldOffset() + limit) / (2.0 * limit);
            updateMessage();
            setTooltip(Tooltip.create(Component.literal(switch (worldDraft) {
                case GOLEM_SPAWN -> "Vertical offset from the selected villager's feet.";
                case SPAWNER -> "Vertical offset from the nearest monster spawner.";
                case STRUCTURES -> "Structure borders are collected at all heights.";
                default -> "Vertical offset from your feet when you scan.";
            })));
        }

        void adjust(int blocks) {
            if (!active) return;
            int limit = limit();
            int offset = Math.clamp(selectedWorldOffset() + blocks, -limit, limit);
            value = (offset + limit) / (2.0 * limit);
            applyValue();
            updateMessage();
        }

        @Override protected void updateMessage() {
            int offset = selectedWorldOffset();
            setMessage(Component.literal(active ? "Y " + (offset > 0 ? "+" : "") + offset : "All heights"));
        }

        @Override protected void applyValue() {
            if (!active) return;
            int limit = limit();
            int offset = (int) Math.round(value * 2 * limit) - limit;
            if (offset == selectedWorldOffset()) return;
            if (worldDraft == WorldLayer.GOLEM_SPAWN) golemDraftOffset = offset;
            else if (worldDraft == WorldLayer.SPAWNER) spawnerDraftOffset = offset;
            else worldDraftOffset = offset;
            updateWorldDetails();
            updateWorldActions();
        }

        private int limit() {
            return worldDraft == WorldLayer.GOLEM_SPAWN
                    ? InspectionLimits.GOLEM_VERTICAL_RANGE : InspectionLimits.MAX_WORLD_OFFSET;
        }
    }

    private final class PreviewSlider extends AbstractSliderButton {
        PreviewSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), previewTick / 23999.0);
            updateMessage();
            setTooltip(Tooltip.create(Component.literal("Preview scheduled activity without advancing world time.")));
        }
        @Override protected void updateMessage() { setMessage(Component.literal("Schedule preview  " + clock(previewTick))); }
        @Override protected void applyValue() {
            previewTick = (int) Math.round(value * 23999);
            updateDetails();
        }
    }

    private final class RouteSlider extends AbstractSliderButton {
        RouteSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.literal("Recording timeline"), 1);
            setTooltip(Tooltip.create(Component.literal("Drag to review a sampled position. The right edge follows the latest sample.")));
        }

        void sync(RouteHistory route) {
            int count = route.samples().size();
            active = count > 1;
            int index = routeSampleIndex(count);
            value = active ? (double) index / (count - 1) : 1;
            if (count == 0) {
                setMessage(Component.literal("Recording timeline"));
            } else {
                String label = ClientState.routePlaybackIndex < 0 ? "Latest" : "Sample " + (index + 1);
                setMessage(Component.literal(label + " · " + duration(route.samples().get(index).tick())));
            }
        }

        @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
            int count = ClientState.routeHistory().samples().size();
            int current = routeSampleIndex(count);
            boolean handled = super.keyPressed(key, scanCode, modifiers);
            if (handled && active && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT)) {
                int step = key == GLFW.GLFW_KEY_LEFT ? -1 : 1;
                selectSample(Math.clamp(current + step, 0, count - 1), count);
                sync(ClientState.routeHistory());
            }
            return handled;
        }

        @Override protected void updateMessage() { sync(ClientState.routeHistory()); }

        @Override protected void applyValue() {
            int count = ClientState.routeHistory().samples().size();
            if (count > 1) selectSample((int) Math.round(value * (count - 1)), count);
        }

        private void selectSample(int index, int count) {
            int playback = index == count - 1 ? -1 : index;
            if (ClientState.routePlaybackIndex == playback) return;
            ClientState.routePlaybackIndex = playback;
            updateRoutes();
        }
    }

    private static final class OpacitySlider extends AbstractSliderButton {
        OpacitySlider(int width) {
            super(0, 0, width, BUTTON_HEIGHT, Component.empty(), (ClientState.opacity - 0.1) / 0.9);
            updateMessage();
        }
        @Override protected void updateMessage() {
            setMessage(Component.literal("Overlay opacity  " + Math.round(ClientState.opacity * 100) + "%"));
        }
        @Override protected void applyValue() { ClientState.opacity = (float) (0.1 + 0.9 * value); }
    }
}
