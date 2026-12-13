package dev.observatory.client;

import static dev.observatory.client.PanelText.tabName;
import static dev.observatory.client.PanelText.titleCase;

import com.mojang.blaze3d.platform.InputConstants;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.FittedText;
import dev.observatory.client.gui.NavButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * In-world inspector built from Minecraft's own widgets. The screen owns the frame, the grouped
 * navigation column, the title row and the footer; the active tab's {@link PanelSection} owns the rest.
 */
public final class ObservatoryScreen extends Screen implements PanelHost {
        private static final int BUTTON_HEIGHT = PanelStyle.BUTTON_HEIGHT;
    private static final Component EXPORT_LABEL = Component.translatable("observatory_debug.export.button");
    private static final Component SAVING_LABEL = Component.translatable("observatory_debug.export.saving");
    private static final Tooltip EXPORT_HELP = Tooltip.create(Component.translatable("observatory_debug.export.tooltip"));
    private static final Component NAVIGATION_LABEL = Component.translatable("observatory_debug.navigation.button");
    /** Space between the navigation column's edges and its rows. */
    private static final int NAV_INSET = 3;
    private Tab tab;
    private boolean chooseWorldLayer;
    private boolean closing;
    private PanelLayout layout;
    private PanelSection section;
    private Snapshot displayed;
    private NavButton exportButton;
    private final List<GroupLabel> groupLabels = new ArrayList<>();
    private final List<Integer> dividers = new ArrayList<>();
    private Component heading = Component.empty(), purpose = Component.empty();
    private final FittedText fittedPurpose = new FittedText();
    private FocusKey restoreFocus;
    private String status = "";
    private boolean statusLive;
    private Component statusHelp;
    private String statusSession, statusSnapshot, statusRestriction;
    private boolean statusEnabled, statusFresh;

    public ObservatoryScreen() {
        this(false);
    }

    public ObservatoryScreen(boolean showEnclosure) {
        this(showEnclosure ? Tab.ENCLOSURE : null);
    }

    /** Opens on {@code focus}, such as the tab of a block just clicked in the world, or on the usual tab when null. */
    ObservatoryScreen(Tab focus) {
        super(Component.literal("Observatory"));
        ClientPanel.opened(focus);
    }

