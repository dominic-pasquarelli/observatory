package dev.observatory.client;

import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.RowList;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** Enclosure: animals inside a picked pen and the recommended horse pair. */
final class EnclosureSection extends AbstractSection {
    private static final Tooltip HIGHLIGHT_HELP = Tooltip.create(Component.literal("Outline these two horses in the world"));
    private static final Tooltip RESCAN_HELP = Tooltip.create(Component.literal("Scan this enclosure again"));
    private static final Tooltip PICK_HELP = Tooltip.create(Component.literal("Return to the world to click a fence"));
    private static final Tooltip CLEAR_HELP = Tooltip.create(Component.literal("Hide the enclosure and its markers"));
    private static final Tooltip LOCATE_HELP = Tooltip.create(Component.literal("Show or hide the selected animal's marker"));
    private static final Tooltip WANDER_HELP = Tooltip.create(Component.literal(
            "Show where the selected animal's random strolls are likely to take it, in the Inspector"));
    private static final Tooltip INSPECT_HELP = Tooltip.create(Component.literal("Inspect the selected animal"));
    private static final Component HIGHLIGHT_PAIR = Component.literal("Highlight pair");
    private static final Component HIDE_PAIR = Component.literal("Hide pair");
    private static final Component RESCAN = Component.literal("Rescan");
    private static final Component PICK_FENCE = Component.literal("Pick fence");
    private static final Component LOCATE = Component.literal("Locate");
    /** Goal buttons start below the title and the pen summary line. */
    private static final int GOALS_TOP = 27;
    private static final int SUMMARY_TOP = 12;
    private final List<Tooltip> goalHelp = new ArrayList<>();
    private Component hideMarker;
    // Header text, rebuilt only when what it describes changes.
    private EnclosureView headerEnclosure;
    private boolean headerPending, headerReady;
    private HorsePairing.Pair headerPair;
    private HorsePairing.Goal headerGoal;
    private String headerRestriction;
    private boolean hasTwoHorses;
    private String title = "", summary = "", choiceHint, pairNames, pairDetail;
    private int titleColor, summaryColor;
    private Component noteHint;
    private List<FormattedCharSequence> noteLines = List.of();
    private final List<IconButton> pairingGoalButtons = new ArrayList<>();
    private EnclosureList enclosureList;
    private Button enclosureClearButton, highlightPairButton, enclosureInspectButton, enclosureWanderButton;
    private IconButton enclosureScanButton, enclosureLocateButton;
    private HorsePairing.Goal shownPairingGoal;
    private HorsePairing.Pair recommendedPair;
    private EnclosureView displayedEnclosure;
    private boolean displayedEnclosurePending;

    EnclosureSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        shownPairingGoal = ClientPanel.pairingGoal();
        int goalWidth = (innerWidth() - 3 * GAP) / HorsePairing.Goal.values().length;
        for (HorsePairing.Goal goal : HorsePairing.Goal.values()) {
            var goalButton = new IconButton(titleCase(goal.name()), PanelIcons.goal(goal),
                    innerLeft() + goal.ordinal() * (goalWidth + GAP), contentTop() + GOALS_TOP, goalWidth,
                    () -> choosePairingGoal(goal), false);
            goalHelp.add(Tooltip.create(Component.literal("Prioritize " + titleCase(goal.name()).toLowerCase(Locale.ROOT))));
            goalButton.setTooltip(goalHelp.get(goal.ordinal()));
            pairingGoalButtons.add(host.place(goalButton));
        }
        int highlightWidth = 99;
        highlightPairButton = host.place(button(HIGHLIGHT_PAIR, innerRight() - highlightWidth,
                contentTop() + GOALS_TOP + 24, highlightWidth, this::togglePairHighlight));
        highlightPairButton.setTooltip(HIGHLIGHT_HELP);

