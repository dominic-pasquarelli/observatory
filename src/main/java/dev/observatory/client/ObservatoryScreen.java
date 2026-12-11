package dev.observatory.client;

import static dev.observatory.client.PanelText.tabName;
import static dev.observatory.client.PanelText.titleCase;

import com.mojang.blaze3d.platform.InputConstants;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.Snapshot;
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
import org.lwjgl.glfw.GLFW;

/**
 * In-world inspector using the same widgets and textures as Minecraft menus. The screen owns
 * the frame, title row, tab bar and footer; the active tab's {@link PanelSection} owns the rest.
 */
public final class ObservatoryScreen extends Screen implements PanelHost {
    private static final int GAP = PanelStyle.GAP;
    private static final int BUTTON_HEIGHT = PanelStyle.BUTTON_HEIGHT;
    private static final Component EXPORT_LABEL = Component.translatable("observatory_debug.export.button");
    private static final Component SAVING_LABEL = Component.translatable("observatory_debug.export.saving");
    private static final Tooltip EXPORT_HELP = Tooltip.create(Component.translatable("observatory_debug.export.tooltip"));
    private Tab tab;
    private boolean chooseWorldLayer;
    private boolean closing;
    private PanelLayout layout;
    private PanelSection section;
    private Snapshot displayed;
    private Button exportButton;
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
        layout = PanelLayout.centered(width, height);
        displayed = null;
        exportButton = null;

        addExportButton();
        addNavigationButton();
        addTabs();
        section = createSection();
        section.init();
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> closePanel())
                .bounds(layout.innerRight() - 72, layout.footer(), 72, BUTTON_HEIGHT).build());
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
            case BEES -> new ApiarySection(this, layout);
            case VILLAGE -> new VillageSection(this, layout);
        };
    }

    private void addExportButton() {
        int x = layout.innerLeft() + font.width(getTitle()) + 10;
        int buttonWidth = Math.max(font.width(EXPORT_LABEL), font.width(SAVING_LABEL)) + 16;
        if (x + buttonWidth + 10 > layout.innerRight() - font.width("Server data · Waiting")) return;
        exportButton = addRenderableWidget(Button.builder(EXPORT_LABEL, button -> ClientSnapshotExport.request())
                .bounds(x, layout.top() + 3, buttonWidth, 18).build());
        exportButton.setTooltip(EXPORT_HELP);
    }

    private void addNavigationButton() {
        var title = Component.literal("Navigation");
        int x = exportButton == null ? layout.innerLeft() + font.width(getTitle()) + 10 : exportButton.getRight() + GAP;
        int buttonWidth = font.width(title) + 12;
        if (x + buttonWidth + GAP > layout.innerRight() - font.width("Server data · Waiting")) return;
        var navigation = addRenderableWidget(Button.builder(title, button -> NavigationClient.open())
                .bounds(x, layout.top() + 3, buttonWidth, 18).build());
        navigation.setTooltip(Tooltip.create(Component.literal("Show shared pins and saved approaches.")));
    }

    private void addTabs() {
        Tab[] tabs = Tab.values();
        int innerWidth = layout.innerWidth();
        int labelSpace = 0;
        for (Tab value : tabs) labelSpace += font.width(tabName(value)) + IconButton.LABEL_PADDING;
        int gap = innerWidth >= labelSpace + (tabs.length - 1) * GAP ? GAP : 3;
        int available = innerWidth - (tabs.length - 1) * gap;
        boolean icons = available >= labelSpace + tabs.length * IconButton.ICON_SPACE;
        int needed = labelSpace + (icons ? tabs.length * IconButton.ICON_SPACE : 0);
        int spare = Math.max(0, available - needed);
        int x = layout.innerLeft();
        int allocated = 0;
        for (Tab value : tabs) {
            String name = tabName(value);
            int minimum = font.width(name) + IconButton.LABEL_PADDING + (icons ? IconButton.ICON_SPACE : 0);
            int width = available >= needed
                    ? minimum + spare / tabs.length + (value.ordinal() < spare % tabs.length ? 1 : 0)
                    : (allocated + minimum) * available / needed - allocated * available / needed;
            Button button = addRenderableWidget(new IconButton(name, PanelIcons.tab(value), x, layout.top() + 23, width,
                    () -> openTab(value), tab == value, icons));
            button.setTooltip(Tooltip.create(Component.translatable("observatory_debug.tab.tooltip", name,
                    value.ordinal() + 1)));
            button.active = tab != value;
            allocated += minimum;
            x += width + gap;
        }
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
        if (exportButton != null) {
            boolean saving = ClientSnapshotExport.writing();
            Component reason = Reasons.live();
            Availability.apply(exportButton, reason == null && saving ? Reasons.SAVING : reason, EXPORT_HELP);
            exportButton.setMessage(saving ? SAVING_LABEL : EXPORT_LABEL);
        }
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

        // Use vanilla in-world texture, with the world and overlays still visible around it.
        int left = layout.left(), top = layout.top(), bottom = layout.bottom();
        graphics.fill(left - 1, top - 1, left + layout.width() + 1, bottom + 1, 0xDD111111);
        renderMenuBackground(graphics, left, top, layout.width(), bottom - top);
        graphics.drawString(font, getTitle(), layout.innerLeft(), top + 9, PanelStyle.WHITE);
        int right = layout.innerRight();
        int statusLeft = right - font.width(status);
        graphics.drawString(font, status, statusLeft, top + 9, statusLive ? PanelStyle.MUTED : PanelStyle.WARNING);
        if (ClientState.clientOnly() && mouseY >= top + 7 && mouseY < top + 20 && mouseX >= statusLeft && mouseX <= right) {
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
            Tab[] tabs = Tab.values();
            openTab(tabs[Math.floorMod(tab.ordinal() + (hasShiftDown() ? -1 : 1), tabs.length)]);
            return true;
        }
        int shortcut = key - GLFW.GLFW_KEY_1;
        if (!typing && shortcut >= 0 && shortcut < Tab.values().length
                && (modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_SUPER)) == 0) {
            openTab(Tab.values()[shortcut]);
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
