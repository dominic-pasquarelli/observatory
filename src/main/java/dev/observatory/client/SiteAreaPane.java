package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.client.palette.site.SiteWorld;
import dev.observatory.palette.site.Plane;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;

/** Site → Area: where the site is, which way its surfaces face, and what must stay. */
final class SiteAreaPane implements SitePane {
    private final SiteSection section;
    private Button reread, plane, keep, clearKeep;

    SiteAreaPane(SiteSection section) { this.section = section; }

    @Override public int init(int y) {
        SitePlan plan = SiteSession.plan();
        int[] c = section.columns(3);
        section.toggle(plan == null ? "Mark corners" : "Move corners", Items.MAP, c[0], y, c[3], SiteTools.tool() == SiteTools.Tool.CORNERS,
                plan == null ? "Return to the world and left-click two opposite corner blocks of the part to plan"
                        : "Mark this site's corners again; paint outside the new box is dropped",
                () -> SiteTools.start(SiteTools.Tool.CORNERS));
        reread = section.action("Re-read blocks", c[1], y, c[3],
                "Read what stands in the box now as the site's starting point, after changes made outside the plan",
                SiteSession::reread);
        plane = section.action("Faces: " + (plan == null ? Plane.AUTO.label() : plan.plane().label()), c[2], y, c[3],
                "Which way the site's surfaces face, for trim along their edges, patterns and the paint brush. Auto takes the"
                        + " box's thinnest side.",
                () -> SiteSession.edit(p -> p.withPlane(Plane.values()[(p.plane().ordinal() + 1) % Plane.values().length])));
        y += SiteSection.BUTTON_HEIGHT + SiteSection.GAP;
        int[] k = section.columns(2);
        keep = section.toggle("Pick blocks to keep", Items.ANDESITE, k[0], y, k[2], SiteTools.tool() == SiteTools.Tool.KEEP,
                "Return to the world: left-click a block to keep every block of its kind in the site, such as a shaft;"
                        + " Shift-click keeps or frees just that one block",
                () -> SiteTools.start(SiteTools.Tool.KEEP));
        clearKeep = section.action("Keep nothing", k[1], y, k[2], "Stop keeping every kind of block; blocks kept one at a time stay kept",
                () -> SiteSession.edit(p -> {
                    SitePlan next = p;
                    for (String id : List.copyOf(p.keep())) next = next.withKept(id, false);
                    return next;
                }));
        return y + SiteSection.BUTTON_HEIGHT + SiteSection.GAP;
    }

    @Override public void tick() {
        boolean open = SiteSession.plan() != null;
        reread.active = open;
        plane.active = open;
        keep.active = open;
        clearKeep.active = open && !SiteSession.plan().keep().isEmpty();
    }

    @Override public Header header() {
        SitePlan plan = SiteSession.plan();
        if (SiteSession.problem() != null) return new Header(SiteSession.problem(), PanelStyle.WARNING);
        if (plan == null) return new Header("No site in this world yet. Mark corners to start one.", PanelStyle.WHITE);
        SiteBox box = plan.box();
        return new Header(box.sizeX() + " × " + box.sizeY() + " × " + box.sizeZ() + " · " + box.volume() + " blocks"
                + (SiteWorld.ship(plan.frame()) ? " · on a ship" : ""), PanelStyle.ACCENT);
    }

    @Override public List<Component> details() {
        var lines = new ArrayList<Component>();
        SitePlan plan = SiteSession.plan();
        if (plan == null) {
            lines.add(SiteSection.muted("A site is a box of real blocks to restyle, such as an airship's deck or a wall. "
                    + "Mark two opposite corners, keep the blocks that must stay, then give the style guide's roles their"
                    + " materials on the Style page. Paint by hand on the Paint page and place it on the Build page."));
            lines.add(Component.empty());
            lines.add(SiteSection.muted("On an assembled ship, mark the corners on the ship itself: the site then moves with it."));
            return lines;
        }
        SiteBox box = plan.box();
        lines.add(SiteSection.line("From " + box.minX() + " " + box.minY() + " " + box.minZ() + " to " + box.maxX() + " "
                + box.maxY() + " " + box.maxZ(), PanelStyle.QUIET));
        lines.add(SiteSection.muted(SiteWorld.ship(plan.frame()) ? "On ship " + plan.frame().substring(6)
                + ". Positions are the ship's own, so the site moves with it." : "In " + plan.frame().substring(6)));
        lines.add(Component.empty());
        lines.add(SiteSection.line("Kept everywhere in the site", PanelStyle.WHITE));
        if (plan.keep().isEmpty()) lines.add(SiteSection.muted("Nothing yet. Use Pick blocks to keep."));
        for (String id : plan.keep()) lines.add(SiteSection.line("  " + BlockColorCatalog.name(id) + "  " + id, PanelStyle.QUIET));
        long single = plan.paint().values().stream().filter(p -> p.kind() == dev.observatory.palette.site.Paint.Kind.KEEP).count();
        if (single > 0) lines.add(SiteSection.muted("  plus " + single + " blocks kept one at a time"));
        SiteLayout layout = SiteSession.layout();
        lines.add(Component.empty());
        if (layout == null) {
            lines.add(SiteSection.line("The starting blocks couldn't be read. Stand near the site and use Re-read blocks.", PanelStyle.WARNING));
            return lines;
        }
        lines.add(SiteSection.line("What the plan does", PanelStyle.WHITE));
        int styled = layout.toPlace() + layout.matched() + layout.unmaterialed();
        lines.add(SiteSection.muted("  " + layout.kept() + " kept · " + styled + " styled · " + layout.left() + " left as they are"));
        if (layout.unmaterialed() > 0) {
            lines.add(SiteSection.line("  " + layout.unmaterialed() + " styled blocks have no material yet: give Base one on the"
                    + " Style page.", PanelStyle.WARNING));
        }
        lines.add(SiteSection.muted("  Air and blocks that aren't plain full cubes, such as torches, slabs and machines, are left"
                + " alone unless painted."));
        if (layout.unknown() > 0) {
            lines.add(SiteSection.line("  " + layout.unknown() + " blocks weren't loaded when read; they are left alone. Re-read"
                    + " blocks near the site.", PanelStyle.WARNING));
        }
        if (SiteWorld.ship(plan.frame()) && !dev.observatory.integration.SableSiteFrames.available()) {
            lines.add(SiteSection.line("  Sable's ship positions can't be read in this game, so the site can't be drawn on the ship.",
                    PanelStyle.WARNING));
        }
        return lines;
    }
}
