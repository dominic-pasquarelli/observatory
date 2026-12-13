package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionLimits;
import java.util.Objects;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** World: choose a layer and Y offset, scan around the player and read the legend. */
final class WorldSection extends AbstractSection {
    private WorldLayer worldDraft;
    /** The chosen spawner the controls were built for, or null. */
    private BlockPoint spawnerTarget;
    private int shownWorldOffset;
    private WorldHeightSlider worldHeight;
    private DetailPane worldDetails;
    private static final Tooltip CLEAR_HELP = Tooltip.create(Component.literal("Hide the current World overlay."));
    private static final Component REFRESH = Component.literal("Refresh");
    private static final Component SCAN_AREA = Component.literal("Scan area");
    private Button worldScanButton, worldClearButton;
    private Tooltip scanHelp;
    private boolean displayedWorldPending, displayedWorldFresh;
    private Snapshot displayed;

    WorldSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        worldDraft = ClientPanel.worldLayer();
        spawnerTarget = ClientState.spawnerTarget();
        shownWorldOffset = ClientPanel.worldOffset();
        int stepWidth = 20;
        int controlWidth = innerWidth() - 3 * GAP - 2 * stepWidth;
        int layerWidth = controlWidth / 2;
        int stepX = innerLeft() + layerWidth + GAP;
        WorldHeightSlider height = new WorldHeightSlider(stepX + stepWidth + GAP, contentTop(), controlWidth - layerWidth);
        worldHeight = height;
        var lower = button("−", stepX, contentTop(), stepWidth, () -> height.adjust(-1));
        var raise = button("+", innerRight() - stepWidth, contentTop(), stepWidth, () -> height.adjust(1));
        var layer = host.place(new IconButton(WorldLegendText.layerName(worldDraft).getString(),
                PanelIcons.worldLayer(worldDraft), innerLeft(), contentTop(), layerWidth,
                () -> ClientPanel.setWorldChooser(true), false));
        layer.setTooltip(Tooltip.create(Component.literal("Choose a world layer")));
        host.place(lower);
        host.place(height);
        host.place(raise);
        height.syncLayer();
        Component allHeights = height.active ? null : Component.literal("Structure borders are collected at all heights.");
        Availability.apply(lower, allHeights, Tooltip.create(Component.literal("Lower the sample by one block.")));
        Availability.apply(raise, allHeights, Tooltip.create(Component.literal("Raise the sample by one block.")));


