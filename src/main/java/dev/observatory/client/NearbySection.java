package dev.observatory.client;

import static dev.observatory.client.PanelText.angerColor;
import static dev.observatory.client.PanelText.angerLabel;
import static dev.observatory.client.PanelText.categoryFromId;
import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.targetName;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.FittedText;

import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.RowList;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerRow;
import java.util.List;
import java.util.Objects;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;

import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** Nearby: the filterable list of observed mobs and loaded monster spawners. */
final class NearbySection extends AbstractSection {
    private static final int MIN_SEARCH_WIDTH = 90;
    private static final int CHIP_HEIGHT = 12;
    private static final Component PIN = Component.translatable("observatory_debug.nearby.pin");
    private static final Component PINNED = Component.translatable("observatory_debug.nearby.pinned");
    private static final Component PIN_HINT = Component.translatable("observatory_debug.nearby.pin.tooltip");
    private static final Component UNPIN_HINT = Component.translatable("observatory_debug.nearby.unpin.tooltip");
    private int chipWidth;
    private static final Tooltip INSPECT_HELP = Tooltip.create(Component.translatable("observatory_debug.nearby.inspect.tooltip"));
    private static final Tooltip CHECK_SPAWNER_HELP = Tooltip.create(
            Component.translatable("observatory_debug.nearby.spawner.inspect.tooltip"));
    private static final String SPAWNERS_TRUNCATED =
            Component.translatable("observatory_debug.nearby.spawners.truncated").getString();
    private static final Tooltip SORT_HELP = Tooltip.create(
            Component.translatable("observatory_debug.nearby.sort.tooltip"));
    private CycleButton<NearbyCategory> categoryButton;
    private CycleButton<NearbyOrder.Sort> sortButton;
    private EditBox searchField;
    private NearbyList nearby;
    private Button inspectButton;
    private Snapshot displayed;
    private NearbyCategory shownCategory;
    private String shownSearch;
    private String summary = "";
    private int summaryCount = -1, summaryTotal = -1;
    private boolean summaryTruncated;
    private Component messageHint = Component.empty();

