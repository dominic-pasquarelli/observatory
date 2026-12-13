package dev.observatory.client;

import static dev.observatory.client.PanelText.categoryFromId;
import static dev.observatory.client.PanelText.clock;
import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.FittedText;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;


/** Inspector: details of the selected mob, its schedule preview and terrain scans. */
final class InspectorSection extends AbstractSection {
    private static final Tooltip TERRAIN_HELP = Tooltip.create(
            Component.literal("Estimate connected walking surfaces around the selected mob."));
    private static final Tooltip GATES_HELP = Tooltip.create(
            Component.literal("Show the additional surfaces that opening nearby fence gates could connect."));
    private static final Tooltip WANDER_HELP = Tooltip.create(Component.literal(
            "Show where this mob's random wandering is likely to take it: next pick, area pull and path cost."));
    private static final Tooltip WANDER_CLEAR_HELP = Tooltip.create(Component.literal("Hide the wander odds and their heat tiles."));
    private static final Component WANDER_LABEL = Component.literal("Wander odds");
    private static final Component WANDER_CLEAR_LABEL = Component.literal("Clear wander");
    private static final Tooltip TELEPORT_HELP = Tooltip.create(Component.literal(
            "Show where this enderman's teleports can land, with the odds of each try. See docs/ENDERMEN.md."));
    private static final Tooltip TELEPORT_CLEAR_HELP = Tooltip.create(Component.literal("Hide the teleport odds and their tiles."));
    private static final Component GATES_LABEL = Component.literal("Compare open gates");
    private static final Component TELEPORT_LABEL = Component.literal("Teleport odds");
    private static final Component TELEPORT_CLEAR_LABEL = Component.literal("Clear teleport");
    private static final Tooltip NOW_HELP = Tooltip.create(Component.translatable("observatory_debug.inspector.now.tooltip"));
    private static final Component FOLLOWING_NOW = Component.translatable("observatory_debug.reason.following_now");
    private static final int NOW_WIDTH = 40;
    private DetailPane details;
    private PreviewSlider preview;
    private static final Tooltip PIN_HELP = Tooltip.create(
            Component.literal("Keep this mob's overlays visible in selected and pinned scope."));
    private static final Tooltip PIN_FULL_HELP = Tooltip.create(
            Component.translatable("observatory_debug.inspector.pin.full", ClientState.MAX_PINS));
    private static final Tooltip DESELECT_HELP = Tooltip.create(
            Component.translatable("observatory_debug.inspector.deselect.tooltip"));
    private static final Component PIN_LABEL = Component.literal("Pin mob");
    private static final Component UNPIN_LABEL = Component.literal("Unpin mob");
    private static final int PIN_WIDTH = 88;
    private static final int DESELECT_WIDTH = 72;
    private Button tradeButton, horseMateButton, terrainButton, gatesButton, wanderButton, pinButton, deselectButton, nowButton;
    private List<MobView> horseCandidates = List.of();
    private Tooltip mateHelp;
    private Snapshot displayed;
    private int shownPreviewTick;
    private UUID shownHorseMate;
    private UUID shownSelection;
    private MobView headerMob;
    private int headerRoom = -1;
    private ItemStack headerIcon;
    private String headerName = "", headerSubtitle = "";
    private final FittedText fittedQueued = new FittedText();

    InspectorSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        shownPreviewTick = ClientPanel.previewTick();
        shownHorseMate = ClientPanel.horseMate();
        shownSelection = ClientState.selected();
        int detailTop = contentTop() + 24;
        details = host.place(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Mob details")));
        tradeButton = host.place(button("Trades", innerRight() - 64, contentTop(), 64, ClientPanel::showTrades));
        tradeButton.setTooltip(Tooltip.create(Component.literal("Jump to the villager's stored trade offers.")));
        int mateWidth = Math.min(136, innerWidth() / 2);
        horseMateButton = host.place(button("Choose mate", innerRight() - mateWidth, contentTop(),
                mateWidth, this::cycleHorseMate));
        preview = host.place(new PreviewSlider(innerLeft(), footer() - 46, innerWidth() - NOW_WIDTH - GAP));
        nowButton = host.place(button(Component.translatable("observatory_debug.inspector.now"),
                innerRight() - NOW_WIDTH, footer() - 46, NOW_WIDTH, () -> {
                    ClientPanel.followSchedulePreviewNow();
                    updateDetails();
                }));
        int third = (innerWidth() - 2 * GAP) / 3;
        terrainButton = host.place(button("Scan terrain", innerLeft(), footer() - 23, third,
                () -> ClientState.scanTerrain(false)));
        gatesButton = host.place(button(GATES_LABEL, innerLeft() + third + GAP, footer() - 23, third, this::gatesOrTeleport));
        int wanderLeft = innerLeft() + 2 * (third + GAP);
        wanderButton = host.place(button(WANDER_LABEL, wanderLeft, footer() - 23, innerRight() - wanderLeft, this::toggleWander));
        pinButton = host.place(button("Pin mob", innerLeft(), footer(), PIN_WIDTH, ClientState::togglePin));
        pinButton.setTooltip(PIN_HELP);
        deselectButton = host.place(button(Component.translatable("observatory_debug.inspector.deselect"),
                innerLeft() + PIN_WIDTH + GAP, footer(), DESELECT_WIDTH, () -> ClientState.select(null)));
        deselectButton.setTooltip(DESELECT_HELP);
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (changed) {
            displayed = snapshot;
            updateDetails();
        }
        if (shownPreviewTick != ClientPanel.previewTick() || !Objects.equals(shownHorseMate, ClientPanel.horseMate())
                || !Objects.equals(shownSelection, ClientState.selected())) {
            updateDetails();
        }
        if (ClientPanel.takeInspectorAnchor()) details.scrollToAnchor();
        MobView mob = ClientState.selectedView();
        UUID selection = ClientState.selected();
        boolean pinned = ClientState.isPinned(selection);
        Availability.apply(pinButton, selection == null ? Reasons.NO_SELECTION : null,
                !pinned && ClientState.pinsFull() ? PIN_FULL_HELP : PIN_HELP);
        Availability.apply(deselectButton, selection == null ? Reasons.NO_SELECTION : null, DESELECT_HELP);
        pinButton.setMessage(pinned ? UNPIN_LABEL : PIN_LABEL);
        updateHeader(mob);
        Component scanBlocked = Reasons.serverTools();
        if (scanBlocked == null) scanBlocked = Reasons.selection();
        if (scanBlocked == null && !"ground".equals(mob.navigation())) scanBlocked = Reasons.NOT_GROUND;
        if (scanBlocked == null && !ClientState.isFresh()) scanBlocked = Reasons.NOT_FRESH;
        Availability.apply(terrainButton, scanBlocked, TERRAIN_HELP);
        if (TeleportClient.covers(mob)) {
            boolean teleportHeld = TeleportClient.forSelected();
            Component teleportBlocked = Reasons.serverTools();
            if (teleportBlocked == null) teleportBlocked = Reasons.selection();
            if (teleportBlocked == null && !ClientState.isFresh()) teleportBlocked = Reasons.NOT_FRESH;
            Availability.apply(gatesButton, teleportHeld ? null : teleportBlocked, teleportHeld ? TELEPORT_CLEAR_HELP : TELEPORT_HELP);
            gatesButton.setMessage(teleportHeld ? TELEPORT_CLEAR_LABEL : TELEPORT_LABEL);
        } else {
            Availability.apply(gatesButton, scanBlocked, GATES_HELP);
            gatesButton.setMessage(GATES_LABEL);
        }
        boolean wanderHeld = WanderClient.forSelected();
        Availability.apply(wanderButton, wanderHeld ? null : scanBlocked, wanderHeld ? WANDER_CLEAR_HELP : WANDER_HELP);
        wanderButton.setMessage(wanderHeld ? WANDER_CLEAR_LABEL : WANDER_LABEL);
        Availability.apply(horseMateButton, horseCandidates.isEmpty() ? Reasons.NO_MATES
                : ClientState.isFresh() ? null : Reasons.NOT_FRESH, mateHelp);
        Availability.apply(nowButton, ClientPanel.schedulePreviewFollowsNow() ? FOLLOWING_NOW : null, NOW_HELP);
    }

    private void updateDetails() {
        shownHorseMate = ClientPanel.horseMate();
        shownSelection = ClientState.selected();
        shownPreviewTick = ClientPanel.previewTick();
        preview.syncTick();
        MobView mob = ClientState.selectedView();
        updateHorseMateButton(mob);
        preview.visible = mob != null && !mob.schedule().isEmpty();
        nowButton.visible = preview.visible;
        details.setHeight(Math.max(17, (preview.visible ? footer() - 50 : footer() - 27) - details.getY()));
        var detail = InspectorText.details(new InspectorText.Input(displayed, mob, ClientState.selected() != null,
                ClientState.serverToolsAvailable(), ClientPanel.schedulePreview(mob), currentHorseMate(),
                ClientPanel.horseMate() != null, InspectorText::registryItemName));
        tradeButton.visible = mob != null && mob.trades() != null;
        List<Component> wander = new ArrayList<>(WanderClient.forSelected() ? WanderLines.block(WanderClient.view(),
                WanderClient.pending(), mob == null ? "" : typeName(mob.type())) : List.of());
        if (TeleportClient.forSelected()) {
            List<Component> teleport = TeleportText.block(TeleportClient.view(), TeleportClient.pending());
            if (!teleport.isEmpty() && !wander.isEmpty()) wander.add(Component.empty());
            wander.addAll(teleport);
        }
        if (wander.isEmpty()) {
            details.setLines(detail.lines(), detail.anchor());
        } else {
            var lines = new ArrayList<Component>(wander);
            lines.add(Component.empty());
            lines.addAll(detail.lines());
            details.setLines(lines, detail.anchor() < 0 ? -1 : detail.anchor() + wander.size() + 1);
        }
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
        mateHelp = Tooltip.create(Component.literal(tip));
        horseMateButton.setTooltip(mateHelp);
    }