        int detailTop = contentTop() + 24;
        worldDetails = host.place(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8,
                Component.literal("Heatmap details")));
        worldDetails.setHeight(Math.max(1, footer() - detailTop - GAP));

        int actionWidth = (innerWidth() - 2 * GAP - 72) / 2;
        scanHelp = Tooltip.create(Component.literal(switch (worldDraft) {
            case GOLEM_SPAWN -> "Sample around the selected villager.";
            case SPAWNER -> spawnerTarget == null ? "Find the nearest loaded monster spawner and sample around it."
                    : "Sample around the spawner you chose at " + PanelText.coords(spawnerTarget) + ".";
            default -> "Sample around your position.";
        }));
        worldScanButton = host.place(button("Scan area", innerLeft(), footer(), actionWidth, this::scanWorld));
        worldClearButton = host.place(button("Clear", innerLeft() + actionWidth + GAP, footer(),
                actionWidth, this::clearWorldScan));
        updateWorldActions();
    }

    @Override public boolean needsRebuild() {
        return worldDraft != ClientPanel.worldLayer() || !Objects.equals(spawnerTarget, ClientState.spawnerTarget());
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (shownWorldOffset != ClientPanel.worldOffset()) worldHeight.syncLayer();
        if (changed) {
            displayed = snapshot;
            updateWorldDetails();
        }
        if (ClientState.worldScanPending() != displayedWorldPending || ClientState.isFresh() != displayedWorldFresh
                || shownWorldOffset != ClientPanel.worldOffset()) {
            updateWorldDetails();
        }
        updateWorldActions();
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
                worldDraft, ClientPanel.worldOffset(), displayedWorldPending, displayedWorldFresh, golemVillager,
                spawnerTarget)));
    }

    private void updateWorldActions() {
        Component scanBlocked = Reasons.serverTools();
        if (scanBlocked == null && worldDraft == WorldLayer.GOLEM_SPAWN && !hasGolemTarget()) scanBlocked = Reasons.NO_VILLAGER;
        Availability.apply(worldScanButton, scanBlocked, scanHelp);
        boolean sameLayer = ClientState.worldLayer == worldDraft && ClientState.worldOffset == ClientPanel.worldOffset();
        worldScanButton.setMessage(sameLayer ? REFRESH : SCAN_AREA);

        Availability.apply(worldClearButton, ClientState.worldLayer == WorldLayer.NONE ? Reasons.NO_WORLD_LAYER : null,
                CLEAR_HELP);
    }


    private final class WorldHeightSlider extends AbstractSliderButton {
        WorldHeightSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), 0.5);
        }

        void syncLayer() {
            active = worldDraft != WorldLayer.STRUCTURES;
            int limit = limit();
            value = (ClientPanel.worldOffset() + limit) / (2.0 * limit);
            updateMessage();
            setTooltip(Tooltip.create(Component.literal(switch (worldDraft) {
                case GOLEM_SPAWN -> "Vertical offset from the selected villager's feet.";
                case SPAWNER -> spawnerTarget == null ? "Vertical offset from the nearest monster spawner."
                        : "Vertical offset from the spawner you chose.";
                case STRUCTURES -> "Structure borders are collected at all heights.";
                default -> "Vertical offset from your feet when you scan.";
            })));
        }

        void adjust(int blocks) {
            if (!active) return;
            int limit = limit();
            int offset = Math.clamp(ClientPanel.worldOffset() + blocks, -limit, limit);
            value = (offset + limit) / (2.0 * limit);
            applyValue();
            updateMessage();
        }

        @Override protected void updateMessage() {
            int offset = ClientPanel.worldOffset();
            setMessage(Component.literal(active ? "Y " + (offset > 0 ? "+" : "") + offset : "All heights"));
        }

        @Override protected void applyValue() {
            if (!active) return;
            int limit = limit();
            int offset = (int) Math.round(value * 2 * limit) - limit;
            if (offset == ClientPanel.worldOffset()) return;
            ClientPanel.setWorldDraft(worldDraft, offset);
            updateWorldDetails();
            updateWorldActions();
        }

        private int limit() {
            return worldDraft == WorldLayer.GOLEM_SPAWN
                    ? InspectionLimits.GOLEM_VERTICAL_RANGE : InspectionLimits.MAX_WORLD_OFFSET;
        }
    }

    /** The World tab's layer picker, shown in place of the scan controls. */
    static final class LayerPicker extends AbstractSection {
        private WorldLayer worldDraft;

        LayerPicker(PanelHost host, PanelLayout layout) { super(host, layout); }

        @Override public void init() {
            worldDraft = ClientPanel.worldLayer();
            int half = (innerWidth() - GAP) / 2;
            addChoices(innerLeft(), half, WorldLayer.HOSTILE_SPAWN, WorldLayer.SPAWNER,
                    WorldLayer.GUARDIAN_SPAWN, WorldLayer.PILLAGER_SPAWN, WorldLayer.PASSIVE_SPAWN, WorldLayer.GOLEM_SPAWN);
            addChoices(innerLeft() + half + GAP, innerWidth() - half - GAP, WorldLayer.STRUCTURES,
                    WorldLayer.CHUNKS, WorldLayer.BLOCK_LIGHT, WorldLayer.SKY_LIGHT, WorldLayer.SLIME_CHUNKS);
            host.place(Button.builder(Component.translatable("gui.back"), button -> host.openTab(Tab.WORLD))
                    .bounds(innerLeft(), footer(), 72, BUTTON_HEIGHT).build());
        }

        private void addChoices(int x, int width, WorldLayer... layers) {
            int y = contentTop() + 13;
            for (WorldLayer layer : layers) {
                host.place(new IconButton(WorldLegendText.layerName(layer).getString(), PanelIcons.worldLayer(layer),
                        x, y, width, () -> {
                            ClientPanel.changeWorldLayer(layer);
                            host.openTab(Tab.WORLD);
                        }, worldDraft == layer));
                y += BUTTON_HEIGHT + 2;
            }
        }

        @Override public boolean needsRebuild() { return worldDraft != ClientPanel.worldLayer(); }

        @Override public void tick(Snapshot snapshot, boolean changed) {}

        @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
            int half = (innerWidth() - GAP) / 2;
            graphics.drawString(font, "Spawning", innerLeft(), contentTop(), PanelStyle.MUTED);
            graphics.drawString(font, "World data", innerLeft() + half + GAP, contentTop(), PanelStyle.MUTED);
        }
    }
}