    NearbySection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        shownCategory = ClientPanel.category();
        shownSearch = ClientPanel.search();
        chipWidth = Math.max(font.width(PIN), font.width(PINNED)) + 8;
        int categoryWidth = Math.min(108, innerWidth() / 2);
        categoryButton = host.place(CycleButton.builder(PanelText::categoryLabel).withValues(NearbyCategory.values())
                .withInitialValue(ClientPanel.category()).displayOnlyValue()
                .create(innerLeft(), contentTop(), categoryWidth, BUTTON_HEIGHT, Component.literal("Nearby category"),
                        (button, selected) -> ClientPanel.setFilter(selected, ClientPanel.search())));
        int x = innerLeft() + categoryWidth + GAP;
        int sortWidth = 12;
        for (NearbyOrder.Sort sort : NearbyOrder.Sort.values()) sortWidth = Math.max(sortWidth, font.width(sortLabel(sort)) + 12);
        if (innerRight() - x - sortWidth - GAP >= MIN_SEARCH_WIDTH) {
            sortButton = host.place(CycleButton.builder(NearbySection::sortLabel).withValues(NearbyOrder.Sort.values())
                    .withInitialValue(ClientPanel.nearbySort()).displayOnlyValue()
                    .withTooltip(sort -> SORT_HELP)
                    .create(x, contentTop(), sortWidth, BUTTON_HEIGHT, Component.translatable("observatory_debug.nearby.sort"),
                            (button, sort) -> {
                                ClientPanel.setNearbySort(sort);
                                updateNearby(true);
                            }));
            x += sortWidth + GAP;
        }
        searchField = host.place(new EditBox(font, x, contentTop(), innerRight() - x, BUTTON_HEIGHT,
                Component.literal("Search nearby mobs and spawners")));
        searchField.setMaxLength(64);
        searchField.setHint(Component.literal("Search name or type"));
        searchField.setValue(ClientPanel.search());
        searchField.setResponder(value -> ClientPanel.setFilter(ClientPanel.category(), value));
        int listTop = contentTop() + 37;
        nearby = host.place(new NearbyList(listTop, footer() - listTop - 4));
        inspectButton = host.place(button("Inspect", innerRight() - 150, footer(), 72, this::inspectHighlighted));
        var pick = host.place(new IconButton("Pick in world", Items.SPYGLASS, innerLeft(), footer(), 111,
                ClientPanel::pickInWorld, false));
        pick.setTooltip(Tooltip.create(Component.translatable("observatory_debug.nearby.pick.tooltip")));
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (changed) {
            displayed = snapshot;
            messageHint = Component.literal(snapshot.message());
            updateNearby(false);
        }
        if (sortButton != null && sortButton.getValue() != ClientPanel.nearbySort()) {
            sortButton.setValue(ClientPanel.nearbySort());
            updateNearby(true);
        }
        if (!Objects.equals(shownSearch, ClientPanel.search()) || shownCategory != ClientPanel.category()) {
            shownSearch = ClientPanel.search();
            shownCategory = ClientPanel.category();
            categoryButton.setValue(shownCategory);
            if (!searchField.getValue().equals(shownSearch)) searchField.setValue(shownSearch);
            updateNearby(true);
        }
        nearby.updateSelection();
        Availability.apply(inspectButton, nearby.getSelected() == null ? Reasons.NO_ROW : Reasons.live(),
                nearby.getSelected() instanceof SpawnerEntry ? CHECK_SPAWNER_HELP : INSPECT_HELP);
    }

    @Override public GuiEventListener initialFocus() { return searchField; }

    private void updateNearby(boolean resetScroll) {
        // Order every reported row first, so changing the filter never reshuffles the rows that remain.
        Snapshot snapshot = ClientState.snapshot();
        List<NearbyRow> ordered = NearbyOrder.arrange(ClientPanel.nearbyOrder(), NearbyRows.of(snapshot),
                ClientPanel.nearbySort(), viewer());
        // A waiting or expired snapshot has no rows; keep the order for when they are reported again.
        if ("ok".equals(snapshot.status())) ClientPanel.setNearbyOrder(NearbyOrder.keys(ordered));
        nearby.update(NearbyRows.matching(ordered, ClientPanel.category(), ClientPanel.search()), resetScroll);
    }

    private Point viewer() {
        var player = minecraft().player;
        return player == null ? new Point(0, 0, 0) : new Point(player.getX(), player.getY(), player.getZ());
    }

    private static Component sortLabel(NearbyOrder.Sort sort) {
        return Component.translatable(switch (sort) {
            case KEPT -> "observatory_debug.nearby.sort.kept";
            case NEAREST -> "observatory_debug.nearby.sort.nearest";
            case NAME -> "observatory_debug.nearby.sort.name";
        });
    }

    private void inspectHighlighted() { ClientPanel.inspectHighlightedRow(); }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        int count = nearby.children().size();
        int total = displayed.mobs().size() + displayed.spawners().rows().size();
        boolean truncated = displayed.spawners().truncated();
        if (count != summaryCount || total != summaryTotal || truncated != summaryTruncated) {
            summaryCount = count;
            summaryTotal = total;
            summaryTruncated = truncated;
            summary = (count == total ? total + " reported" : count + " of " + total + " reported")
                    + (truncated ? " · " + SPAWNERS_TRUNCATED : "");
        }
        int y = contentTop() + 24;
        graphics.drawString(font, summary, innerLeft(), y, PanelStyle.MUTED);
        if (mouseX >= innerLeft() && mouseX <= innerLeft() + font.width(summary) && mouseY >= y && mouseY < y + 10
                && !displayed.message().isBlank()) {
            host.showTooltip(messageHint);
        }
    }

    private final class NearbyList extends RowList<NearbyEntry> {
        NearbyList(int y, int height) {
            super(minecraft(), innerLeft(), y, innerWidth(), height);
        }

        @Override protected Object keyOf(NearbyEntry row) { return row.key(); }
        @Override protected void onChosen(NearbyEntry row) { ClientPanel.setNearbyRow(row == null ? null : row.key()); }

        void update(List<NearbyRow> rows, boolean resetScroll) {
            reconcile(rows, NearbyRow::key, row -> switch (row) {
                case NearbyRow.OfMob mob -> new MobRow(mob.mob());
                case NearbyRow.OfSpawner spawner -> new SpawnerEntry(spawner.spawner());
            }, NearbyEntry::refresh);
            updateSelection();
            if (resetScroll) setScrollAmount(0);
            else clampScrollAmount();
        }

        void updateSelection() { showSelected(ClientPanel.highlightedNearbyKey()); }

        @Override
        protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
            if (!children().isEmpty()) return;
            boolean ready = "ok".equals(displayed.status());
            boolean spawnersOnly = ClientPanel.category() == NearbyCategory.SPAWNERS;
            boolean nothingReported = spawnersOnly ? displayed.spawners().rows().isEmpty()
                    : displayed.mobs().isEmpty() && displayed.spawners().rows().isEmpty();
            String message = !ready ? displayed.message()
                    : spawnersOnly && nothingReported ? "No loaded monster spawner is reported nearby."
                    : spawnersOnly ? "No reported spawners match this search."
                    : nothingReported ? "No mobs are reported nearby." : "No reported mobs match this filter.";
            if (message.isBlank()) message = "Waiting for nearby mobs…";
            int y = getY() + 8;
            int center = getX() + getWidth() / 2;
            for (FormattedCharSequence line : font.split(Component.literal(message), getWidth() - 12)) {
                if (y + 9 > getBottom()) return;
                graphics.drawCenteredString(font, line, center, y, PanelStyle.MUTED);
                y += 11;
            }
            if (ready && y + 11 <= getBottom()) {
                String hint = !nothingReported ? "Try a different category or search."
                        : !spawnersOnly ? "Move closer to a mob or increase the overlay radius."
                        // Spawner rows come from the server; the client view has none to show.
                        : ClientState.clientOnly() ? ClientState.serverToolsRestriction()
                        : "Move closer to a spawner or increase the overlay radius.";
                graphics.drawCenteredString(font, fit(hint, getWidth() - 12), center, y + 2, PanelStyle.MUTED);
            }
        }

        @Override
        public boolean keyPressed(int key, int scanCode, int modifiers) {
            if (key == GLFW.GLFW_KEY_P && getSelected() instanceof MobRow mob) {
                mob.togglePin();
                return true;
            }
            if (inspectButton.active && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE)) {
                inspectHighlighted();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }
    }

    /** What every Nearby row shares: its key, its distance and a double-click that inspects it. */
    private abstract class NearbyEntry extends ObjectSelectionList.Entry<NearbyEntry> {
        private long lastClick = -1;
        private int shownDistance = -1;
        private String distanceText = "";

        abstract Object key();
        abstract void refresh(NearbyRow row);
        abstract Point position();

        /** True when the click landed on a control inside the row rather than on the row itself. */
        boolean clickedControl(double mouseX, double mouseY) { return false; }

        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            if (clickedControl(mouseX, mouseY)) return true;
            long now = Util.getMillis();
            boolean inspect = nearby.getSelected() == this && lastClick >= 0 && now - lastClick < 325;
            lastClick = now;
            nearby.setSelected(this);
            if (inspect && ClientState.isFresh()) inspectHighlighted();
            return true;
        }

        /** Whole blocks from the viewer to the row's last observed position. */
        int distance() {
            var player = minecraft().player;
            if (player == null) return 0;
            Point position = position();
            double dx = player.getX() - position.x(), dy = player.getY() - position.y(), dz = player.getZ() - position.z();
            return (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
        }

        String distanceText() {
            int distance = distance();
            if (distance != shownDistance) {
                shownDistance = distance;
                distanceText = Component.translatable("observatory_debug.nearby.distance", distance).getString();
            }
            return distanceText;
        }
    }

    /** A loaded monster spawner. Inspecting it checks that spawner in the World tab; it has no pin. */
    private final class SpawnerEntry extends NearbyEntry {
        private SpawnerRow spawner;
        private final ItemStack icon = new ItemStack(Items.SPAWNER);
        private final FittedText fittedName = new FittedText();
        private final FittedText fittedInfo = new FittedText();
        private SpawnerRow textFor;
        private String name = "", info = "";

        SpawnerEntry(SpawnerRow spawner) { this.spawner = spawner; }

        @Override Object key() { return spawner.block(); }
        @Override void refresh(NearbyRow row) { spawner = ((NearbyRow.OfSpawner) row).spawner(); }
        @Override Point position() { return spawner.center(); }

        @Override public Component getNarration() {
            return Component.literal(SpawnerText.name(spawner) + ", " + SpawnerText.status(spawner) + ", ")
                    .append(Component.translatable("observatory_debug.nearby.distance.narration", distance()))
                    .append(". ").append(Component.translatable("observatory_debug.nearby.spawner.row"));
        }

        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && nearby.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            graphics.renderItem(icon, x + 1, y + 3);
            if (spawner != textFor) {
                // Rebuilt once per snapshot rather than every frame.
                textFor = spawner;
                name = SpawnerText.name(spawner);
                info = SpawnerText.info(spawner);
            }
            String distance = distanceText();
            int right = x + width - 6;
            graphics.drawString(font, distance, right - font.width(distance), y + 2, PanelStyle.MUTED);
            int nameRoom = right - font.width(distance) - 6 - (x + 22);
            graphics.drawString(font, fittedName.fit(font, name, nameRoom), x + 22, y + 2, PanelStyle.WHITE);
            graphics.drawString(font, fittedInfo.fit(font, info, right - (x + 22)), x + 22, y + 13,
                    SpawnerText.statusColor(spawner));
        }
    }

    private final class MobRow extends NearbyEntry {
        private MobView mob;
        private final ItemStack icon;
        private int chipLeft = Integer.MIN_VALUE, chipTop = Integer.MIN_VALUE;
        private final FittedText fittedName = new FittedText();
        private final FittedText fittedInfo = new FittedText();
        private MobView textFor;
        private boolean textClientOnly;
        private String info = "";
        private int infoColor;

        MobRow(MobView mob) {
            this.mob = mob;
            icon = PanelIcons.mob(mob.type(), categoryFromId(mob.category()));
        }

        @Override Object key() { return mob.id(); }
        @Override void refresh(NearbyRow row) { mob = ((NearbyRow.OfMob) row).mob(); }
        @Override Point position() { return mob.position(); }

        @Override public Component getNarration() {
            return Component.literal(mob.name() + ", " + typeName(mob.type()) + ", " + status() + ", ")
                    .append(Component.translatable("observatory_debug.nearby.distance.narration", distance()))
                    .append(". ").append(Component.translatable(ClientState.isPinned(mob.id())
                            ? "observatory_debug.nearby.row.pinned" : "observatory_debug.nearby.row.unpinned"));
        }

        void togglePin() {
            ClientState.setPinned(mob.id(), !ClientState.isPinned(mob.id()));
        }

        private boolean overChip(double mouseX, double mouseY) {
            return mouseX >= chipLeft && mouseX < chipLeft + chipWidth && mouseY >= chipTop && mouseY < chipTop + CHIP_HEIGHT;
        }

        @Override boolean clickedControl(double mouseX, double mouseY) {
            if (!overChip(mouseX, mouseY)) return false;
            togglePin();
            minecraft().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
            return true;
        }

        @Override
        public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && nearby.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            graphics.renderItem(icon, x + 1, y + 3);
            String distanceText = distanceText();
            // A pin chip on the right: always shown when pinned, otherwise on the hovered or highlighted row.
            chipLeft = x + width - 6 - chipWidth;
            chipTop = y + (height - CHIP_HEIGHT) / 2;
            boolean pinned = ClientState.isPinned(mob.id());
            boolean overChip = hovered && overChip(mouseX, mouseY);
            if (pinned || hovered || nearby.getSelected() == this) {
                int chipColor = pinned ? PanelStyle.ACCENT : PanelStyle.MUTED;
                graphics.fill(chipLeft, chipTop, chipLeft + chipWidth, chipTop + CHIP_HEIGHT, overChip ? 0x50FFFFFF : 0x80000000);
                graphics.renderOutline(chipLeft, chipTop, chipWidth, CHIP_HEIGHT, 0xFF000000 | chipColor);
                graphics.drawCenteredString(font, pinned ? PINNED : PIN, chipLeft + chipWidth / 2, chipTop + 2, chipColor);
            }
            if (overChip) host.showTooltip(pinned ? UNPIN_HINT : PIN_HINT);
            int right = chipLeft - 6;
            graphics.drawString(font, distanceText, right - font.width(distanceText), y + 2, PanelStyle.MUTED);
            int nameRoom = right - font.width(distanceText) - 6 - (x + 22);
            graphics.drawString(font, fittedName.fit(font, mob.name(), nameRoom), x + 22, y + 2, PanelStyle.WHITE);
            boolean clientOnly = ClientState.clientOnly();
            if (mob != textFor || clientOnly != textClientOnly) {
                // Rebuilt once per snapshot rather than every frame.
                textFor = mob;
                textClientOnly = clientOnly;
                info = typeName(mob.type()) + " · " + status();
                infoColor = mob.warden() != null ? angerColor(mob.warden())
                        : mob.attackTarget() != null ? OverlayRenderer.ATTACK_TARGET_COLOR : PanelStyle.MUTED;
            }
            graphics.drawString(font, fittedInfo.fit(font, info, right - (x + 22)), x + 22, y + 13, infoColor);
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
}
