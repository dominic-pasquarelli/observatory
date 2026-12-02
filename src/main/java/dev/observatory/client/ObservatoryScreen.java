package dev.observatory.client;

import static dev.observatory.client.PanelText.angerColor;
import static dev.observatory.client.PanelText.angerLabel;
import static dev.observatory.client.PanelText.categoryFromId;
import static dev.observatory.client.PanelText.clock;
import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.duration;
import static dev.observatory.client.PanelText.tabName;
import static dev.observatory.client.PanelText.targetName;
import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.api.ClientDisplay.Overlay;
import dev.observatory.api.ClientDisplay.RouteDisplay;
import dev.observatory.api.ClientDisplay.Scope;
import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.RowList;
import dev.observatory.client.gui.WidgetRowList;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.RouteHistory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** In-world inspector using the same widgets and textures as Minecraft menus. */
public final class ObservatoryScreen extends Screen {
    private static final int WHITE = 0xFFFFFF;
    private static final int MUTED = 0xB8B8B8;
    private static final int WARNING = 0xFFCE74;
    private static final int ACCENT = 0x69DDC8;
    private static final int GAP = 5;
    private static final int BUTTON_HEIGHT = 20;
    private static final Tooltip TERRAIN_HELP = Tooltip.create(
            Component.literal("Estimate connected walking surfaces around the selected mob."));
    private static final Tooltip GATES_HELP = Tooltip.create(
            Component.literal("Show the additional surfaces that opening nearby fence gates could connect."));
    private Tab tab;
    private boolean chooseWorldLayer;
    private boolean closing;
    private WorldLayer worldDraft;
    private int shownWorldOffset;
    private int shownPreviewTick;
    private UUID shownHorseMate;
    private UUID shownSelection;
    private int shownRoutePlayback;
    private NearbyCategory shownCategory;
    private String shownSearch;
    private CycleButton<NearbyCategory> categoryButton;
    private EditBox searchField;
    private WorldHeightSlider worldHeight;
    private CycleButton<RouteDisplay> routeDisplayButton;
    private CycleButton<Boolean> scopeButton;
    private CycleButton<Integer> radiusButton;
    private OpacitySlider opacitySlider;
    private int left, top, panelWidth, bottom, contentTop, footer;
    private Snapshot displayed;
    private MobList nearby;
    private DetailPane details;
    private DetailPane worldDetails;
    private DetailPane routeDetails;
    private WidgetRowList overlays;
    private PreviewSlider preview;
    private RouteSlider routeSlider;
    private Button exportButton;
    private Button inspectButton, pinButton, terrainButton, gatesButton, tradeButton;
    private Button horseMateButton;
    private List<MobView> horseCandidates = List.of();
    private Button worldScanButton, worldClearButton;
    private Button routeStartButton, routeStopButton, routeClearButton;
    private boolean displayedWorldPending, displayedWorldFresh;
    private RouteHistory.Status displayedRouteStatus;
    private boolean displayedRouteFresh;
    private EnclosureList enclosureList;
    private Button enclosureScanButton, enclosureClearButton, highlightPairButton, enclosureInspectButton;
    private IconButton enclosureLocateButton;
    private final List<Button> pairingGoalButtons = new ArrayList<>();
    private HorsePairing.Goal shownPairingGoal;
    private HorsePairing.Pair recommendedPair;
    private EnclosureView displayedEnclosure;
    private boolean displayedEnclosurePending;
    private final List<ToggleBinding> toggles = new ArrayList<>();
    private final Map<AbstractWidget, Tooltip> serverOverlays = new LinkedHashMap<>();

    public ObservatoryScreen() {
        this(false);
    }

    public ObservatoryScreen(boolean showEnclosure) {
        super(Component.literal("Observatory"));
        ClientPanel.opened(showEnclosure);
    }

