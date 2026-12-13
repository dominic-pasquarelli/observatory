package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.site.SiteLayerGrid;
import dev.observatory.client.palette.site.SitePalette;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.site.Paint;
import dev.observatory.palette.site.Role;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SitePlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.gui.components.Button;
import net.minecraft.world.item.Items;

/**
 * Site → Paint: choose a brush, then paint in the world or on the layer editor below. Painting a
 * role forces it on a block; Auto hands a block back to the style rules; Keep and Leave protect it;
 * Block paints one exact block from the Palette tab; Erase removes paint.
 */
final class SitePaintPane implements SitePane {
    private final SiteSection section;
    private final List<Button> needsSite = new ArrayList<>();

    SitePaintPane(SiteSection section) { this.section = section; }

    /** The brushes, in button order; Block is built from the Palette tab when chosen. */
    private static List<SiteTools.Brush> brushes() {
        var list = new ArrayList<SiteTools.Brush>();
        for (Role role : Role.values()) list.add(new SiteTools.Brush(role.label(), Paint.role(role)));
        list.add(new SiteTools.Brush("Auto", Paint.AUTO));
        list.add(new SiteTools.Brush("Keep", Paint.KEEP));
        list.add(new SiteTools.Brush("Leave", Paint.LEAVE));
        list.add(new SiteTools.Brush("Erase", null));
        return list;
    }

    @Override public int init(int y) {
        int row = SiteSection.BUTTON_HEIGHT + SiteSection.GAP;
        List<SiteTools.Brush> list = brushes();
        SiteTools.Brush current = SiteTools.brush();
        int[] b = section.columns(5);
        for (int i = 0; i < list.size(); i++) {
            SiteTools.Brush brush = list.get(i);
            boolean on = Objects.equals(current.paint(), brush.paint()) && current.label().equals(brush.label());
            int x = b[i % 5], by = y + (i / 5) * row;
            var made = section.toggle(brush.label(), Items.AIR, x, by, b[5], on, help(brush), () -> {
                SiteTools.setBrush(brush);
                section.rebuild();
            });
            made.active = !on;
        }
        y += 2 * row;

        int[] t = section.columns(5);
        boolean blockOn = current.paint() != null && current.paint().kind() == Paint.Kind.BLOCK;
        var block = section.toggle(blockOn ? current.label() : "Block", Items.AIR, t[0], y, t[5], blockOn,
                "Paint one exact block: " + SitePalette.offer(), () -> {
                    Entry entry = SitePalette.block();
                    if (entry == null) return;
                    SiteTools.setBrush(new SiteTools.Brush(BlockColorCatalog.name(entry.block()), Paint.block(entry)));
                    section.rebuild();
                });
        block.active = true;
        section.toggle("3×3", Items.AIR, t[1], y, t[5], SiteTools.brushSize() == 3,
                "Paint a 3×3 square in the site's plane instead of one block", () -> {
                    SiteTools.setBrushSize(SiteTools.brushSize() == 3 ? 1 : 3);
                    section.rebuild();
                });
        needsSite.add(section.action("Paint in world", t[2], y, t[5], "Close the panel and paint by holding left-click on blocks."
                + " Shift paints the block in front of the face. Right-click to come back.", () -> SiteTools.start(SiteTools.Tool.PAINT)));
        needsSite.add(section.action("Layer −", t[3], y, t[5], "Show the slice below (or west, or north) in the editor",
                () -> SiteTools.setLayer(SiteTools.layer() - 1)));
        needsSite.add(section.action("Layer +", t[4], y, t[5], "Show the slice above (or east, or south) in the editor",
                () -> SiteTools.setLayer(SiteTools.layer() + 1)));
        return y + row;
    }

    private static String help(SiteTools.Brush brush) {
        Paint paint = brush.paint();
        if (paint == null) return "Erase: remove paint so the style rules decide again";
        return switch (paint.kind()) {
            case STYLE -> paint.role() == null ? "Auto: style this block by the rules even if it is not a full surface block"
                    : "Paint " + paint.role().label() + ": this block takes the " + paint.role().label() + " material";
            case KEEP -> "Keep: protect this one block as it stands";
            case LEAVE -> "Leave: never plan anything here";
            case BLOCK -> "Paint " + brush.label();
        };
    }

    @Override public void addFooter(int y) {
        var clear = section.action("Clear paint", section.left(), y, 80, "Remove all paint from this site. Kept types and the style stay.",
                () -> SiteSession.edit(SitePlan::withoutPaint));
        needsSite.add(clear);
    }

    @Override public boolean usesRest() { return true; }

    @Override public void initRest(int top, int bottom) {
        section.place(new SiteLayerGrid(section.left(), top, section.width() - 8, Math.max(40, bottom - top)));
    }

    @Override public void tick() {
        SitePlan plan = SiteSession.plan();
        for (Button button : needsSite) button.active = plan != null;
    }

    /** Painting must not rebuild the tab mid-drag: only a different site, box or brush does. */
    @Override public Object rebuildKey() {
        SitePlan plan = SiteSession.plan();
        var book = SiteSession.book();
        return List.of(book.active(), book.sites().size(), plan == null ? "" : plan.name(), plan == null ? "" : plan.box(),
                plan == null ? 0 : plan.paint().isEmpty() ? 0 : 1, String.valueOf(SiteSession.problem()));
    }

    @Override public Header header() {
        SitePlan plan = SiteSession.plan();
        if (plan == null) return new Header("Mark a site on the Area page first.", PanelStyle.WHITE);
        SiteBox.Axis normal = SiteTools.normal(plan);
        String brush = SiteTools.brush().label() + (SiteTools.brushSize() == 3 ? " 3×3" : "");
        return new Header("Brush: " + brush + " · " + plan.paint().size() + " painted · slices across " + normal, PanelStyle.ACCENT);
    }
}
