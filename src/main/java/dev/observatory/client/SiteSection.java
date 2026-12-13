package dev.observatory.client;

import dev.observatory.client.gui.ConfirmButton;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.palette.site.SitePlan;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Site: plan the look of a real part of a build. Mark its corners, keep the blocks that must stay,
 * give each role of a style guide a material, paint by hand, then build it with Palette build mode.
 * The tab has four pages; each is its own {@link SitePane}, so this class only holds what they share:
 * the page buttons, the site switcher and the detail pane.
 */
final class SiteSection extends AbstractSection {
    /** The tab's pages, in order. */
    enum Page {
        AREA("Area", Items.MAP), STYLE("Style", Items.PAINTING), PAINT("Paint", Items.BRUSH), BUILD("Build", Items.BRICKS);

        final String label;
        final Item icon;

        Page(String label, Item icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    private static Page page = Page.AREA;
    private SitePane pane;
    private DetailPane details;
    private EditBox nameField;
    private Object shownKey;
    private boolean dirty;
    private SiteTools.Tool shownTool;
    private int headerY;
    private String header = "";
    private int headerColor = PanelStyle.MUTED;

    SiteSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        pane = switch (page) {
            case AREA -> new SiteAreaPane(this);
            case STYLE -> new SiteStylePane(this);
            case PAINT -> new SitePaintPane(this);
            case BUILD -> new SiteBuildPane(this);
        };
        int y = contentTop();
        addPageButtons(y);
        y += BUTTON_HEIGHT + GAP;
        addSiteRow(y);
        y += BUTTON_HEIGHT + GAP;
        headerY = y;
        y += 12;
        y = pane.init(y);
        int bottom = footer() - 4;
        if (pane.usesRest()) {
            pane.initRest(y, bottom);
        } else {
            details = host.place(new DetailPane(font, innerLeft(), y, innerWidth() - 8, Component.literal("Site")));
            details.setHeight(Math.max(17, bottom - y));
        }
        pane.addFooter(footer());
        shownKey = pane.rebuildKey();
        dirty = false;
        shownTool = SiteTools.tool();
        refresh();
    }

    private void addPageButtons(int y) {
        Page[] pages = Page.values();
        int width = (innerWidth() - (pages.length - 1) * GAP) / pages.length;
        int x = innerLeft();
        for (Page value : pages) {
            boolean current = value == page;
            var button = host.place(new IconButton(value.label, value.icon, x, y, width, () -> {
                page = value;
                rebuild();
            }, current, true));
            button.active = !current;
            x += width + GAP;
        }
    }

    /** The open site's name, then previous, next, new and delete. */
    private void addSiteRow(int y) {
        var book = SiteSession.book();
        SitePlan plan = SiteSession.plan();
        int small = BUTTON_HEIGHT;
        int newWidth = 64, deleteWidth = 56;
        int nameWidth = innerWidth() - 2 * (small + 2) - newWidth - deleteWidth - 3 * GAP;
        int x = innerLeft();
        nameField = host.place(new EditBox(font, x, y, nameWidth, BUTTON_HEIGHT, Component.literal("Site name")));
        nameField.setMaxLength(SitePlan.MAX_NAME);
        nameField.setValue(plan == null ? "" : plan.name());
        nameField.setHint(Component.literal("No site yet: mark one").withColor(PanelStyle.FAINT));
        nameField.setEditable(plan != null);
        nameField.setTooltip(Tooltip.create(Component.literal("The open site's name. Press Enter to rename it.")));
        x += nameWidth + GAP;
        var previous = host.place(button("<", x, y, small, () -> SiteSession.select(book.active() - 1)));
        previous.active = book.active() > 0;
        previous.setTooltip(Tooltip.create(Component.literal("Previous site in this world")));
        x += small + 2;
        var next = host.place(button(">", x, y, small, () -> SiteSession.select(book.active() + 1)));
        next.active = book.active() < book.sites().size() - 1;
        next.setTooltip(Tooltip.create(Component.literal("Next site in this world")));
        x += small + GAP;
        var create = host.place(button("New site", x, y, newWidth, SiteTools::startNew));
        create.setTooltip(Tooltip.create(Component.literal("Return to the world and left-click two opposite corners for a new site")));
        x += newWidth + GAP;
        var delete = host.place(new ConfirmButton(x, y, deleteWidth, Component.literal("Delete"), SiteSession::deleteCurrent));
        delete.configure(Component.literal("Delete"), true, Component.literal("Sure?"),
                Tooltip.create(Component.literal("Click again to delete this site and its paint. Blocks in the world stay.")));
        delete.active = plan != null;
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        pane.tick();
        refresh();
    }

    @Override public boolean needsRebuild() {
        return dirty || !java.util.Objects.equals(pane.rebuildKey(), shownKey) || SiteTools.tool() != shownTool;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (nameField != null && nameField.isFocused() && (key == 257 || key == 335)) {
            String name = nameField.getValue();
            SiteSession.edit(plan -> plan.withName(name));
            return true;
        }
        return pane.keyPressed(key);
    }

    private void refresh() {
        SitePane.Header line = pane.header();
        header = fit(line.text(), innerWidth());
        headerColor = line.color();
        if (details != null) details.setLines(pane.details());
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, header, innerLeft(), headerY, headerColor);
        pane.render(graphics, mouseX, mouseY);
    }

    // What panes share

    <T extends net.minecraft.client.gui.components.events.GuiEventListener & net.minecraft.client.gui.components.Renderable
            & net.minecraft.client.gui.narration.NarratableEntry> T place(T widget) {
        return host.place(widget);
    }

    Button action(String label, int x, int y, int width, String help, Runnable run) {
        var made = host.place(button(label, x, y, width, run));
        made.setTooltip(Tooltip.create(Component.literal(help)));
        return made;
    }

    IconButton toggle(String label, Item icon, int x, int y, int width, boolean on, String help, Runnable run) {
        var made = host.place(new IconButton(label, icon, x, y, width, run, on, icon != Items.AIR).asToggle());
        made.setTooltip(Tooltip.create(Component.literal(help)));
        return made;
    }

    /** Splits a row of {@code count} controls with gaps; returns each one's x, then the last one's width. */
    int[] columns(int count) {
        int[] xs = new int[count + 1];
        int width = (innerWidth() - (count - 1) * GAP) / count;
        for (int i = 0; i < count; i++) xs[i] = innerLeft() + i * (width + GAP);
        xs[count] = width;
        return xs;
    }

    PanelHost host() { return host; }

    /** Rebuilds the tab on the next tick, so labels and pages follow a change only the panel knows about. */
    void rebuild() { dirty = true; }

    net.minecraft.client.gui.Font font() { return font; }

    int left() { return innerLeft(); }

    int right() { return innerRight(); }

    int width() { return innerWidth(); }

    static Component muted(String text) { return Component.literal(text).withColor(PanelStyle.MUTED); }

    static Component line(String text, int color) { return Component.literal(text).withColor(color); }

    static List<Component> none() { return List.of(); }
}
