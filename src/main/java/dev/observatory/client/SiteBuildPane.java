package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.buildmode.InstantReplace;
import dev.observatory.client.palette.site.SiteGhosts;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Site → Build: hand the plan to Palette build mode, which then puts the right block in hand for each
 * spot of the site, and show ghosts of what is still to place with a list of materials to bring.
 */
final class SiteBuildPane implements SitePane {
    private final SiteSection section;
    private Button build;

    SiteBuildPane(SiteSection section) { this.section = section; }

    private static boolean building() {
        BuildPlan plan = BuildMode.plan();
        return BuildMode.active() && plan != null && plan.bounded();
    }

    @Override public int init(int y) {
        int row = SiteSection.BUTTON_HEIGHT + SiteSection.GAP;
        int[] c = section.columns(3);
        boolean on = building();
        build = section.toggle(on ? "Stop building" : "Build this site", Items.BRICKS, c[0], y, c[3], on,
                "Use Palette build mode with this site: each block you place in the site becomes the planned one, from your"
                        + " inventory. Outside the site you place what you hold.", () -> {
                    if (building()) BuildMode.stop();
                    else {
                        SiteLayout layout = SiteSession.layout();
                        BuildPlan plan = layout == null ? null : layout.buildPlan();
                        if (plan != null) BuildMode.arm(plan);
                    }
                    section.rebuild();
                });
        section.toggle("Instant replace", Items.DIAMOND_PICKAXE, c[1], y, c[3], InstantReplace.enabled(),
                "While building, breaking a site block that is not the planned one puts the planned block in its place", () -> {
                    InstantReplace.setEnabled(!InstantReplace.enabled());
                    section.rebuild();
                });
        section.toggle("Ghosts", Items.GLASS, c[2], y, c[3], SiteTools.ghosts(),
                "Show see-through blocks where the plan differs from the world, and outline kept blocks", () -> {
                    SiteTools.setGhosts(!SiteTools.ghosts());
                    section.rebuild();
                });
        return y + row;
    }

    @Override public void tick() {
        if (build != null) build.active = building() || (SiteSession.layout() != null && SiteSession.layout().toPlace() > 0);
    }

    @Override public Header header() {
        SitePlan plan = SiteSession.plan();
        if (plan == null) return new Header("Mark a site on the Area page first.", PanelStyle.WHITE);
        SiteTools.Progress progress = SiteTools.progress();
        if (progress == null || progress.planned() == 0) {
            SiteLayout layout = SiteSession.layout();
            return new Header(layout == null || layout.entries().isEmpty() ? "Nothing planned yet: give Base a material on the Style page."
                    : "Measuring…", PanelStyle.MUTED);
        }
        int percent = (int) Math.round(100.0 * progress.done() / progress.planned());
        String text = progress.done() + " of " + progress.planned() + " planned blocks in place (" + percent + "%)"
                + (progress.unknown() > 0 ? " · " + progress.unknown() + " not loaded" : "");
        return new Header(text, progress.missing() == 0 ? PanelStyle.GOOD : building() ? PanelStyle.ACCENT : PanelStyle.WHITE);
    }

    @Override public List<Component> details() {
        var lines = new ArrayList<Component>();
        SiteLayout layout = SiteSession.layout();
        if (layout == null) return lines;
        if (building()) lines.add(SiteSection.line("Building: place blocks in the site and the planned one goes in your hand.", PanelStyle.ACCENT));
        else lines.add(SiteSection.muted("Build this site, then place blocks anywhere in it."));
        if (SiteGhosts.shipUnavailable()) {
            lines.add(SiteSection.line("This site is on a ship the game can't place right now; ghosts are hidden.", PanelStyle.WARNING));
        } else if (SiteTools.ghosts() && SiteGhosts.hidden() > 0) {
            lines.add(SiteSection.muted(SiteGhosts.hidden() + " more ghosts beyond the nearest are not drawn."));
        }
        lines.add(Component.empty());
        lines.add(SiteSection.line("Materials still to place (when the site was read)", PanelStyle.WHITE));
        Map<String, Integer> carried = carried();
        for (SiteLayout.Need need : layout.needs()) {
            if (need.toPlace() <= 0) continue;
            String id = need.block().block();
            int have = carried.getOrDefault(id, 0);
            boolean creative = Minecraft.getInstance().player != null && Minecraft.getInstance().player.getAbilities().instabuild;
            String carry = creative ? "" : " · carrying " + have;
            int color = creative || have >= need.toPlace() ? PanelStyle.QUIET : have == 0 ? PanelStyle.WARNING : PanelStyle.MUTED;
            lines.add(SiteSection.line("  " + need.toPlace() + " × " + BlockColorCatalog.name(id) + carry + " (" + need.wanted()
                    + " planned)", color));
        }
        if (layout.toPlace() == 0) lines.add(SiteSection.line("  Nothing left to place.", PanelStyle.GOOD));
        lines.add(Component.empty());
        lines.add(SiteSection.muted(layout.matched() + " planned blocks were already right · " + layout.kept() + " kept · "
                + layout.left() + " left alone"));
        lines.add(SiteSection.muted("The header counts the live world; the list counts the blocks read when the site was marked."
                + " Re-read on the Area page to recount it."));
        return lines;
    }

    private static Map<String, Integer> carried() {
        var counts = new HashMap<String, Integer>();
        var player = Minecraft.getInstance().player;
        if (player == null) return counts;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem item)) continue;
            counts.merge(BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString(), stack.getCount(), Integer::sum);
        }
        return counts;
    }
}
