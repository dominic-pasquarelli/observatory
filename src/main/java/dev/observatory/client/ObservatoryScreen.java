package dev.observatory.client;

import dev.observatory.api.ClientDisplay.Overlay;
import dev.observatory.api.ClientDisplay.RouteDisplay;
import dev.observatory.api.ClientDisplay.Scope;
import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.AllayView;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.TradeItem;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.TradeOffer;
import dev.observatory.model.InspectionData.WardenView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.HorseBreeding;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.RouteHistory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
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
import net.minecraft.world.item.SpawnEggItem;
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
    private OverlayList overlays;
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
        addNavigationButton();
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

    private void addNavigationButton() {
        var title = Component.literal("Navigation");
        int x = exportButton == null ? innerLeft() + font.width(getTitle()) + 10 : exportButton.getRight() + GAP;
        int buttonWidth = font.width(title) + 12;
        if (x + buttonWidth + GAP > innerRight() - font.width("Server data · Waiting")) return;
        var navigation = addRenderableWidget(Button.builder(title, button -> NavigationClient.open())
                .bounds(x, top + 3, buttonWidth, 18).build());
        navigation.setTooltip(Tooltip.create(Component.literal("Show shared pins and saved approaches.")));
    }

    private void addTabs() {
        Tab[] tabs = Tab.values();
        int labelSpace = 0;
        for (Tab value : tabs) labelSpace += font.width(lowerTitle(value)) + IconButton.LABEL_PADDING;
        int gap = innerWidth() >= labelSpace + (tabs.length - 1) * GAP ? GAP : 3;
        int available = innerWidth() - (tabs.length - 1) * gap;
        boolean icons = available >= labelSpace + tabs.length * IconButton.ICON_SPACE;
        int needed = labelSpace + (icons ? tabs.length * IconButton.ICON_SPACE : 0);
        int spare = Math.max(0, available - needed);
        int x = innerLeft();
        int allocated = 0;
        for (Tab value : tabs) {
            String name = lowerTitle(value);
            int minimum = font.width(name) + IconButton.LABEL_PADDING + (icons ? IconButton.ICON_SPACE : 0);
            int width = available >= needed
                    ? minimum + spare / tabs.length + (value.ordinal() < spare % tabs.length ? 1 : 0)
                    : (allocated + minimum) * available / needed - allocated * available / needed;
            Button button = addRenderableWidget(new IconButton(name, tabIcon(value), x, top + 23, width,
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
        categoryButton = addRenderableWidget(CycleButton.builder(ObservatoryScreen::categoryLabel).withValues(NearbyCategory.values())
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
        details = addRenderableWidget(new DetailPane(detailTop, "Mob details"));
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
        overlays = addRenderableWidget(new OverlayList(contentTop, footer - contentTop - 4));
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
        var layer = addRenderableWidget(new IconButton(worldLayerLabel(worldDraft).getString(), worldLayerIcon(worldDraft),
                innerLeft(), contentTop, layerWidth, () -> ClientPanel.setWorldChooser(true), false));
        layer.setTooltip(Tooltip.create(Component.literal("Choose a world layer")));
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
            addRenderableWidget(new IconButton(worldLayerLabel(layer).getString(), worldLayerIcon(layer),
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
            var goalButton = new IconButton(titleCase(goal.name()), goalIcon(goal),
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
            if (button instanceof IconButton iconButton) iconButton.marked = goal == ClientPanel.pairingGoal();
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
        enclosureLocateButton.marked = located;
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
        WorldOverlay world = displayed == null ? null : displayed.world();
        if (world != null && world.layer() != ClientState.worldLayer) world = null;
        boolean changes = worldDraft != ClientState.worldLayer || selectedWorldOffset() != ClientState.worldOffset;

        List<Component> lines = new ArrayList<>();
        if (ClientState.clientOnly()) {
            lines.add(Component.literal(ClientState.serverToolsRestriction()).withColor(MUTED));
            worldDetails.setLines(lines);
            return;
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

    private static Item worldLayerIcon(WorldLayer layer) {
        return switch (layer) {
            case HOSTILE_SPAWN -> Items.ROTTEN_FLESH;
            case BLOCK_LIGHT -> Items.TORCH;
            case SKY_LIGHT -> Items.DAYLIGHT_DETECTOR;
            case CHUNKS -> Items.GRASS_BLOCK;
            case SLIME_CHUNKS -> Items.SLIME_BALL;
            case GOLEM_SPAWN -> Items.IRON_INGOT;
            case GUARDIAN_SPAWN -> Items.PRISMARINE_SHARD;
            case PILLAGER_SPAWN -> Items.CROSSBOW;
            case PASSIVE_SPAWN -> Items.WHEAT;
            case SPAWNER -> Items.SPAWNER;
            case STRUCTURES -> Items.CHISELED_STONE_BRICKS;
            case NONE -> Items.MAP;
        };
    }

    private static Item goalIcon(HorsePairing.Goal goal) {
        return switch (goal) {
            case BALANCED -> Items.GOLDEN_CARROT;
            case HEALTH -> Items.GOLDEN_APPLE;
            case SPEED -> Items.SUGAR;
            case JUMP -> Items.RABBIT_FOOT;
        };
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
            if (mob.warden() != null) {
                describeWarden(mob.warden(), lines);
                lines.add(Component.empty());
            }
            describeMovement(mob, lines);
            if (ClientState.serverToolsAvailable()) {
                describeTerrain(mob, lines);
                describeVillager(mob, lines);
            }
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

    private void describeHorse(MobView mob, List<Component> lines) {
        HorseView horse = mob.horse();
        heading(lines, "Horse breeding");
        lines.add(Component.literal(String.format(Locale.ROOT, "Base health %.1f HP · speed %.3f · jump %.3f",
                horse.baseHealth(), horse.baseSpeed(), horse.baseJump())));
        lines.add(horseReadiness(mob));
        MobView mate = currentHorseMate();
        if (mate == null) {
            if (mob.age() >= 0) lines.add(Component.literal(ClientPanel.horseMate() != null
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
        if (ClientState.clientOnly()) {
            heading(lines, "Observed mob");
            lines.add(Component.literal("Position  " + coords(mob.position())).withColor(MUTED));
            lines.add(Component.literal(String.format(Locale.ROOT, "Health  %.1f HP%s", mob.health(),
                    mob.age() < 0 ? " · Young" : "")));
            return;
        }
        heading(lines, "Movement");
        lines.add(Component.literal(mob.intent().isBlank() ? "No active movement target" : mob.intent()));
        if (mob.targetBlock() != null) {
            lines.add(Component.literal("Target block  " + coords(mob.targetBlock())).withColor(OverlayRenderer.MOVE_TARGET_COLOR));
        } else if (mob.target() != null) {
            lines.add(Component.literal("Move target  " + coords(mob.target())).withColor(OverlayRenderer.MOVE_TARGET_COLOR));
        }
        lines.add(Component.literal(mob.path().isEmpty() ? "No active route"
                : "Live route  " + Math.max(0, mob.path().size() - mob.pathIndex()) + " nodes remaining"));
        if (mob.attackTarget() != null) {
            var target = mob.attackTarget();
            lines.add(Component.literal("Attack target  " + targetName(target) + " · " + coords(target.position()))
                    .withColor(OverlayRenderer.ATTACK_TARGET_COLOR));
        } else if (mob.warden() != null || "hostile".equals(mob.category())) {
            lines.add(Component.literal("No active attack target").withColor(MUTED));
        }
        lines.add(Component.literal("Position  " + coords(mob.position())).withColor(MUTED));
        String age = mob.age() < 0 ? " · matures in " + (-(long) mob.age() + 19) / 20 + "s"
                : mob.age() > 0 ? " · breeding cooldown " + ((long) mob.age() + 19) / 20 + "s" : "";
        lines.add(Component.literal(String.format(Locale.ROOT, "Health  %.1f / %.1f%s", mob.health(), mob.maxHealth(), age)));
    }

    private void describeWarden(WardenView warden, List<Component> lines) {
        heading(lines, "Warden anger");
        lines.add(Component.literal(angerLabel(warden) + " · Angry at " + warden.angryThreshold())
                .withColor(angerColor(warden)));
        if (warden.suspect() != null) {
            var suspect = warden.suspect();
            lines.add(Component.literal("Leading suspect  " + targetName(suspect) + " · " + coords(suspect.position())));
        }
        if (warden.disturbance() != null) {
            lines.add(Component.literal("Remembered disturbance  " + coords(warden.disturbance())).withColor(MUTED));
        }
    }

    private static String angerLabel(WardenView warden) {
        return titleCase(warden.state()) + " · Anger " + warden.anger();
    }

    private static int angerColor(WardenView warden) {
        return switch (warden.state()) {
            case "angry" -> OverlayRenderer.ATTACK_TARGET_COLOR;
            case "agitated" -> WARNING;
            default -> MUTED;
        };
    }

    private static String targetName(EntityTarget target) {
        return target.name().isBlank() ? typeName(target.type()) : target.name();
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
        ClientPanel.schedulePreview(mob).ifPresent(schedule -> {
            lines.add(Component.empty());
            heading(lines, "Schedule preview");
            lines.add(Component.literal(clock(schedule.tick()) + "  " + titleCase(schedule.activity())));
            schedule.destination().ifPresent(destination -> lines.add(Component.literal("Current "
                    + destination.kind() + " assignment  " + destination.x() + ", " + destination.y() + ", " + destination.z())));
            lines.add(Component.literal("Hourly schedule sample. Live events can interrupt it.").withColor(MUTED));
        });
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

    private void heading(List<Component> lines, String title) {
        lines.add(Component.literal(title).withStyle(ChatFormatting.BOLD));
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
        graphics.renderItem(mobIcon(mob.type(), categoryFromId(mob.category())), innerLeft(), contentTop + 2);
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
    private static String typeName(MobView mob) {
        return typeName(mob.type());
    }
    private static String typeName(String type) {
        return Component.translatableWithFallback("entity." + type.replace(':', '.'), titleCase(type)).getString();
    }
    private static ItemStack mobIcon(String type, NearbyCategory fallback) {
        if (type.equals("minecraft:villager")) return new ItemStack(Items.EMERALD);
        if (type.equals("minecraft:horse")) return new ItemStack(Items.SADDLE);
        ResourceLocation id = ResourceLocation.tryParse(type);
        var entityType = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        var egg = entityType == null ? null : SpawnEggItem.byId(entityType);
        return egg != null ? new ItemStack(egg) : categoryIcon(fallback);
    }
    private static String shortId(String value) {
        int namespace = value.indexOf(':');
        return namespace < 0 ? value : value.substring(namespace + 1);
    }
    private static String coords(Point point) {
        return (int) Math.floor(point.x()) + ", " + (int) Math.floor(point.y()) + ", " + (int) Math.floor(point.z());
    }
    private static String coords(BlockPoint point) {
        return point.x() + ", " + point.y() + ", " + point.z();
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
    private static String duration(long ticks) {
        long seconds = ticks / 20;
        return seconds < 60 ? seconds + "s" : seconds / 60 + "m " + seconds % 60 + "s";
    }

    private static Item tabIcon(Tab tab) {
        return switch (tab) {
            case NEARBY -> Items.SPYGLASS;
            case INSPECTOR -> Items.BOOK;
            case OVERLAYS -> Items.GLOW_INK_SAC;
            case WORLD -> Items.MAP;
            case ROUTES -> Items.COMPASS;
            case ENCLOSURE -> Items.OAK_FENCE;
        };
    }

    private static Component categoryLabel(NearbyCategory category) {
        return Component.literal(switch (category) {
            case ALL -> "All mobs";
            case VILLAGER -> "Villagers";
            case LIVESTOCK -> "Livestock";
            case HOSTILE -> "Hostiles";
            case OTHER -> "Other mobs";
        });
    }

    private static NearbyCategory categoryFromId(String id) {
        for (NearbyCategory value : NearbyCategory.values()) if (value.name().equalsIgnoreCase(id)) return value;
        return NearbyCategory.OTHER;
    }

    private static ItemStack categoryIcon(NearbyCategory category) {
        return new ItemStack(switch (category) {
            case VILLAGER -> Items.EMERALD;
            case LIVESTOCK -> Items.WHEAT;
            case HOSTILE -> Items.ROTTEN_FLESH;
            default -> Items.COMPASS;
        });
    }

    private record ToggleBinding(CycleButton<Boolean> button, BooleanSupplier getter) {}

    /** Uses the native button texture, sound and narration while reserving space for an item icon. */
    private static final class IconButton extends Button {
        private static final int ICON_SIZE = 12;
        private static final int ICON_GAP = 4;
        private static final int ICON_SPACE = ICON_SIZE + ICON_GAP;
        private static final int LABEL_PADDING = 4;
        private final ItemStack icon;
        private final boolean showIcon;
        private boolean marked;

        IconButton(String name, Item item, int x, int y, int width, Runnable action, boolean marked) {
            this(name, item, x, y, width, action, marked, true);
        }

        IconButton(String name, Item item, int x, int y, int width, Runnable action, boolean marked, boolean showIcon) {
            super(x, y, width, BUTTON_HEIGHT, Component.literal(name), button -> action.run(), DEFAULT_NARRATION);
            icon = new ItemStack(item);
            this.marked = marked;
            this.showIcon = showIcon;
        }

        @Override public void renderString(GuiGraphics graphics, Font font, int color) {
            int labelWidth = font.width(getMessage());
            if (showIcon && ICON_SPACE + labelWidth + LABEL_PADDING <= getWidth()) {
                int x = getX() + (getWidth() - ICON_SPACE - labelWidth) / 2;
                int y = getY() + (getHeight() - ICON_SIZE) / 2;
                graphics.pose().pushPose();
                graphics.pose().translate(x, y, 0);
                graphics.pose().scale(0.75F, 0.75F, 1.0F);
                graphics.renderItem(icon, 0, 0);
                graphics.pose().popPose();
                graphics.drawString(font, getMessage(), x + ICON_SPACE, getY() + (getHeight() - 8) / 2, color);
            } else {
                super.renderString(graphics, font, color);
            }
            if (marked) graphics.fill(getX() + 2, getBottom() - 3, getRight() - 2, getBottom() - 2, 0xFF69DDC8);
        }
    }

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
            for (MobView mob : mobs) {
                MobRow entry = old.get(mob.id());
                if (entry == null) entry = new MobRow(mob);
                entry.mob = mob;
                next.add(entry);
            }
            if (getFocused() != null && !next.contains(getFocused())) setFocused(null);
            replaceEntries(next);
            updateSelection();
            if (resetScroll) setScrollAmount(0);
            else clampScrollAmount();
        }
        @Override public void setSelected(MobRow row) {
            super.setSelected(row);
            ClientPanel.setNearbyRow(row == null ? null : row.mob.id());
        }

        void updateSelection() {
            UUID id = ClientPanel.highlightedNearby();
            MobRow current = getSelected();
            if (current != null && children().contains(current) && current.mob.id().equals(id)) return;
            super.setSelected(id == null ? null : children().stream().filter(row -> row.mob.id().equals(id)).findFirst().orElse(null));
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
        private long lastClick = -1;
        MobRow(MobView mob) {
            this.mob = mob;
            icon = mobIcon(mob.type(), categoryFromId(mob.category()));
        }
        @Override public Component getNarration() {
            return Component.literal(mob.name() + ", " + typeName(mob) + ", " + status() + ". Press Enter to inspect.");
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
            String info = typeName(mob) + " · " + status();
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

    private final class EnclosureList extends ObjectSelectionList<EnclosureRow> {
        EnclosureList(int y, int height) {
            super(ObservatoryScreen.this.minecraft, innerWidth(), Math.max(16, height), y, 26);
            setX(innerLeft());
            centerListVertically = false;
        }
        @Override public int getRowWidth() { return getWidth() - 24; }
        @Override protected int getScrollbarPosition() { return getRight() - 7; }

        void update(List<EnclosureAnimal> animals) {
            Map<UUID, EnclosureRow> previous = new HashMap<>();
            for (EnclosureRow row : children()) previous.put(row.animal.id(), row);
            List<EnclosureRow> next = new ArrayList<>(animals.size());
            for (EnclosureAnimal animal : animals) {
                EnclosureRow row = previous.get(animal.id());
                if (row == null) row = new EnclosureRow(animal);
                else row.animal = animal;
                next.add(row);
            }
            if (getFocused() != null && !next.contains(getFocused())) setFocused(null);
            replaceEntries(next);
            updateSelection();
            clampScrollAmount();
        }

        @Override public void setSelected(EnclosureRow row) {
            super.setSelected(row);
            ClientPanel.setAnimalRow(row == null ? null : row.animal.id());
        }

        void updateSelection() {
            UUID id = ClientPanel.highlightedAnimal();
            EnclosureRow current = getSelected();
            if (current != null && children().contains(current) && current.animal.id().equals(id)) return;
            super.setSelected(id == null ? null : children().stream().filter(row -> row.animal.id().equals(id)).findFirst().orElse(null));
        }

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
            icon = mobIcon(animal.type(), NearbyCategory.LIVESTOCK);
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