    private void gatesOrTeleport() {
        if (!TeleportClient.covers(ClientState.selectedView())) {
            ClientState.scanTerrain(true);
            return;
        }
        if (TeleportClient.forSelected()) TeleportClient.clear();
        else TeleportClient.checkSelected();
        updateDetails();
        details.scrollToTop();
    }

    private void toggleWander() {
        if (WanderClient.forSelected()) WanderClient.clear();
        else WanderClient.checkSelected();
        updateDetails();
        details.scrollToTop();
    }

    private MobView currentHorseMate() {
        UUID mate = ClientPanel.horseMate();
        return horseCandidates.stream().filter(mob -> mob.id().equals(mate)).findFirst().orElse(null);
    }

    private void cycleHorseMate() {
        if (horseCandidates.isEmpty()) return;
        MobView mate = currentHorseMate();
        int current = mate == null ? 0 : horseCandidates.indexOf(mate) + 1;
        int next = Math.floorMod(current + (Screen.hasShiftDown() ? -1 : 1), horseCandidates.size() + 1);
        if (!ClientPanel.setHorseMate(next == 0 ? null : horseCandidates.get(next - 1).id())) return;
        updateDetails();
        details.scrollToAnchor();
    }

    /** Prepares the header's icon and text when the selected mob's view or the room for it changes. */
    private void updateHeader(MobView mob) {
        int actionRoom = tradeButton.visible ? tradeButton.getWidth() + GAP
                : horseMateButton.visible ? horseMateButton.getWidth() + GAP : 0;
        int room = innerWidth() - 23 - actionRoom;
        if (mob == headerMob && room == headerRoom) return;
        if (mob != null && (headerMob == null || !mob.type().equals(headerMob.type()))) {
            headerIcon = PanelIcons.mob(mob.type(), categoryFromId(mob.category()));
        }
        headerMob = mob;
        headerRoom = room;
        if (mob == null) return;
        headerName = fit(mob.name(), room);
        String subtitle = typeName(mob.type()) + (mob.profession().isBlank() ? "" : " · " + titleCase(mob.profession()));
        headerSubtitle = fit(subtitle, room);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        if (headerMob == null) return;
        graphics.renderItem(headerIcon, innerLeft(), contentTop() + 2);
        graphics.drawString(font, headerName, innerLeft() + 22, contentTop(), PanelStyle.WHITE);
        graphics.drawString(font, headerSubtitle, innerLeft() + 22, contentTop() + 11, PanelStyle.MUTED);
        if (ClientState.scanPending()) {
            String queued = "open_gates".equals(ClientState.scanMode()) ? "Sending comparison…" : "Sending scan…";
            int x = innerLeft() + PIN_WIDTH + GAP + DESELECT_WIDTH + GAP + 4;
            graphics.drawString(font, fittedQueued.fit(font, queued, innerRight() - 72 - GAP - x), x, footer() + 6,
                    PanelStyle.WARNING);
        }
    }

    private final class PreviewSlider extends AbstractSliderButton {
        PreviewSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), ClientPanel.previewTick() / 23999.0);
            updateMessage();
            setTooltip(Tooltip.create(Component.translatable("observatory_debug.inspector.preview.tooltip")));
        }

        void syncTick() {
            value = ClientPanel.previewTick() / 23999.0;
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(Component.translatable(ClientPanel.schedulePreviewFollowsNow()
                    ? "observatory_debug.inspector.preview.now" : "observatory_debug.inspector.preview",
                    clock(ClientPanel.previewTick())));
        }

        /** Notches at the current time once the preview has been moved away from it. */
        @Override public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
            int now = ClientPanel.currentDayTick();
            if (!visible || ClientPanel.schedulePreviewFollowsNow() || now < 0) return;
            int x = getX() + 4 + (int) Math.round(now / 23999.0 * (getWidth() - 8));
            int color = 0xFF000000 | PanelStyle.ACCENT;
            graphics.fill(x, getY() + 1, x + 1, getY() + 5, color);
            graphics.fill(x, getBottom() - 5, x + 1, getBottom() - 1, color);
        }


        @Override protected void applyValue() {
            ClientPanel.setSchedulePreviewTick((int) Math.round(value * 23999));
            updateDetails();
        }
    }
}