    @Override
    protected void init() {
        tab = ClientPanel.tab();
        chooseWorldLayer = ClientPanel.worldChooserOpen();
        worldDraft = ClientPanel.worldLayer();
        shownWorldOffset = ClientPanel.worldOffset();
        shownPreviewTick = ClientPanel.previewTick();
        shownHorseMate = ClientPanel.horseMate();
        shownSelection = ClientState.selected();
        shownPairingGoal = ClientPanel.pairingGoal();
        shownCategory = ClientPanel.category();
        shownSearch = ClientPanel.search();
        shownRoutePlayback = ClientState.routePlaybackIndex;
        panelWidth = Math.min(width - 12, 432);
        left = (width - panelWidth) / 2;
        int panelHeight = Math.min(height - 12, 338);
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        contentTop = top + 49;
        footer = bottom - 26;
        nearby = null;
        categoryButton = null;
        searchField = null;
        worldHeight = null;
        routeDisplayButton = null;
        scopeButton = null;
        radiusButton = null;
        opacitySlider = null;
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
        enclosureList = null;
        displayedEnclosure = null;
        displayedEnclosurePending = false;
        recommendedPair = null;
        exportButton = null;
        pairingGoalButtons.clear();
        toggles.clear();
        serverOverlays.clear();

        addExportButton();
        addTabs();

        switch (tab) {
            case NEARBY -> initNearby();
            case INSPECTOR -> initInspector();
            case OVERLAYS -> initOverlays();
            case WORLD -> {
                if (chooseWorldLayer) initWorldChooser();
                else initWorld();
            }
            case ROUTES -> initRoutes();
            case ENCLOSURE -> initEnclosure();
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> closePanel())
                .bounds(innerRight() - 72, footer, 72, BUTTON_HEIGHT).build());
        refresh();
    }

    private void addExportButton() {
        Component label = Component.translatable("observatory_debug.export.button");
        int x = innerLeft() + font.width(getTitle()) + 10;
        int buttonWidth = Math.max(font.width(label), font.width(Component.translatable("observatory_debug.export.saving"))) + 16;
        if (x + buttonWidth + 10 > innerRight() - font.width("Server data · Waiting")) return;
        exportButton = addRenderableWidget(Button.builder(label, button -> ClientSnapshotExport.request())
                .bounds(x, top + 3, buttonWidth, 18).build());
        exportButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.export.tooltip")));
    }

    private void addTabs() {
        Tab[] tabs = Tab.values();
        int labelSpace = 0;
        for (Tab value : tabs) labelSpace += font.width(tabName(value)) + IconButton.LABEL_PADDING;
        int gap = innerWidth() >= labelSpace + (tabs.length - 1) * GAP ? GAP : 3;
        int available = innerWidth() - (tabs.length - 1) * gap;
        boolean icons = available >= labelSpace + tabs.length * IconButton.ICON_SPACE;
        int needed = labelSpace + (icons ? tabs.length * IconButton.ICON_SPACE : 0);
        int spare = Math.max(0, available - needed);
        int x = innerLeft();
        int allocated = 0;
        for (Tab value : tabs) {
            String name = tabName(value);
            int minimum = font.width(name) + IconButton.LABEL_PADDING + (icons ? IconButton.ICON_SPACE : 0);
            int width = available >= needed
                    ? minimum + spare / tabs.length + (value.ordinal() < spare % tabs.length ? 1 : 0)
                    : (allocated + minimum) * available / needed - allocated * available / needed;
            Button button = addRenderableWidget(new IconButton(name, PanelIcons.tab(value), x, top + 23, width,
                    () -> openTab(value), tab == value, icons));
            button.setTooltip(Tooltip.create(Component.literal(name)));
            button.active = tab != value;
            allocated += minimum;
            x += width + gap;
        }
    }

    private void openTab(Tab target) { ClientPanel.changeTab(target); }

    private void initNearby() {
        int categoryWidth = Math.min(108, innerWidth() / 2);
        categoryButton = addRenderableWidget(CycleButton.builder(PanelText::categoryLabel).withValues(NearbyCategory.values())
                .withInitialValue(ClientPanel.category()).displayOnlyValue()
                .create(innerLeft(), contentTop, categoryWidth, BUTTON_HEIGHT, Component.literal("Mob category"),
                        (button, selected) -> ClientPanel.setFilter(selected, ClientPanel.search())));
        int x = innerLeft() + categoryWidth + GAP;
        searchField = addRenderableWidget(new EditBox(font, x, contentTop, innerRight() - x, BUTTON_HEIGHT,
                Component.literal("Search nearby mobs")));
        searchField.setMaxLength(64);
        searchField.setHint(Component.literal("Search name or type"));
        searchField.setValue(ClientPanel.search());
        searchField.setResponder(value -> ClientPanel.setFilter(ClientPanel.category(), value));
        int listTop = contentTop + 37;
        nearby = addRenderableWidget(new MobList(listTop, footer - listTop - 4));
        inspectButton = addRenderableWidget(button("Inspect", innerRight() - 150, footer, 72, this::inspectHighlighted));
        var pick = addRenderableWidget(new IconButton("Pick in world", Items.SPYGLASS, innerLeft(), footer, 111,
                this::pickInWorld, false));
        pick.setTooltip(Tooltip.create(Component.literal("Click a mob or fence in the world")));
    }

    private void pickInWorld() {
        ClientPanel.pickInWorld();
    }

    private void initInspector() {
        int detailTop = contentTop + 24;
        details = addRenderableWidget(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Mob details")));
        tradeButton = addRenderableWidget(button("Trades", innerRight() - 64, contentTop, 64, ClientPanel::showTrades));
        tradeButton.setTooltip(Tooltip.create(Component.literal("Jump to the villager's stored trade offers.")));
        int mateWidth = Math.min(136, innerWidth() / 2);
        horseMateButton = addRenderableWidget(button("Choose mate", innerRight() - mateWidth, contentTop,
                mateWidth, this::cycleHorseMate));
        preview = addRenderableWidget(new PreviewSlider(innerLeft(), footer - 46, innerWidth()));
        int half = (innerWidth() - GAP) / 2;
        terrainButton = addRenderableWidget(button("Scan terrain", innerLeft(), footer - 23, half,
                () -> startScan(false)));
        gatesButton = addRenderableWidget(button("Compare open gates", innerLeft() + half + GAP, footer - 23,
                innerWidth() - half - GAP, () -> startScan(true)));
        pinButton = addRenderableWidget(button("Pin mob", innerLeft(), footer, 88, ClientState::togglePin));
        pinButton.setTooltip(Tooltip.create(Component.literal("Keep this mob's overlays visible in selected and pinned scope.")));
    }

    private void initOverlays() {
        overlays = addRenderableWidget(new WidgetRowList(minecraft, innerLeft(), contentTop, innerWidth(), footer - contentTop - 4));
        int half = (overlays.getRowWidth() - GAP) / 2;
        overlays.add(toggle("Inspection", () -> ClientState.enabled, ClientState::setEnabled, half),
                toggle("Inspect click", () -> ClientState.inspect, ClientState::setInspect, half));
        scopeButton = CycleButton.booleanBuilder(Component.literal("All nearby"),
                Component.literal("Selected + pinned")).displayOnlyValue().withInitialValue(ClientState.showAll)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Overlay scope"),
                        (widget, value) -> ClientState.setOverlayScope(value ? Scope.ALL_NEARBY : Scope.SELECTED_AND_PINNED));
        radiusButton = CycleButton.builder((Integer value) -> Component.literal(value + " blocks"))
                .withValues(16, 32, 48, 64).withInitialValue(ClientState.radius)
                .create(0, 0, half, BUTTON_HEIGHT, Component.literal("Radius"), (widget, value) -> ClientState.setRadius(value));
        overlays.add(scopeButton, radiusButton);
        var movement = toggle("Move targets", () -> ClientState.intents, value -> ClientState.setOverlay(Overlay.MOVE_TARGETS, value), half);
        movement.setTooltip(Tooltip.create(Component.literal("Magenta dashes lead to the intended movement block.")));
        var attacks = toggle("Attack targets", () -> ClientState.attackTargets, value -> ClientState.setOverlay(Overlay.ATTACK_TARGETS, value), half);
        attacks.setTooltip(Tooltip.create(Component.literal("Orange-red lines lead to the mob's active attack target.")));
        addServerOverlays(movement, attacks);
        addServerOverlays(toggle("Live paths", () -> ClientState.paths, value -> ClientState.setOverlay(Overlay.PATHS, value), half),
                toggle("Assignments", () -> ClientState.destinations, value -> ClientState.setOverlay(Overlay.ASSIGNMENTS, value), half));
        var terrain = toggle("Terrain", () -> ClientState.terrain, value -> ClientState.setOverlay(Overlay.TERRAIN, value), half);
        terrain.setTooltip(Tooltip.create(Component.literal("Green shows connected surfaces. Cyan shows added surfaces with gates open. Red marks blocked terrain. Amber marks unknown terrain.")));
        var extent = toggle("Scan extent", () -> ClientState.curtains, value -> ClientState.setOverlay(Overlay.SCAN_EXTENT, value), half);
        extent.setTooltip(Tooltip.create(Component.literal("Blue vertical lines mark the scan limit.")));
        addServerOverlays(terrain, extent);
        var bell = toggle("Bell range", () -> ClientState.bellRange, value -> ClientState.setOverlay(Overlay.BELL_RANGE, value), half);
        bell.setTooltip(Tooltip.create(Component.literal("Outline the nominal hearing range of the selected villager's confirmed meeting bell.")));
        addServerOverlays(toggle("POI markers", () -> ClientState.pois, value -> ClientState.setOverlay(Overlay.POIS, value), half), bell);
        opacitySlider = new OpacitySlider(overlays.getRowWidth());
        overlays.add(opacitySlider);
    }

    private void addServerOverlays(AbstractWidget... widgets) {
        for (AbstractWidget widget : widgets) serverOverlays.put(widget, widget.getTooltip());
        overlays.add(widgets);
    }

    private void initWorld() {
        int stepWidth = 20;
        int controlWidth = innerWidth() - 3 * GAP - 2 * stepWidth;
        int layerWidth = controlWidth / 2;
        int stepX = innerLeft() + layerWidth + GAP;
        WorldHeightSlider height = new WorldHeightSlider(stepX + stepWidth + GAP,
                contentTop, controlWidth - layerWidth);
        worldHeight = height;
        var lower = button("−", stepX, contentTop, stepWidth, () -> height.adjust(-1));
        var raise = button("+", innerRight() - stepWidth, contentTop, stepWidth, () -> height.adjust(1));
        Runnable syncHeight = () -> {
            height.syncLayer();
            lower.active = height.active;
            raise.active = height.active;
        };
        var layer = addRenderableWidget(new IconButton(WorldLegendText.layerName(worldDraft).getString(), PanelIcons.worldLayer(worldDraft),
                innerLeft(), contentTop, layerWidth, () -> ClientPanel.setWorldChooser(true), false));
        layer.setTooltip(Tooltip.create(Component.literal("Choose a world layer")));
        lower.setTooltip(Tooltip.create(Component.literal("Lower the sample by one block.")));
        addRenderableWidget(lower);
        addRenderableWidget(height);
        raise.setTooltip(Tooltip.create(Component.literal("Raise the sample by one block.")));
        addRenderableWidget(raise);
        syncHeight.run();

        int detailTop = contentTop + 24;
        worldDetails = addRenderableWidget(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Heatmap details")));
        worldDetails.setHeight(Math.max(1, footer - detailTop - GAP));

        int actionWidth = (innerWidth() - 2 * GAP - 72) / 2;
        worldScanButton = addRenderableWidget(button("Scan area", innerLeft(), footer, actionWidth, this::scanWorld));
        updateWorldScanTooltip();
        worldClearButton = addRenderableWidget(button("Clear", innerLeft() + actionWidth + GAP, footer,
                actionWidth, this::clearWorldScan));
        worldClearButton.setTooltip(Tooltip.create(Component.literal("Hide the current World overlay.")));
    }

    private void initWorldChooser() {
        int half = (innerWidth() - GAP) / 2;
        addWorldChoices(innerLeft(), half, WorldLayer.HOSTILE_SPAWN, WorldLayer.SPAWNER,
                WorldLayer.GUARDIAN_SPAWN, WorldLayer.PILLAGER_SPAWN, WorldLayer.PASSIVE_SPAWN, WorldLayer.GOLEM_SPAWN);
        addWorldChoices(innerLeft() + half + GAP, innerWidth() - half - GAP, WorldLayer.STRUCTURES,
                WorldLayer.CHUNKS, WorldLayer.BLOCK_LIGHT, WorldLayer.SKY_LIGHT, WorldLayer.SLIME_CHUNKS);
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), button -> openTab(Tab.WORLD))
                .bounds(innerLeft(), footer, 72, BUTTON_HEIGHT).build());
    }

    private void addWorldChoices(int x, int width, WorldLayer... layers) {
        int y = contentTop + 13;
        for (WorldLayer layer : layers) {
            addRenderableWidget(new IconButton(WorldLegendText.layerName(layer).getString(), PanelIcons.worldLayer(layer),
                    x, y, width, () -> {
                        ClientPanel.changeWorldLayer(layer);
                        openTab(Tab.WORLD);
                    }, worldDraft == layer));
            y += BUTTON_HEIGHT + 2;
        }
    }

    private void initEnclosure() {
        int goalWidth = (innerWidth() - 3 * GAP) / HorsePairing.Goal.values().length;
        for (HorsePairing.Goal goal : HorsePairing.Goal.values()) {
            var goalButton = new IconButton(titleCase(goal.name()), PanelIcons.goal(goal),
                    innerLeft() + goal.ordinal() * (goalWidth + GAP), contentTop + 16, goalWidth,
                    () -> choosePairingGoal(goal), false);
            goalButton.setTooltip(Tooltip.create(Component.literal("Prioritize " + titleCase(goal.name()).toLowerCase(Locale.ROOT))));
            pairingGoalButtons.add(addRenderableWidget(goalButton));
        }
        int highlightWidth = 99;
        highlightPairButton = addRenderableWidget(button("Highlight pair", innerRight() - highlightWidth,
                contentTop + 40, highlightWidth, this::togglePairHighlight));
        highlightPairButton.setTooltip(Tooltip.create(Component.literal("Outline these two horses in the world")));

        int listTop = contentTop + 64;
        enclosureList = addRenderableWidget(new EnclosureList(listTop, footer - listTop - 4));
        int actionWidth = (innerWidth() - 72 - 4 * GAP) / 4;
        int actionStep = actionWidth + GAP;
        enclosureScanButton = addRenderableWidget(new IconButton("Pick fence", Items.OAK_FENCE,
                innerLeft(), footer, actionWidth, this::scanEnclosure, false));
        enclosureClearButton = addRenderableWidget(button("Clear", innerLeft() + actionStep,
                footer, actionWidth, ClientState::clearEnclosure));
        enclosureClearButton.setTooltip(Tooltip.create(Component.literal("Hide the enclosure and its markers")));
        enclosureLocateButton = addRenderableWidget(new IconButton("Locate", Items.SPYGLASS,
                innerLeft() + 2 * actionStep, footer, actionWidth, this::toggleEnclosureLocation, false));
        enclosureLocateButton.setTooltip(Tooltip.create(Component.literal("Show or hide the selected animal's marker")));
        enclosureInspectButton = addRenderableWidget(button("Inspect", innerLeft() + 3 * actionStep,
                footer, actionWidth, this::inspectEnclosureAnimal));
        enclosureInspectButton.setTooltip(Tooltip.create(Component.literal("Inspect the selected animal")));
    }

    private void scanEnclosure() {
        if (ClientState.hasEnclosureAnchor()) {
            ClientState.refreshEnclosure();
        } else {
            pickInWorld();
        }
    }

    private void choosePairingGoal(HorsePairing.Goal goal) {
        ClientPanel.setPairingGoal(goal);
        updatePairRecommendation();
        updateEnclosureActions();
    }

    private void updatePairRecommendation() {
        shownPairingGoal = ClientPanel.pairingGoal();
        recommendedPair = ClientPanel.rankedPairs(displayedEnclosure).stream().findFirst().orElse(null);
    }

    private void togglePairHighlight() {
        if (recommendedPair == null) return;
        ClientPanel.setRecommendedPairHighlighted(
                !ClientState.pairHighlighted(recommendedPair.first().id(), recommendedPair.second().id()));
        updateEnclosureActions();
    }

    private void inspectEnclosureAnimal() { ClientPanel.inspectHighlightedAnimal(); }

    private void toggleEnclosureLocation() {
        ClientPanel.locateHighlightedAnimal();
        updateEnclosureActions();
    }

    private void updateEnclosure() {
        EnclosureView enclosure = ClientState.snapshot().enclosure();
        boolean pending = ClientState.enclosurePending();
        if (!Objects.equals(displayedEnclosure, enclosure) || displayedEnclosurePending != pending) {
            displayedEnclosure = enclosure;
            displayedEnclosurePending = pending;
            enclosureList.update(enclosure != null && enclosure.status() == EnclosureStatus.CLOSED
                    ? enclosure.animals() : List.of());
            updatePairRecommendation();
        }
        if (shownPairingGoal != ClientPanel.pairingGoal()) updatePairRecommendation();
        enclosureList.updateSelection();
        updateEnclosureActions();
    }

    private void updateEnclosureActions() {
        boolean available = ClientState.serverToolsAvailable();
        boolean closed = displayedEnclosure != null && displayedEnclosure.status() == EnclosureStatus.CLOSED;
        boolean fresh = ClientState.isFresh() && !displayedEnclosurePending;
        boolean hasTwoHorses = closed && displayedEnclosure.animals().stream()
                .filter(animal -> animal.horse() != null).limit(2).count() == 2;
        for (HorsePairing.Goal goal : HorsePairing.Goal.values()) {
            Button button = pairingGoalButtons.get(goal.ordinal());
            button.visible = hasTwoHorses;
            button.active = fresh && goal != ClientPanel.pairingGoal();
            if (button instanceof IconButton iconButton) iconButton.setMarked(goal == ClientPanel.pairingGoal());
        }
        highlightPairButton.visible = recommendedPair != null;
        highlightPairButton.active = fresh && available && recommendedPair != null;
        boolean highlighted = recommendedPair != null
                && ClientState.pairHighlighted(recommendedPair.first().id(), recommendedPair.second().id());
        highlightPairButton.setMessage(Component.literal(highlighted ? "Hide pair" : "Highlight pair"));
        enclosureScanButton.active = available && !displayedEnclosurePending;
        enclosureScanButton.setMessage(Component.literal(ClientState.hasEnclosureAnchor() ? "Rescan" : "Pick fence"));
        enclosureScanButton.setTooltip(Tooltip.create(Component.literal(!available ? ClientState.serverToolsRestriction()
                : ClientState.hasEnclosureAnchor() ? "Scan this enclosure again" : "Return to the world to click a fence")));
        enclosureClearButton.active = ClientState.hasEnclosureAnchor();
        enclosureInspectButton.active = closed && fresh && enclosureList.getSelected() != null;
        enclosureLocateButton.active = available && enclosureInspectButton.active;
        EnclosureRow selected = enclosureList.getSelected();
        boolean located = selected != null && selected.animal.id().equals(ClientState.locatedEnclosureAnimal());
        String markerLabel = font.width("Hide marker") + IconButton.LABEL_PADDING <= enclosureLocateButton.getWidth()
                ? "Hide marker" : "Hide";
        enclosureLocateButton.setMessage(Component.literal(located ? markerLabel : "Locate"));
        enclosureLocateButton.setMarked(located);
    }

    private void initRoutes() {
        int modeWidth = 84;
        routeSlider = addRenderableWidget(new RouteSlider(innerLeft(), contentTop, innerWidth() - modeWidth - GAP));
        routeDisplayButton = addRenderableWidget(CycleButton.builder((RouteDisplay value) -> Component.literal(titleCase(value.name())))
                .withValues(RouteDisplay.values()).withInitialValue(routeDisplay()).displayOnlyValue()
                .create(innerRight() - modeWidth, contentTop, modeWidth, BUTTON_HEIGHT, Component.literal("Recorded route display"),
                        (button, value) -> {
                            ClientState.setRouteDisplay(value);
                            updateRoutes();
                        }));
        routeDisplayButton.setTooltip(Tooltip.create(Component.literal("Choose a trail, a visit heatmap, or no recorded route overlay.")));

        int detailTop = contentTop + 24;
        routeDetails = addRenderableWidget(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Route recording details")));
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

    private static RouteDisplay routeDisplay() {
        return !ClientState.routeTrace ? RouteDisplay.OFF
                : ClientState.routeHeatmap ? RouteDisplay.HEATMAP : RouteDisplay.TRAIL;
    }

    private void updateRoutes() {
        shownRoutePlayback = ClientState.routePlaybackIndex;
        routeDisplayButton.setValue(routeDisplay());
        RouteHistory route = ClientState.routeHistory();
        MobView selected = ClientState.selectedView();
        displayedRouteStatus = route.status();
        displayedRouteFresh = ClientState.isFresh();
        boolean recording = displayedRouteStatus == RouteHistory.Status.RECORDING;
        boolean empty = displayedRouteStatus == RouteHistory.Status.EMPTY;
        routeStartButton.active = !recording && selected != null && displayedRouteFresh;
        routeStartButton.setMessage(Component.literal(empty || recording ? "Record" : "Replace"));
        routeStartButton.setTooltip(Tooltip.create(Component.literal(empty ? "Capture positions from the selected mob."
                : "Start a recording for the selected mob and replace this capture.")));
        routeStopButton.active = recording;
        routeClearButton.active = !empty;
        routeSlider.sync(route);
        Snapshot snapshot = ClientState.snapshot();
        routeDetails.setLines(RouteText.details(new RouteText.Input(route, selected, displayedRouteFresh,
                ClientState.routePlaybackIndex, ClientState.routeTrace, ClientState.routeHeatmap, snapshot.mobs(),
                snapshot.message())));
    }

    private void scanWorld() {
        if (!ClientPanel.scanWorldDraft()) return;
        worldDetails.scrollToTop();
        updateWorldDetails();
    }

    private void clearWorldScan() {
        ClientState.clearWorldScan();
        worldDetails.scrollToTop();
        updateWorldDetails();
    }

    private int selectedWorldOffset() { return ClientPanel.worldOffset(); }

    private boolean hasGolemTarget() {
        MobView selected = ClientState.selectedView();
        return ClientState.isFresh() && selected != null && "villager".equals(selected.category());
    }

    private void updateWorldDetails() {
        shownWorldOffset = ClientPanel.worldOffset();
        displayedWorldPending = ClientState.worldScanPending();
        displayedWorldFresh = ClientState.isFresh();
        MobView selected = ClientState.selectedView();
        String golemVillager = hasGolemTarget() && selected != null ? selected.name() : null;
        worldDetails.setLines(WorldLegendText.details(new WorldLegendText.Input(ClientState.clientOnly(),
                ClientState.serverToolsRestriction(), displayed, ClientState.worldLayer, ClientState.worldOffset,
                worldDraft, selectedWorldOffset(), displayedWorldPending, displayedWorldFresh, golemVillager)));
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
        ClientState.scanTerrain(openGates);
    }

    private void inspectHighlighted() { ClientPanel.inspectHighlightedMob(); }

    @Override
    public void tick() {
        if (tab != ClientPanel.tab() || chooseWorldLayer != ClientPanel.worldChooserOpen()
                || tab == Tab.WORLD && worldDraft != ClientPanel.worldLayer()) {
            rebuildWidgets();
        }
        refresh();
    }

    private void refresh() {
        Snapshot snapshot = ClientState.snapshot();
        boolean serverTools = ClientState.serverToolsAvailable();
        Tooltip restriction = serverTools ? null : Tooltip.create(Component.literal(ClientState.serverToolsRestriction()));
        boolean newSnapshot = snapshot != displayed;
        if (worldHeight != null && shownWorldOffset != ClientPanel.worldOffset()) worldHeight.syncLayer();
        if (newSnapshot) {
            displayed = snapshot;
            if (nearby != null) updateNearby(false);
            if (details != null) updateDetails();
            if (worldDetails != null) updateWorldDetails();
        }
        if (nearby != null) {
            if (!Objects.equals(shownSearch, ClientPanel.search()) || shownCategory != ClientPanel.category()) {
                shownSearch = ClientPanel.search();
                shownCategory = ClientPanel.category();
                categoryButton.setValue(shownCategory);
                if (!searchField.getValue().equals(shownSearch)) searchField.setValue(shownSearch);
                updateNearby(true);
            }
            nearby.updateSelection();
        }
        if (routeDetails != null && (newSnapshot || displayedRouteStatus != ClientState.routeHistory().status()
                || displayedRouteFresh != ClientState.isFresh() || shownRoutePlayback != ClientState.routePlaybackIndex
                || routeDisplayButton.getValue() != routeDisplay())) {
            updateRoutes();
        }
        if (exportButton != null) {
            boolean saving = ClientSnapshotExport.writing();
            exportButton.active = ClientState.enabled && ClientState.isFresh() && !saving;
            exportButton.setMessage(Component.translatable(saving
                    ? "observatory_debug.export.saving" : "observatory_debug.export.button"));
        }
        if (inspectButton != null) inspectButton.active = nearby.getSelected() != null && ClientState.isFresh();
        if (details != null) {
            if (shownPreviewTick != ClientPanel.previewTick() || !Objects.equals(shownHorseMate, ClientPanel.horseMate())
                    || !Objects.equals(shownSelection, ClientState.selected())) {
                updateDetails();
            }
            if (ClientPanel.takeInspectorAnchor()) details.scrollToAnchor();
            MobView mob = ClientState.selectedView();
            UUID selection = ClientState.selected();
            pinButton.active = selection != null;
            boolean pinned = selection != null && ClientState.pinned().contains(selection);
            pinButton.setMessage(Component.literal(pinned ? "Unpin mob" : "Pin mob"));
            boolean canScan = mob != null && "ground".equals(mob.navigation())
                    && serverTools && ClientState.isFresh();
            terrainButton.active = canScan;
            gatesButton.active = canScan;
            terrainButton.setTooltip(serverTools ? TERRAIN_HELP : restriction);
            gatesButton.setTooltip(serverTools ? GATES_HELP : restriction);
            horseMateButton.active = horseMateButton.visible && !horseCandidates.isEmpty() && ClientState.isFresh();
        }
        if (worldDetails != null) {
            if (ClientState.worldScanPending() != displayedWorldPending || ClientState.isFresh() != displayedWorldFresh
                    || shownWorldOffset != ClientPanel.worldOffset()) {
                updateWorldDetails();
            }
            updateWorldActions();
        }
        if (enclosureList != null) updateEnclosure();
        if (overlays != null) {
            scopeButton.setValue(ClientState.showAll);
            radiusButton.setValue(ClientState.radius);
            opacitySlider.syncValue();
        }
        serverOverlays.forEach((widget, tooltip) -> {
            widget.active = serverTools;
            widget.setTooltip(serverTools ? tooltip : restriction);
        });
        for (ToggleBinding toggle : toggles) {
            boolean value = toggle.getter.getAsBoolean();
            if (toggle.button.getValue() != value) toggle.button.setValue(value);
        }
    }

    private void updateWorldActions() {
        worldScanButton.active = ClientState.serverToolsAvailable()
                && (worldDraft != WorldLayer.GOLEM_SPAWN || hasGolemTarget());
        updateWorldScanTooltip();
        boolean sameLayer = ClientState.worldLayer == worldDraft && ClientState.worldOffset == selectedWorldOffset();
        worldScanButton.setMessage(Component.literal(sameLayer ? "Refresh" : "Scan area"));
        worldClearButton.active = ClientState.worldLayer != WorldLayer.NONE;
    }

    private void updateWorldScanTooltip() {
        worldScanButton.setTooltip(Tooltip.create(Component.literal(!ClientState.serverToolsAvailable()
                ? ClientState.serverToolsRestriction() : switch (worldDraft) {
            case GOLEM_SPAWN -> "Sample around the selected villager.";
            case SPAWNER -> "Find the nearest loaded monster spawner and sample around it.";
            default -> "Sample around your position.";
        })));
    }

    private void updateNearby(boolean resetScroll) {
        if (nearby != null) nearby.update(ClientPanel.matchingMobs(ClientState.snapshot().mobs()), resetScroll);
    }

    private void updateDetails() {
        shownHorseMate = ClientPanel.horseMate();
        shownSelection = ClientState.selected();
        shownPreviewTick = ClientPanel.previewTick();
        preview.syncTick();
        MobView mob = ClientState.selectedView();
        updateHorseMateButton(mob);
        preview.visible = mob != null && !mob.schedule().isEmpty();
        details.setHeight(Math.max(17, (preview.visible ? footer - 50 : footer - 27) - details.getY()));
        var detail = InspectorText.details(new InspectorText.Input(displayed, mob, ClientState.selected() != null,
                ClientState.serverToolsAvailable(), ClientPanel.schedulePreview(mob), currentHorseMate(),
                ClientPanel.horseMate() != null, InspectorText::registryItemName));
        tradeButton.visible = mob != null && mob.trades() != null;
        details.setLines(detail.lines(), detail.anchor());
    }

    private void updateHorseMateButton(MobView selected) {
        horseMateButton.visible = selected != null && selected.horse() != null;
        horseCandidates = ClientPanel.horseMateCandidates(selected, displayed.mobs());
        MobView mate = currentHorseMate();
        String text = mate != null ? "Mate " + (horseCandidates.indexOf(mate) + 1) + "/" + horseCandidates.size() + " · " + mate.name()
                : horseCandidates.isEmpty() ? "No mate reported" : "Choose mate";
        horseMateButton.setMessage(Component.literal(fit(text, horseMateButton.getWidth() - 10)));
        String tip = mate == null ? "Click to cycle nearby adult horses. Shift-click goes back."
                : mate.name() + " at " + coords(mate.position()) + ". Click to cycle, or Shift-click to go back.";
        horseMateButton.setTooltip(Tooltip.create(Component.literal(tip)));
    }

    private MobView currentHorseMate() {
        UUID mate = ClientPanel.horseMate();
        return horseCandidates.stream().filter(mob -> mob.id().equals(mate)).findFirst().orElse(null);
    }

    private void cycleHorseMate() {
        if (horseCandidates.isEmpty()) return;
        MobView mate = currentHorseMate();
        int current = mate == null ? 0 : horseCandidates.indexOf(mate) + 1;
        int next = Math.floorMod(current + (hasShiftDown() ? -1 : 1), horseCandidates.size() + 1);
        if (!ClientPanel.setHorseMate(next == 0 ? null : horseCandidates.get(next - 1).id())) return;
        updateDetails();
        details.scrollToAnchor();
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Use vanilla in-world texture, with the world and overlays still visible around it.
        graphics.fill(left - 1, top - 1, left + panelWidth + 1, bottom + 1, 0xDD111111);
        renderMenuBackground(graphics, left, top, panelWidth, bottom - top);
        graphics.drawString(font, getTitle(), innerLeft(), top + 9, WHITE);
        String status = ClientState.sessionLabel() + " · " + (!ClientState.enabled ? "Paused"
                : ClientState.isFresh() ? "Live" : titleCase(ClientState.statusLabel()));
        drawRight(graphics, status, innerRight(), top + 9, ClientState.isFresh() && ClientState.enabled ? MUTED : WARNING);
        if (ClientState.clientOnly() && mouseY >= top + 7 && mouseY < top + 20
                && mouseX >= innerRight() - font.width(status) && mouseX <= innerRight()) {
            setTooltipForNextRenderPass(Component.literal("Shows mobs your client is tracking. "
                    + ClientState.serverToolsRestriction()));
        }
        if (chooseWorldLayer) {
            int half = (innerWidth() - GAP) / 2;
            graphics.drawString(font, "Spawning", innerLeft(), contentTop, MUTED);
            graphics.drawString(font, "World data", innerLeft() + half + GAP, contentTop, MUTED);
        }
        if (nearby != null) renderNearbyHeader(graphics, mouseX, mouseY);
        if (details != null) renderInspectorHeader(graphics);
        if (overlays != null) renderOverlayLegend(graphics);
        if (enclosureList != null) renderEnclosureHeader(graphics, mouseX, mouseY);
    }

    private void renderEnclosureHeader(GuiGraphics graphics, int mouseX, int mouseY) {
        boolean hasView = displayedEnclosure != null;
        boolean closed = hasView && displayedEnclosure.status() == EnclosureStatus.CLOSED;
        String title;
        if (displayedEnclosurePending) title = "Scanning enclosure…";
        else if (closed) {
            int count = displayedEnclosure.totalAnimals();
            String countLabel = count > displayedEnclosure.animals().size() ? count + "+" : Integer.toString(count);
            title = countLabel + (count == 1 ? " animal" : " animals") + " · Closed enclosure";
        } else if (hasView) {
            title = switch (displayedEnclosure.status()) {
                case SCANNING -> "Scanning enclosure…";
                case OPEN -> "Open enclosure";
                case UNKNOWN -> "Boundary unavailable";
                case AMBIGUOUS -> "Multiple enclosed sides";
                case CLOSED -> "Closed enclosure";
            };
        } else title = ClientState.clientOnly() ? ClientState.serverToolsRestriction() : "Pick a fence to inspect an enclosure";
        graphics.drawString(font, fit(title, innerWidth()), innerLeft(), contentTop, closed ? ACCENT : WHITE);
        if (hasView && !displayedEnclosure.note().isBlank() && mouseX >= innerLeft() && mouseX <= innerRight()
                && mouseY >= contentTop && mouseY < contentTop + 12) {
            setTooltipForNextRenderPass(Component.literal(displayedEnclosure.note()));
        }
        if (recommendedPair == null) {
            if (closed && displayedEnclosure.animals().stream().anyMatch(animal -> animal.horse() != null)) {
                graphics.drawString(font, fit("Choose two healthy, tamed adult horses", innerWidth()), innerLeft(),
                        contentTop + 44, MUTED);
            } else if (hasView && !closed && !displayedEnclosurePending && !displayedEnclosure.note().isBlank()) {
                drawEnclosureNote(graphics, displayedEnclosure.note());
            }
            return;
        }
        HorsePairing.Pair pair = recommendedPair;
        int room = innerWidth() - highlightPairButton.getWidth() - GAP;
        graphics.drawString(font, fit(pair.first().name() + " + " + pair.second().name(), room),
                innerLeft(), contentTop + 42, WHITE);
        String readiness = pair.ready() ? "Ready to breed"
                : pair.first().horse().loveTicks() > 0 ? "Feed " + pair.second().name()
                : pair.second().horse().loveTicks() > 0 ? "Feed " + pair.first().name() : "Feed both horses";
        var prediction = pair.prediction();
        String expected = switch (ClientPanel.pairingGoal()) {
            case HEALTH -> String.format(Locale.ROOT, "%.1f HP", prediction.health().expected());
            case SPEED -> String.format(Locale.ROOT, "%.3f speed", prediction.speed().expected());
            case JUMP -> String.format(Locale.ROOT, "%.3f jump", prediction.jump().expected());
            case BALANCED -> "Balanced pair";
        };
        graphics.drawString(font, fit(readiness + " · " + expected, room), innerLeft(), contentTop + 53, MUTED);
    }

    private void drawEnclosureNote(GuiGraphics graphics, String text) {
        var lines = font.split(Component.literal(text), innerWidth());
        for (int i = 0; i < Math.min(3, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), innerLeft(), contentTop + 17 + i * 11, MUTED, false);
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
        graphics.renderItem(PanelIcons.mob(mob.type(), categoryFromId(mob.category())), innerLeft(), contentTop + 2);
        int actionRoom = tradeButton.visible ? tradeButton.getWidth() + GAP
                : horseMateButton.visible ? horseMateButton.getWidth() + GAP : 0;
        int available = innerWidth() - 23 - actionRoom;
        graphics.drawString(font, fit(mob.name(), available), innerLeft() + 22, contentTop, WHITE);
        String subtitle = typeName(mob.type()) + (mob.profession().isBlank() ? "" : " · " + titleCase(mob.profession()));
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
    public void onClose() {
        if (chooseWorldLayer) openTab(Tab.WORLD);
        else closePanel();
    }

    void closePanel() { closing = true; }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        // The frame has drained GUI mouse movement before Minecraft grabs the cursor again.
        if (closing && minecraft != null && minecraft.screen == this) super.onClose();
    }

    @Override
    public void removed() {
        ClientPanel.closed();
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

    private record ToggleBinding(CycleButton<Boolean> button, BooleanSupplier getter) {}

    private final class MobList extends RowList<MobRow> {
        MobList(int y, int height) {
            super(ObservatoryScreen.this.minecraft, innerLeft(), y, innerWidth(), height);
        }
        @Override protected Object keyOf(MobRow row) { return row.mob.id(); }
        @Override protected void onChosen(MobRow row) { ClientPanel.setNearbyRow(row == null ? null : row.mob.id()); }
        void update(List<MobView> mobs, boolean resetScroll) {
            reconcile(mobs, MobView::id, MobRow::new, (row, mob) -> row.mob = mob);
            updateSelection();
            if (resetScroll) setScrollAmount(0);
            else clampScrollAmount();
        }

        void updateSelection() { showSelected(ClientPanel.highlightedNearby()); }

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
        private long lastClick = -1;
        MobRow(MobView mob) {
            this.mob = mob;
            icon = PanelIcons.mob(mob.type(), categoryFromId(mob.category()));
        }
        @Override public Component getNarration() {
            return Component.literal(mob.name() + ", " + typeName(mob.type()) + ", " + status() + ". Press Enter to inspect.");
        }
        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            long now = Util.getMillis();
            boolean inspect = nearby.getSelected() == this && lastClick >= 0 && now - lastClick < 325;
            lastClick = now;
            nearby.setSelected(this);
            if (inspect && ClientState.isFresh()) inspectHighlighted();
            return true;
        }
        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && nearby.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            graphics.renderItem(icon, x + 1, y + 3);
            boolean pinned = ClientState.pinned().contains(mob.id());
            graphics.drawString(font, fit(mob.name() + (pinned ? "  •  Pinned" : ""), width - 24), x + 22, y + 2, WHITE);
            String info = typeName(mob.type()) + " · " + status();
            int color = mob.warden() != null ? angerColor(mob.warden())
                    : mob.attackTarget() != null ? OverlayRenderer.ATTACK_TARGET_COLOR : MUTED;
            graphics.drawString(font, fit(info, width - 24), x + 22, y + 13, color);
        }
        private String status() {
            String attack = mob.attackTarget() == null ? "" : "Targeting " + targetName(mob.attackTarget());
            if (mob.warden() != null) {
                return angerLabel(mob.warden()) + (attack.isEmpty() ? "" : " · " + attack);
            }
            if (!attack.isEmpty()) return attack;
            if (ClientState.clientOnly()) return coords(mob.position());
            if (mob.targetBlock() != null) return "Move target " + coords(mob.targetBlock());
            return mob.path().isEmpty() ? "No active route" : "Following route";
        }
    }

    private final class EnclosureList extends RowList<EnclosureRow> {
        EnclosureList(int y, int height) {
            super(ObservatoryScreen.this.minecraft, innerLeft(), y, innerWidth(), height);
        }
        @Override protected Object keyOf(EnclosureRow row) { return row.animal.id(); }
        @Override protected void onChosen(EnclosureRow row) { ClientPanel.setAnimalRow(row == null ? null : row.animal.id()); }

        void update(List<EnclosureAnimal> animals) {
            reconcile(animals, EnclosureAnimal::id, EnclosureRow::new, (row, animal) -> row.animal = animal);
            updateSelection();
            clampScrollAmount();
        }

        void updateSelection() { showSelected(ClientPanel.highlightedAnimal()); }

        @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
            if (enclosureInspectButton.active && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
                inspectEnclosureAnimal();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }

        @Override protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
            if (!children().isEmpty()) return;
            String label = displayedEnclosurePending ? "Checking the boundary…"
                    : displayedEnclosure != null && displayedEnclosure.status() == EnclosureStatus.CLOSED ? "No animals inside"
                    : displayedEnclosure == null && ClientState.serverToolsAvailable() ? "Click a fence, wall, or gate" : "";
            if (!label.isBlank()) graphics.drawCenteredString(font, label, getX() + getWidth() / 2, getY() + 9, MUTED);
        }
    }

    private final class EnclosureRow extends ObjectSelectionList.Entry<EnclosureRow> {
        private EnclosureAnimal animal;
        private final ItemStack icon;
        private long lastClick = -1;

        EnclosureRow(EnclosureAnimal animal) {
            this.animal = animal;
            icon = PanelIcons.mob(animal.type(), NearbyCategory.LIVESTOCK);
        }

        @Override public Component getNarration() {
            return Component.literal(animal.name() + ", " + typeName(animal.type()) + ". Press Enter to inspect.");
        }

        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            long now = Util.getMillis();
            boolean inspect = enclosureList.getSelected() == this && lastClick >= 0 && now - lastClick < 325;
            lastClick = now;
            enclosureList.setSelected(this);
            if (inspect && ClientState.isFresh()) inspectEnclosureAnimal();
            return true;
        }

        @Override public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && enclosureList.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            graphics.renderItem(icon, x + 1, y + 3);
            boolean pair = ClientState.isPairHighlighted(animal.id());
            boolean located = animal.id().equals(ClientState.locatedEnclosureAnimal());
            int color = located ? OverlayRenderer.ENCLOSURE_LOCATE_COLOR : pair ? OverlayRenderer.PAIR_HIGHLIGHT_COLOR : WHITE;
            String label = animal.name() + (pair ? " · Pair" : "") + (located ? " · Located" : "");
            graphics.drawString(font, fit(label, width - 24), x + 22, y + 2, color);
            String state = typeName(animal.type());
            HorseView horse = animal.horse();
            if (horse != null) {
                state += animal.age() < 0 ? " · Foal" : animal.age() > 0 ? " · Cooldown"
                        : !horse.tamed() ? " · Untamed" : !horse.fullHealth() ? " · Injured" : horse.mounted() ? " · Mounted"
                        : horse.loveTicks() > 0 ? " · In love" : " · Eligible for breeding";
            }
            graphics.drawString(font, fit(state, width - 24), x + 22, y + 13, MUTED);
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
            ClientPanel.setWorldDraft(worldDraft, offset);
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
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), ClientPanel.previewTick() / 23999.0);
            updateMessage();
            setTooltip(Tooltip.create(Component.literal("Preview scheduled activity without advancing world time.")));
        }
        void syncTick() {
            value = ClientPanel.previewTick() / 23999.0;
            updateMessage();
        }
        @Override protected void updateMessage() {
            setMessage(Component.literal("Schedule preview  " + clock(ClientPanel.previewTick())));
        }
        @Override protected void applyValue() {
            ClientPanel.setSchedulePreviewTick((int) Math.round(value * 23999));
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
            int index = RouteText.sampleIndex(ClientState.routePlaybackIndex, count);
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
            int current = RouteText.sampleIndex(ClientState.routePlaybackIndex, count);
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
            ClientState.setRoutePlayback(playback);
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
        void syncValue() {
            value = (ClientState.opacity - 0.1) / 0.9;
            updateMessage();
        }
        @Override protected void applyValue() { ClientState.setOpacity((float) (0.1 + 0.9 * value)); }
    }
}
