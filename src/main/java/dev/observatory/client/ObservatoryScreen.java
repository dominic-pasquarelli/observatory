package dev.observatory.client;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionLimits;
import dev.observatory.network.ObservatoryNetwork;
import java.util.ArrayList;
import java.util.HashMap;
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
    private int worldDraftOffset = ClientState.worldOffset;
    private Snapshot displayed;
    private MobList nearby;
    private DetailPane details;
    private DetailPane worldDetails;
    private OverlayList overlays;
    private PreviewSlider preview;
    private Button inspectButton, pinButton, terrainButton, gatesButton;
    private Button worldScanButton, worldClearButton;
    private boolean displayedWorldPending, displayedWorldFresh;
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
        overlays = null;
        preview = null;
        pinButton = null;
        inspectButton = null;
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
        overlays.add(new OpacitySlider(overlays.getRowWidth()));
    }

    private void initWorld() {
        int stepWidth = 20;
        int controlWidth = innerWidth() - 3 * GAP - 2 * stepWidth;
        int layerWidth = controlWidth / 2;
        var layer = addRenderableWidget(CycleButton.builder(ObservatoryScreen::worldLayerLabel)
                .withValues(WorldLayer.HOSTILE_SPAWN, WorldLayer.BLOCK_LIGHT, WorldLayer.CHUNKS)
                .withInitialValue(worldDraft).displayOnlyValue()
                .create(innerLeft(), contentTop, layerWidth, BUTTON_HEIGHT, Component.literal("Heatmap layer"),
                        (button, value) -> { worldDraft = value; updateWorldDetails(); }));
        layer.setTooltip(Tooltip.create(Component.literal("Choose a layer, then scan the area around you.")));
        int stepX = innerLeft() + layerWidth + GAP;
        WorldHeightSlider height = new WorldHeightSlider(stepX + stepWidth + GAP,
                contentTop, controlWidth - layerWidth);
        var lower = addRenderableWidget(button("−", stepX, contentTop, stepWidth, () -> height.adjust(-1)));
        lower.setTooltip(Tooltip.create(Component.literal("Lower the sample by one block.")));
        addRenderableWidget(height);
        var raise = addRenderableWidget(button("+", innerRight() - stepWidth, contentTop, stepWidth, () -> height.adjust(1)));
        raise.setTooltip(Tooltip.create(Component.literal("Raise the sample by one block.")));

        int detailTop = contentTop + 24;
        worldDetails = addRenderableWidget(new DetailPane(detailTop, "Heatmap details"));
        worldDetails.setHeight(Math.max(1, footer - detailTop - GAP));

        int actionWidth = (innerWidth() - 2 * GAP - 72) / 2;
        worldScanButton = addRenderableWidget(button("Scan area", innerLeft(), footer, actionWidth, this::scanWorld));
        worldScanButton.setTooltip(Tooltip.create(Component.literal("Sample this layer around your current position.")));
        worldClearButton = addRenderableWidget(button("Clear", innerLeft() + actionWidth + GAP, footer,
                actionWidth, this::clearWorldScan));
        worldClearButton.setTooltip(Tooltip.create(Component.literal("Hide the world heatmap.")));
    }

    private void scanWorld() {
        if (!ClientState.enabled) ClientState.setEnabled(true);
        ClientState.worldLayer = worldDraft;
        ClientState.worldOffset = worldDraftOffset;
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

    private void updateWorldDetails() {
        displayedWorldPending = ClientState.worldScanPending();
        displayedWorldFresh = ClientState.isFresh();
        WorldOverlay world = displayed == null ? null : displayed.world();
        if (world != null && world.layer() != ClientState.worldLayer) world = null;
        boolean changes = worldDraft != ClientState.worldLayer || worldDraftOffset != ClientState.worldOffset;

        List<Component> lines = new ArrayList<>();
        if (!ObservatoryNetwork.canQuery()) {
            lines.add(Component.literal("The server needs the matching Observatory build.").withColor(WARNING));
        } else if (displayed != null && !"ok".equals(displayed.status()) && !"waiting".equals(displayed.status())
                && !displayed.message().isBlank()) {
            lines.add(Component.literal(displayed.message()).withColor(WARNING));
        } else if (displayedWorldPending && ClientState.worldLayer != WorldLayer.NONE) {
            lines.add(Component.literal("Scanning " + worldLayerLabel(ClientState.worldLayer).getString()
                    + " around your position…").withColor(WARNING));
        } else if (world != null && displayedWorldFresh) {
            Point origin = world.origin();
            lines.add(Component.literal("Sample Y " + (int) Math.floor(origin.y()) + " · " + world.radius()
                    + "-block radius · Center X " + (int) Math.floor(origin.x()) + ", Z " + (int) Math.floor(origin.z())));
            if (!world.complete()) lines.add(Component.literal("Scanning…").withColor(WARNING));
            if (changes) lines.add(Component.literal("Scan again to apply the selected layer or Y offset.").withColor(MUTED));
        } else if (ClientState.worldLayer != WorldLayer.NONE) {
            lines.add(Component.literal("Sample unavailable. Scan again from your current position.").withColor(WARNING));
        } else {
            lines.add(Component.literal("Scans use your current position. Y offset is relative to your feet.").withColor(MUTED));
        }
        lines.add(Component.empty());

        WorldLayer legend = world != null || (displayedWorldPending && ClientState.worldLayer != WorldLayer.NONE)
                ? ClientState.worldLayer : worldDraft;
        heading(lines, worldLayerLabel(legend).getString());
        switch (legend) {
            case HOSTILE_SPAWN -> {
                worldLegend(lines, legend, 3, "Candidate");
                worldLegend(lines, legend, 2, "Too bright");
                worldLegend(lines, legend, 1, "Blocked terrain");
                worldLegend(lines, legend, 4, "Spawn rules suppressed or unavailable");
                worldLegend(lines, legend, 0, "Unknown");
                if (world == null) {
                    lines.add(Component.literal("Checks placement and light for a standard ground hostile.")
                            .withColor(MUTED));
                }
            }
            case BLOCK_LIGHT -> {
                worldLegend(lines, legend, 0, "0 · Dark");
                worldLegend(lines, legend, 8, "8 · Medium");
                worldLegend(lines, legend, 15, "15 · Bright");
                worldLegend(lines, legend, 16, "Unknown");
                if (world == null) {
                    lines.add(Component.literal("Shows light from blocks at the sampled height.").withColor(MUTED));
                }
            }
            case CHUNKS -> {
                worldLegend(lines, legend, 3, "Entity ticking");
                worldLegend(lines, legend, 2, "Block ticking");
                worldLegend(lines, legend, 1, "Loaded");
                worldLegend(lines, legend, 0, "Unavailable");
                if (world == null) {
                    lines.add(Component.literal("Y offset sets the height of the chunk map.").withColor(MUTED));
                }
            }
            case NONE -> { }
        }
        if (world != null && displayedWorldFresh && !world.note().isBlank()) {
            lines.add(Component.literal(world.note()).withColor(MUTED));
        }
        worldDetails.setLines(lines);
    }

    private void worldLegend(List<Component> lines, WorldLayer layer, int value, String label) {
        lines.add(Component.literal("■ ").withColor(OverlayRenderer.worldColor(layer, value))
                .append(Component.literal(label).withColor(WHITE)));
    }

    private static Component worldLayerLabel(WorldLayer layer) {
        return Component.literal(switch (layer) {
            case HOSTILE_SPAWN -> "Hostile spawn";
            case BLOCK_LIGHT -> "Block light";
            case CHUNKS -> "Chunk status";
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
        if (snapshot != displayed) {
            displayed = snapshot;
            if (nearby != null) updateNearby(false);
            if (details != null) updateDetails();
            if (worldDetails != null) updateWorldDetails();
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
        }
        if (worldDetails != null) {
            if (ClientState.worldScanPending() != displayedWorldPending || ClientState.isFresh() != displayedWorldFresh) {
                updateWorldDetails();
            }
            worldScanButton.active = ObservatoryNetwork.canQuery() && !"denied".equals(snapshot.status());
            boolean sameLayer = ClientState.worldLayer == worldDraft && ClientState.worldOffset == worldDraftOffset;
            worldScanButton.setMessage(Component.literal(sameLayer ? "Refresh" : "Scan area"));
            worldClearButton.active = ClientState.worldLayer != WorldLayer.NONE;
        }
        for (ToggleBinding toggle : toggles) {
            boolean value = toggle.getter.getAsBoolean();
            if (toggle.button.getValue() != value) toggle.button.setValue(value);
        }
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
        preview.visible = mob != null && !mob.schedule().isEmpty();
        details.setHeight(Math.max(17, (preview.visible ? footer - 50 : footer - 27) - details.getY()));
        List<Component> lines = new ArrayList<>();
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
            if (!mob.notes().isEmpty()) {
                lines.add(Component.empty());
                for (String note : mob.notes()) lines.add(Component.literal(note).withColor(MUTED));
            }
        }
        details.setLines(lines);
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
        lines.add(Component.literal("Food  " + mob.inventoryFoodUnits()
                + " · " + (mob.sleeping() ? "Sleeping" : "Awake")));
        lines.add(Component.literal("Breeding readiness  " + (mob.canBreed() ? "Ready" : "Waiting")));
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
        graphics.drawString(font, fit(mob.name(), innerWidth() - 23), innerLeft() + 22, contentTop, WHITE);
        String subtitle = typeName(mob) + (mob.profession().isBlank() ? "" : " · " + titleCase(mob.profession()));
        graphics.drawString(font, fit(subtitle, innerWidth() - 23), innerLeft() + 22, contentTop + 11, MUTED);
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

    private enum Tab { NEARBY, INSPECTOR, OVERLAYS, WORLD }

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
                graphics.drawCenteredString(font, fit("Narrow the radius or inspect by clicking.", getWidth() - 12), center, y + 2, MUTED);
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
        DetailPane(int y, String narration) { super(innerLeft(), y, innerWidth() - 8, 30, Component.literal(narration)); }
        void scrollToTop() { setScrollAmount(0); }
        void setLines(List<Component> content) {
            List<FormattedCharSequence> formatted = new ArrayList<>();
            for (Component line : content) {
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
        private static final int LIMIT = InspectionLimits.MAX_WORLD_OFFSET;

        WorldHeightSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), (worldDraftOffset + LIMIT) / (2.0 * LIMIT));
            updateMessage();
            setTooltip(Tooltip.create(Component.literal("Vertical offset in blocks from your feet when you scan.")));
        }
        void adjust(int blocks) {
            int offset = Math.clamp(worldDraftOffset + blocks, -LIMIT, LIMIT);
            this.value = (offset + LIMIT) / (2.0 * LIMIT);
            this.applyValue();
            this.updateMessage();
        }
        @Override protected void updateMessage() {
            setMessage(Component.literal("Y " + (worldDraftOffset > 0 ? "+" : "") + worldDraftOffset));
        }
        @Override protected void applyValue() {
            int offset = (int) Math.round(value * 2 * LIMIT) - LIMIT;
            if (offset != worldDraftOffset) {
                worldDraftOffset = offset;
                updateWorldDetails();
            }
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
