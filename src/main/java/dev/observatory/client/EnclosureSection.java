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
import dev.observatory.model.InspectionData.HorseView;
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
    private static final Tooltip INSPECT_HELP = Tooltip.create(Component.literal("Inspect the selected animal"));
    private final List<Tooltip> goalHelp = new ArrayList<>();
    private final List<IconButton> pairingGoalButtons = new ArrayList<>();
    private EnclosureList enclosureList;
    private Button enclosureClearButton, highlightPairButton, enclosureInspectButton;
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
                    innerLeft() + goal.ordinal() * (goalWidth + GAP), contentTop() + 16, goalWidth,
                    () -> choosePairingGoal(goal), false);
            goalHelp.add(Tooltip.create(Component.literal("Prioritize " + titleCase(goal.name()).toLowerCase(Locale.ROOT))));
            goalButton.setTooltip(goalHelp.get(goal.ordinal()));
            pairingGoalButtons.add(host.place(goalButton));
        }
        int highlightWidth = 99;
        highlightPairButton = host.place(button("Highlight pair", innerRight() - highlightWidth,
                contentTop() + 40, highlightWidth, this::togglePairHighlight));
        highlightPairButton.setTooltip(HIGHLIGHT_HELP);

        int listTop = contentTop() + 64;
        enclosureList = host.place(new EnclosureList(listTop, footer() - listTop - 4));
        int actionWidth = (innerWidth() - 72 - 4 * GAP) / 4;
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
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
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
        boolean closed = displayedEnclosure != null && displayedEnclosure.status() == EnclosureStatus.CLOSED;
        Component stale = displayedEnclosurePending ? Reasons.ENCLOSURE_PENDING
                : ClientState.isFresh() ? null : Reasons.NOT_FRESH;
        Component restriction = Reasons.serverTools();
        boolean hasTwoHorses = closed && displayedEnclosure.animals().stream()
                .filter(animal -> animal.horse() != null).limit(2).count() == 2;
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
        highlightPairButton.setMessage(Component.literal(highlighted ? "Hide pair" : "Highlight pair"));
        Availability.apply(enclosureScanButton, restriction != null ? restriction
                : displayedEnclosurePending ? Reasons.ENCLOSURE_PENDING : null,
                ClientState.hasEnclosureAnchor() ? RESCAN_HELP : PICK_HELP);
        enclosureScanButton.setMessage(Component.literal(ClientState.hasEnclosureAnchor() ? "Rescan" : "Pick fence"));
        Availability.apply(enclosureClearButton, ClientState.hasEnclosureAnchor() ? null : Reasons.NO_ENCLOSURE, CLEAR_HELP);
        Component animalBlocked = !closed ? Reasons.NO_ENCLOSURE
                : enclosureList.getSelected() == null ? Reasons.NO_ANIMAL : stale;
        Availability.apply(enclosureInspectButton, animalBlocked, INSPECT_HELP);
        Availability.apply(enclosureLocateButton, restriction != null ? restriction : animalBlocked, LOCATE_HELP);

        EnclosureRow selected = enclosureList.getSelected();
        boolean located = selected != null && selected.animal.id().equals(ClientState.locatedEnclosureAnimal());
        String markerLabel = font.width("Hide marker") + IconButton.LABEL_PADDING <= enclosureLocateButton.getWidth()
                ? "Hide marker" : "Hide";
        enclosureLocateButton.setMessage(Component.literal(located ? markerLabel : "Locate"));
        enclosureLocateButton.setMarked(located);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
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
        graphics.drawString(font, fit(title, innerWidth()), innerLeft(), contentTop(), closed ? PanelStyle.ACCENT : PanelStyle.WHITE);
        if (hasView && !displayedEnclosure.note().isBlank() && mouseX >= innerLeft() && mouseX <= innerRight()
                && mouseY >= contentTop() && mouseY < contentTop() + 12) {
            host.showTooltip(Component.literal(displayedEnclosure.note()));
        }
        if (recommendedPair == null) {
            if (closed && displayedEnclosure.animals().stream().anyMatch(animal -> animal.horse() != null)) {
                graphics.drawString(font, fit("Choose two healthy, tamed adult horses", innerWidth()), innerLeft(),
                        contentTop() + 44, PanelStyle.MUTED);
            } else if (hasView && !closed && !displayedEnclosurePending && !displayedEnclosure.note().isBlank()) {
                drawEnclosureNote(graphics, displayedEnclosure.note());
            }
            return;
        }
        HorsePairing.Pair pair = recommendedPair;
        int room = innerWidth() - highlightPairButton.getWidth() - GAP;
        graphics.drawString(font, fit(pair.first().name() + " + " + pair.second().name(), room),
                innerLeft(), contentTop() + 42, PanelStyle.WHITE);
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
        graphics.drawString(font, fit(readiness + " · " + expected, room), innerLeft(), contentTop() + 53, PanelStyle.MUTED);
    }

    private void drawEnclosureNote(GuiGraphics graphics, String text) {
        var lines = font.split(Component.literal(text), innerWidth());
        for (int i = 0; i < Math.min(3, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), innerLeft(), contentTop() + 17 + i * 11, PanelStyle.MUTED, false);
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
                    : displayedEnclosure != null && displayedEnclosure.status() == EnclosureStatus.CLOSED ? "No animals inside"
                    : displayedEnclosure == null && ClientState.serverToolsAvailable() ? "Click a fence, wall, or gate" : "";
            if (!label.isBlank()) graphics.drawCenteredString(font, label, getX() + getWidth() / 2, getY() + 9, PanelStyle.MUTED);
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
            int color = located ? OverlayRenderer.ENCLOSURE_LOCATE_COLOR : pair ? OverlayRenderer.PAIR_HIGHLIGHT_COLOR : PanelStyle.WHITE;
            String label = animal.name() + (pair ? " · Pair" : "") + (located ? " · Located" : "");
            graphics.drawString(font, fit(label, width - 24), x + 22, y + 2, color);
            String state = typeName(animal.type());
            HorseView horse = animal.horse();
            if (horse != null) {
                state += animal.age() < 0 ? " · Foal" : animal.age() > 0 ? " · Cooldown"
                        : !horse.tamed() ? " · Untamed" : !horse.fullHealth() ? " · Injured" : horse.mounted() ? " · Mounted"
                        : horse.loveTicks() > 0 ? " · In love" : " · Eligible for breeding";
            }
            graphics.drawString(font, fit(state, width - 24), x + 22, y + 13, PanelStyle.MUTED);
        }
    }
}
