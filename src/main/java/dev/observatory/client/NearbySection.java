package dev.observatory.client;

import static dev.observatory.client.PanelText.angerColor;
import static dev.observatory.client.PanelText.angerLabel;
import static dev.observatory.client.PanelText.categoryFromId;
import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.targetName;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.RowList;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.List;
import java.util.Objects;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/** Nearby: the filterable list of observed mobs. */
final class NearbySection extends AbstractSection {
    private CycleButton<NearbyCategory> categoryButton;
    private EditBox searchField;
    private MobList nearby;
    private Button inspectButton;
    private Snapshot displayed;
    private NearbyCategory shownCategory;
    private String shownSearch;

    NearbySection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        shownCategory = ClientPanel.category();
        shownSearch = ClientPanel.search();
        int categoryWidth = Math.min(108, innerWidth() / 2);
        categoryButton = host.place(CycleButton.builder(PanelText::categoryLabel).withValues(NearbyCategory.values())
                .withInitialValue(ClientPanel.category()).displayOnlyValue()
                .create(innerLeft(), contentTop(), categoryWidth, BUTTON_HEIGHT, Component.literal("Mob category"),
                        (button, selected) -> ClientPanel.setFilter(selected, ClientPanel.search())));
        int x = innerLeft() + categoryWidth + GAP;
        searchField = host.place(new EditBox(font, x, contentTop(), innerRight() - x, BUTTON_HEIGHT,
                Component.literal("Search nearby mobs")));
        searchField.setMaxLength(64);
        searchField.setHint(Component.literal("Search name or type"));
        searchField.setValue(ClientPanel.search());
        searchField.setResponder(value -> ClientPanel.setFilter(ClientPanel.category(), value));
        int listTop = contentTop() + 37;
        nearby = host.place(new MobList(listTop, footer() - listTop - 4));
        inspectButton = host.place(button("Inspect", innerRight() - 150, footer(), 72, this::inspectHighlighted));
        var pick = host.place(new IconButton("Pick in world", Items.SPYGLASS, innerLeft(), footer(), 111,
                ClientPanel::pickInWorld, false));
        pick.setTooltip(Tooltip.create(Component.literal("Click a mob or fence in the world")));
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (changed) {
            displayed = snapshot;
            updateNearby(false);
        }
        if (!Objects.equals(shownSearch, ClientPanel.search()) || shownCategory != ClientPanel.category()) {
            shownSearch = ClientPanel.search();
            shownCategory = ClientPanel.category();
            categoryButton.setValue(shownCategory);
            if (!searchField.getValue().equals(shownSearch)) searchField.setValue(shownSearch);
            updateNearby(true);
        }
        nearby.updateSelection();
        inspectButton.active = nearby.getSelected() != null && ClientState.isFresh();
    }

    private void updateNearby(boolean resetScroll) {
        nearby.update(ClientPanel.matchingMobs(ClientState.snapshot().mobs()), resetScroll);
    }

    private void inspectHighlighted() { ClientPanel.inspectHighlightedMob(); }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        int count = nearby.children().size();
        int total = displayed.mobs().size();
        String summary = count == total ? total + " reported" : count + " of " + total + " reported";
        int y = contentTop() + 24;
        graphics.drawString(font, summary, innerLeft(), y, PanelStyle.MUTED);
        if (mouseX >= innerLeft() && mouseX <= innerLeft() + font.width(summary) && mouseY >= y && mouseY < y + 10
                && !displayed.message().isBlank()) {
            host.showTooltip(Component.literal(displayed.message()));
        }
    }

    private final class MobList extends RowList<MobRow> {
        MobList(int y, int height) {
            super(minecraft(), innerLeft(), y, innerWidth(), height);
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
                graphics.drawCenteredString(font, line, center, y, PanelStyle.MUTED);
                y += 11;
            }
            if (ready && y + 11 <= getBottom()) {
                String hint = displayed.mobs().isEmpty() ? "Move closer to a mob or increase the overlay radius."
                        : "Try a different category or search.";
                graphics.drawCenteredString(font, fit(hint, getWidth() - 12), center, y + 2, PanelStyle.MUTED);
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
            graphics.drawString(font, fit(mob.name() + (pinned ? "  •  Pinned" : ""), width - 24), x + 22, y + 2, PanelStyle.WHITE);
            String info = typeName(mob.type()) + " · " + status();
            int color = mob.warden() != null ? angerColor(mob.warden())
                    : mob.attackTarget() != null ? OverlayRenderer.ATTACK_TARGET_COLOR : PanelStyle.MUTED;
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
}