        int listTop = contentTop() + GOALS_TOP + 48;
        enclosureList = host.place(new EnclosureList(listTop, footer() - listTop - 4));
        int actionWidth = (innerWidth() - 72 - 5 * GAP) / 5;
        int actionStep = actionWidth + GAP;
        enclosureScanButton = host.place(new IconButton("Pick fence", Items.OAK_FENCE,
                innerLeft(), footer(), actionWidth, this::scanEnclosure, false));
        enclosureClearButton = host.place(button("Clear", innerLeft() + actionStep,
                footer(), actionWidth, ClientState::clearEnclosure));
        enclosureClearButton.setTooltip(CLEAR_HELP);
        enclosureLocateButton = host.place(new IconButton("Locate", Items.SPYGLASS,
                innerLeft() + 2 * actionStep, footer(), actionWidth, this::toggleEnclosureLocation, false));
        enclosureLocateButton.setTooltip(LOCATE_HELP);
        enclosureInspectButton = host.place(button("Inspect", innerLeft() + 3 * actionStep,
                footer(), actionWidth, this::inspectEnclosureAnimal));
        enclosureInspectButton.setTooltip(INSPECT_HELP);
        enclosureWanderButton = host.place(button("Wander", innerLeft() + 4 * actionStep,
                footer(), actionWidth, ClientPanel::wanderHighlightedAnimal));
        enclosureWanderButton.setTooltip(WANDER_HELP);
        hideMarker = Component.literal(font.width("Hide marker") + IconButton.LABEL_PADDING <= actionWidth ? "Hide marker" : "Hide");
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        EnclosureView enclosure = ClientState.snapshot().enclosure();
        boolean pending = ClientState.enclosurePending();
        if (enclosure != displayedEnclosure || pending != displayedEnclosurePending) {
            // Snapshots carry a new but often equal view; only a real change rebuilds the rows.
            boolean same = pending == displayedEnclosurePending && Objects.equals(displayedEnclosure, enclosure);
            displayedEnclosure = enclosure;
            displayedEnclosurePending = pending;
            if (!same) {
                enclosureList.update(enclosure != null && enclosure.status().enclosed()
                        ? enclosure.animals() : List.of());
                updatePairRecommendation();
            }
        }
        if (shownPairingGoal != ClientPanel.pairingGoal()) updatePairRecommendation();
        enclosureList.updateSelection();
        updateHeader();
        updateEnclosureActions();
    }

    private void updateHeader() {
        String restriction = ClientState.clientOnly() ? ClientState.serverToolsRestriction() : null;
        HorsePairing.Goal goal = ClientPanel.pairingGoal();
        if (headerReady && headerEnclosure == displayedEnclosure && headerPending == displayedEnclosurePending
                && headerPair == recommendedPair && headerGoal == goal && Objects.equals(headerRestriction, restriction)) {
            return;
        }
        headerReady = true;
        headerEnclosure = displayedEnclosure;
        headerPending = displayedEnclosurePending;
        headerPair = recommendedPair;
        headerGoal = goal;
        headerRestriction = restriction;

        boolean hasView = displayedEnclosure != null;
        boolean closed = hasView && displayedEnclosure.status().enclosed();
        int horses = 0;
        if (closed) for (EnclosureAnimal animal : displayedEnclosure.animals()) if (animal.horse() != null) horses++;
        hasTwoHorses = horses >= 2;
        String text;
        if (displayedEnclosurePending) text = "Scanning enclosure…";
        else if (hasView) text = EnclosureText.title(displayedEnclosure);
        else text = restriction != null ? restriction : "Pick a fence to inspect an enclosure";
        title = fit(text, innerWidth());
        boolean wandering = closed && displayedEnclosure.status() == EnclosureStatus.CLOSED_TO_WANDERING;
        titleColor = !closed ? PanelStyle.WHITE : wandering ? EnclosureOverlay.AI_EDGE_COLOR : PanelStyle.ACCENT;
        var line = closed && !displayedEnclosurePending ? EnclosureText.summary(displayedEnclosure, PanelText::typeName) : null;
        summary = line == null ? "" : fit(line.text(), innerWidth());
        summaryColor = line == null ? PanelStyle.MUTED : switch (line.tone()) {
            case PLAIN -> PanelStyle.MUTED;
            case AI_ONLY -> EnclosureOverlay.AI_EDGE_COLOR;
            case ESCAPE -> EnclosureOverlay.ESCAPE_COLOR;
        };
        noteHint = hasView && !displayedEnclosure.note().isBlank()
                ? Component.literal(EnclosureText.details(displayedEnclosure, PanelText::typeName)) : null;
        choiceHint = null;
        noteLines = List.of();
        pairNames = null;
        pairDetail = null;
        if (recommendedPair == null) {
            if (horses > 0) {
                choiceHint = fit("Choose two healthy, tamed adult horses", innerWidth());
            } else if (hasView && !closed && !displayedEnclosurePending && noteHint != null) {
                var lines = font.split(Component.literal(displayedEnclosure.note()), innerWidth());
                noteLines = lines.subList(0, Math.min(4, lines.size()));
            }
            return;
        }
        HorsePairing.Pair pair = recommendedPair;
        int room = innerWidth() - highlightPairButton.getWidth() - GAP;
        pairNames = fit(pair.first().name() + " + " + pair.second().name(), room);
        String readiness = pair.ready() ? "Ready to breed"
                : pair.first().horse().loveTicks() > 0 ? "Feed " + pair.second().name()
                : pair.second().horse().loveTicks() > 0 ? "Feed " + pair.first().name() : "Feed both horses";
        var prediction = pair.prediction();
        String expected = switch (goal) {
            case HEALTH -> String.format(Locale.ROOT, "%.1f HP", prediction.health().expected());
            case SPEED -> String.format(Locale.ROOT, "%.3f speed", prediction.speed().expected());
            case JUMP -> String.format(Locale.ROOT, "%.3f jump", prediction.jump().expected());
            case BALANCED -> "Balanced pair";
        };
        pairDetail = fit(readiness + " · " + expected, room);
    }

    private void scanEnclosure() {
        if (ClientState.hasEnclosureAnchor()) ClientState.refreshEnclosure();
        else ClientPanel.pickInWorld();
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

    private void updateEnclosureActions() {
        boolean closed = displayedEnclosure != null && displayedEnclosure.status().enclosed();
        Component stale = displayedEnclosurePending ? Reasons.ENCLOSURE_PENDING
                : ClientState.isFresh() ? null : Reasons.NOT_FRESH;
        Component restriction = Reasons.serverTools();
        for (HorsePairing.Goal goal : HorsePairing.Goal.values()) {
            IconButton button = pairingGoalButtons.get(goal.ordinal());
            button.visible = hasTwoHorses;
            boolean chosen = goal == ClientPanel.pairingGoal();
            Availability.apply(button, stale, goalHelp.get(goal.ordinal()));
            // The chosen goal is marked rather than clickable again.
            if (chosen) button.active = false;
            button.setMarked(chosen);
        }
        highlightPairButton.visible = recommendedPair != null;
        Availability.apply(highlightPairButton, restriction != null ? restriction : stale, HIGHLIGHT_HELP);
        boolean highlighted = recommendedPair != null
                && ClientState.pairHighlighted(recommendedPair.first().id(), recommendedPair.second().id());
        highlightPairButton.setMessage(highlighted ? HIDE_PAIR : HIGHLIGHT_PAIR);
        Availability.apply(enclosureScanButton, restriction != null ? restriction
                : displayedEnclosurePending ? Reasons.ENCLOSURE_PENDING : null,
                ClientState.hasEnclosureAnchor() ? RESCAN_HELP : PICK_HELP);
        enclosureScanButton.setMessage(ClientState.hasEnclosureAnchor() ? RESCAN : PICK_FENCE);
        Availability.apply(enclosureClearButton, ClientState.hasEnclosureAnchor() ? null : Reasons.NO_ENCLOSURE, CLEAR_HELP);
        Component animalBlocked = !closed ? Reasons.NO_ENCLOSURE
                : enclosureList.getSelected() == null ? Reasons.NO_ANIMAL : stale;
        Availability.apply(enclosureInspectButton, animalBlocked, INSPECT_HELP);
        Availability.apply(enclosureWanderButton, restriction != null ? restriction : animalBlocked, WANDER_HELP);
        Availability.apply(enclosureLocateButton, restriction != null ? restriction : animalBlocked, LOCATE_HELP);

        EnclosureRow selected = enclosureList.getSelected();
        boolean located = selected != null && selected.animal.id().equals(ClientState.locatedEnclosureAnimal());
        enclosureLocateButton.setMessage(located ? hideMarker : LOCATE);
        enclosureLocateButton.setMarked(located);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, innerLeft(), contentTop(), titleColor);
        if (!summary.isEmpty()) graphics.drawString(font, summary, innerLeft(), contentTop() + SUMMARY_TOP, summaryColor);
        int hoverBottom = contentTop() + (summary.isEmpty() ? 12 : SUMMARY_TOP + 11);
        if (noteHint != null && mouseX >= innerLeft() && mouseX <= innerRight()
                && mouseY >= contentTop() && mouseY < hoverBottom) {
            host.showTooltip(noteHint);
        }
        if (choiceHint != null) graphics.drawString(font, choiceHint, innerLeft(), contentTop() + GOALS_TOP + 28, PanelStyle.MUTED);
        for (int i = 0; i < noteLines.size(); i++) {
            graphics.drawString(font, noteLines.get(i), innerLeft(), contentTop() + 13 + i * 11, PanelStyle.MUTED, false);
        }
        if (pairNames != null) {
            graphics.drawString(font, pairNames, innerLeft(), contentTop() + GOALS_TOP + 26, PanelStyle.WHITE);
            graphics.drawString(font, pairDetail, innerLeft(), contentTop() + GOALS_TOP + 37, PanelStyle.MUTED);
        }
    }

    private final class EnclosureList extends RowList<EnclosureRow> {
        EnclosureList(int y, int height) {
            super(minecraft(), innerLeft(), y, innerWidth(), height);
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
                    : displayedEnclosure != null && displayedEnclosure.status().enclosed() ? "No animals inside"
                    : displayedEnclosure == null && ClientState.serverToolsAvailable() ? "Click a fence, wall, or gate" : "";
            if (!label.isBlank()) graphics.drawCenteredString(font, label, getX() + getWidth() / 2, getY() + 9, PanelStyle.MUTED);
        }
    }

    private final class EnclosureRow extends ObjectSelectionList.Entry<EnclosureRow> {
        private EnclosureAnimal animal;
        private final ItemStack icon;
        private long lastClick = -1;
        private EnclosureAnimal textFor;
        private boolean textPair, textLocated;
        private int textWidth = -1, labelColor, stateColor = PanelStyle.MUTED;
        private String label = "", state = "";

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
            if (animal != textFor || pair != textPair || located != textLocated || width != textWidth) {
                // Rebuilt when the animal's data or markers change, not every frame.
                textFor = animal;
                textPair = pair;
                textLocated = located;
                textWidth = width;
                labelColor = located ? OverlayRenderer.ENCLOSURE_LOCATE_COLOR
                        : pair ? OverlayRenderer.PAIR_HIGHLIGHT_COLOR : PanelStyle.WHITE;
                label = fit(animal.name() + (pair ? " · Pair" : "") + (located ? " · Located" : ""), width - 24);
                state = fit(EnclosureText.animalStatus(animal, typeName(animal.type())), width - 24);
                stateColor = animal.wantsOut() ? EnclosureOverlay.AI_EDGE_COLOR : PanelStyle.MUTED;
            }
            graphics.drawString(font, label, x + 22, y + 2, labelColor);
            graphics.drawString(font, state, x + 22, y + 13, stateColor);
        }
    }
}