    @Override
    protected void init() {
        tab = ClientPanel.tab();
        chooseWorldLayer = ClientPanel.worldChooserOpen();
        layout = PanelLayout.centered(width, height, labelledSidebarWidth());
        displayed = null;
        exportButton = null;
        groupLabels.clear();
        dividers.clear();

        addNavigation();
        section = createSection();
        section.init();
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> closePanel())
                .bounds(layout.innerRight() - 72, layout.footer(), 72, BUTTON_HEIGHT).build());
        heading = Component.literal(tabName(tab));
        purpose = PanelTabs.purpose(tab);
        refresh();
    }

    private PanelSection createSection() {
        return switch (tab) {
            case NEARBY -> new NearbySection(this, layout);
            case INSPECTOR -> new InspectorSection(this, layout);
            case OVERLAYS -> new OverlaysSection(this, layout);
            case WORLD -> chooseWorldLayer ? new WorldSection.LayerPicker(this, layout) : new WorldSection(this, layout);
            case ROUTES -> new RoutesSection(this, layout);
            case ENCLOSURE -> new EnclosureSection(this, layout);
            case PALETTE -> new PaletteSection(this, layout);
            case SITE -> new SiteSection(this, layout);
            case BEES -> new ApiarySection(this, layout);
            case VILLAGE -> new VillageSection(this, layout);
        };
    }

    /** The navigation column's width when every row shows its name. */
    private int labelledSidebarWidth() {
        int widest = font.width(getTitle()) + 2 * NAV_INSET + 8;
        for (Tab value : Tab.values()) widest = Math.max(widest, NavButton.labelledWidth(font, Component.literal(tabName(value))));
        widest = Math.max(widest, NavButton.labelledWidth(font, EXPORT_LABEL));
        widest = Math.max(widest, NavButton.labelledWidth(font, SAVING_LABEL));
        widest = Math.max(widest, NavButton.labelledWidth(font, NAVIGATION_LABEL));
        return widest + 2 * NAV_INSET;
    }

    /**
     * Fills the navigation column: the grouped tabs from the top, and the two actions that are not
     * tabs (the navigation screen and the JSON export) from the bottom. Rows shrink on short windows.
     */
    private void addNavigation() {
        boolean labelled = layout.sidebarLabelled();
        int x = layout.left() + NAV_INSET;
        int rowWidth = layout.sidebar() - 2 * NAV_INSET;
        int top = layout.contentTop() + 2;
        int bottom = layout.bottom() - 6;
        int groups = PanelTabs.GROUPS.size();
        int headingHeight = labelled ? 16 : 7;
        int rows = PanelTabs.ORDER.size() + 2;
        int rowHeight = Math.clamp((bottom - top - groups * headingHeight - 6) / rows, 13, BUTTON_HEIGHT);

        int y = top;
        for (PanelTabs.Group group : PanelTabs.GROUPS) {
            if (labelled) groupLabels.add(new GroupLabel(group.title(), x + 4, y + 6));
            else if (y > top) dividers.add(y + headingHeight / 2);
            y += headingHeight;
            for (Tab value : group.tabs()) {
                String name = tabName(value);
                var button = addRenderableWidget(new NavButton(Component.literal(name), PanelIcons.tab(value), x, y,
                        rowWidth, rowHeight, labelled, () -> openTab(value)));
                button.setTooltip(Tooltip.create(Component.translatable("observatory_debug.tab.tooltip", name,
                        PanelTabs.numberOf(value))));
                // The open tab is marked rather than clickable again.
                button.setSelected(tab == value);
                button.active = tab != value;
                y += rowHeight;
            }
        }

        int toolsTop = bottom - 2 * rowHeight;
        dividers.add(toolsTop - 4);
        var navigation = addRenderableWidget(new NavButton(NAVIGATION_LABEL, Items.RECOVERY_COMPASS, x, toolsTop,
                rowWidth, rowHeight, labelled, NavigationClient::open));
        navigation.setTooltip(Tooltip.create(Component.translatable("observatory_debug.navigation.tooltip")));
        exportButton = addRenderableWidget(new NavButton(EXPORT_LABEL, Items.WRITABLE_BOOK, x, toolsTop + rowHeight,
                rowWidth, rowHeight, labelled, ClientSnapshotExport::request));
        exportButton.setTooltip(EXPORT_HELP);
    }

    @Override
    public void tick() {
        if (tab != ClientPanel.tab() || chooseWorldLayer != ClientPanel.worldChooserOpen() || section.needsRebuild()) {
            rebuildWidgets();
        }
        refresh();
    }

    private void refresh() {
        Snapshot snapshot = ClientState.snapshot();
        boolean changed = snapshot != displayed;
        if (changed) displayed = snapshot;
        section.tick(snapshot, changed);
        updateStatus();
        boolean saving = ClientSnapshotExport.writing();
        Component reason = Reasons.live();
        Availability.apply(exportButton, reason == null && saving ? Reasons.SAVING : reason, EXPORT_HELP);
        exportButton.setMessage(saving ? SAVING_LABEL : EXPORT_LABEL);
    }

    /** Rebuilds the title-row status only when one of its inputs changed. */
    private void updateStatus() {
        String session = ClientState.sessionLabel();
        String snapshotStatus = ClientState.snapshot().status();
        String restriction = ClientState.serverToolsRestriction();
        boolean enabled = ClientState.enabled, fresh = ClientState.isFresh();
        if (session.equals(statusSession) && snapshotStatus.equals(statusSnapshot) && restriction.equals(statusRestriction)
                && enabled == statusEnabled && fresh == statusFresh) return;
        statusRestriction = restriction;
        statusSession = session;
        statusSnapshot = snapshotStatus;
        statusEnabled = enabled;
        statusFresh = fresh;
        statusLive = fresh && enabled;
        status = session + " · " + (!enabled ? "Paused" : fresh ? "Live" : titleCase(ClientState.statusLabel()));
        statusHelp = Component.literal("Shows mobs your client is tracking. " + restriction);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Only the panel is covered, so the world and its overlays stay visible around it.
        int left = layout.left(), top = layout.top(), right = layout.right(), bottom = layout.bottom();
        int contentLeft = layout.contentLeft();
        graphics.fill(left - 1, top - 1, right + 1, bottom + 1, PanelStyle.FRAME_EDGE);
        graphics.fill(left, top, contentLeft, bottom, PanelStyle.SIDEBAR_FILL);
        graphics.fill(contentLeft, top, right, bottom, PanelStyle.PANEL_FILL);
        graphics.fill(contentLeft, top, contentLeft + 1, bottom, PanelStyle.DIVIDER);
        int rule = layout.contentTop() - 5;
        graphics.fill(contentLeft + 1, rule, right, rule + 1, PanelStyle.DIVIDER);

        // Navigation column: the mod's name, then the group headings between the tab rows.
        int textY = top + 8;
        if (layout.sidebarLabelled()) {
            graphics.drawString(font, getTitle(), left + NAV_INSET + 6, textY, PanelStyle.ACCENT);
            graphics.fill(left, rule, contentLeft, rule + 1, PanelStyle.DIVIDER);
        }
        for (GroupLabel label : groupLabels) graphics.drawString(font, label.text(), label.x(), label.y(), PanelStyle.FAINT, false);
        for (int y : dividers) graphics.fill(left + NAV_INSET, y, contentLeft - NAV_INSET, y + 1, PanelStyle.DIVIDER);

        // Title row: where the reader is, what it is for, and whether the data is live.
        int right0 = layout.innerRight();
        int statusLeft = right0 - font.width(status);
        int dot = statusLive ? PanelStyle.GOOD : PanelStyle.WARNING;
        graphics.fill(statusLeft - 8, textY + 2, statusLeft - 4, textY + 6, PanelStyle.opaque(dot));
        graphics.drawString(font, status, statusLeft, textY, statusLive ? PanelStyle.MUTED : PanelStyle.WARNING);
        int headingLeft = layout.innerLeft();
        graphics.drawString(font, heading, headingLeft, textY, PanelStyle.WHITE);
        int purposeLeft = headingLeft + font.width(heading) + 8;
        int purposeRoom = statusLeft - 16 - purposeLeft;
        if (purposeRoom >= 40) {
            graphics.drawString(font, fittedPurpose.fit(font, purpose.getString(), purposeRoom), purposeLeft, textY,
                    PanelStyle.FAINT, false);
        }
        if (ClientState.clientOnly() && mouseY >= top + 5 && mouseY < top + 19 && mouseX >= statusLeft - 8 && mouseX <= right0) {
            setTooltipForNextRenderPass(statusHelp);
        }

        section.renderBackground(graphics, mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        boolean typing = getFocused() instanceof EditBox box && box.canConsumeInput();
        if (!typing && ClientModEvents.OPEN.isActiveAndMatches(InputConstants.getKey(key, scanCode))) {
            closePanel();
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB && hasControlDown()) {
            openTab(PanelTabs.step(tab, hasShiftDown() ? -1 : 1));
            return true;
        }
        // Digits follow the order the navigation column shows: 1 is its first tab.
        Tab numbered = PanelTabs.byNumber(key - GLFW.GLFW_KEY_1 + 1);
        if (!typing && numbered != null
                && (modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER)) == 0) {
            openTab(numbered);
            return true;
        }
        return section.keyPressed(key, scanCode, modifiers) || super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    protected void rebuildWidgets() {
        // Tab changes, layer choices and resizes rebuild every widget; remember where the keyboard was.
        restoreFocus = FocusKey.of(getFocused());
        try {
            super.rebuildWidgets();
        } finally {
            restoreFocus = null;
        }
    }

    @Override
    protected void setInitialFocus() {
        if (restoreFocus != null && minecraft != null && minecraft.getLastInputType().isKeyboard()) {
            for (GuiEventListener child : children()) {
                if (!restoreFocus.matches(child)) continue;
                setInitialFocus(child);
                if (getFocused() != null) return;
            }
        }
        GuiEventListener focus = section.initialFocus();
        if (focus != null) setInitialFocus(focus);
        if (getFocused() == null) super.setInitialFocus();
    }

    /** A group heading in the navigation column. */
    private record GroupLabel(Component text, int x, int y) {}

    /** Identifies a widget across a rebuild by its type and label. */
    private record FocusKey(Class<?> type, String label) {
        static FocusKey of(GuiEventListener focused) {
            if (focused == null) return null;
            return new FocusKey(focused.getClass(), focused instanceof AbstractWidget widget ? widget.getMessage().getString() : "");
        }

        boolean matches(GuiEventListener candidate) {
            if (candidate.getClass() != type) return false;
            if (!(candidate instanceof AbstractWidget widget)) return true;
            return widget.active && widget.visible && widget.getMessage().getString().equals(label);
        }
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        if (chooseWorldLayer) openTab(Tab.WORLD);
        else closePanel();
    }

    @Override
    public void closePanel() { closing = true; }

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

    // PanelHost

    @Override
    public <T extends GuiEventListener & Renderable & NarratableEntry> T place(T widget) {
        return addRenderableWidget(widget);
    }

    @Override
    public Font font() { return font; }

    @Override
    public void showTooltip(Component text) { setTooltipForNextRenderPass(text); }

    @Override
    public void openTab(Tab target) { ClientPanel.changeTab(target); }
}
