package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.site.SitePalette;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.site.Material;
import dev.observatory.palette.site.Preset;
import dev.observatory.palette.site.Ramp;
import dev.observatory.palette.site.Role;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import dev.observatory.palette.site.StyleGuide;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;

/**
 * Site → Style: the style guide. Each role takes its material from the Palette tab; the rules decide
 * where trim, accents and the pattern go; the blend and its ramp decide how much of the site changes;
 * style packs keep a guide to reuse on other sites.
 */
final class SiteStylePane implements SitePane {
    private static Role role = Role.BASE;
    private static SiteBox.Axis axis = SiteBox.Axis.X;
    private static boolean reversed;
    private static int packIndex;
    private final SiteSection section;
    private final List<Button> needsSite = new ArrayList<>();

    SiteStylePane(SiteSection section) { this.section = section; }

    private static void guide(UnaryOperator<StyleGuide> change) { SiteSession.edit(plan -> plan.withGuide(change.apply(plan.guide()))); }

    @Override public int init(int y) {
        SitePlan plan = SiteSession.plan();
        StyleGuide guide = plan == null ? StyleGuide.empty("Style") : plan.guide();
        int row = SiteSection.BUTTON_HEIGHT + SiteSection.GAP;

        Role[] roles = Role.values();
        int[] r = section.columns(roles.length);
        for (Role value : roles) {
            boolean set = guide.materials().containsKey(value);
            var button = section.toggle(value.label() + (set ? "" : " ·"), Items.AIR, r[value.ordinal()], y, r[roles.length],
                    value == role, roleHelp(value), () -> {
                        role = value;
                        section.rebuild();
                    });
            button.active = value != role;
        }
        y += row;

        int[] t = section.columns(3);
        needsSite.add(section.action("Take from Palette", t[0], y, t[3], "Give " + role.label() + " " + SitePalette.offer(),
                () -> {
                    Material taken = SitePalette.take(axis, reversed);
                    if (taken != null) guide(g -> g.withMaterial(role, taken));
                }));
        needsSite.add(section.action("Clear " + role.label(), t[1], y, t[3], role == Role.BASE
                ? "Remove the base material; nothing is planned until it has one" : "Remove this role's material; it uses "
                        + role.fallback().label() + "'s instead", () -> guide(g -> g.withMaterial(role, null))));
        needsSite.add(section.action("Gradients along " + axis + (reversed ? " ↓" : " ↑"), t[2], y, t[3],
                "Which way a gradient taken from Palette → Gradient runs across the site. Click to change.", () -> {
                    if (!reversed) reversed = true;
                    else {
                        reversed = false;
                        axis = SiteBox.Axis.values()[(axis.ordinal() + 1) % 3];
                    }
                    section.rebuild();
                }));
        y += row;

        int[] g = section.columns(7);
        needsSite.add(section.action("Trim −", g[0], y, g[7], "Narrower trim along the surface's edges", () -> guide(s -> s.withTrim(s.trim() - 1))));
        needsSite.add(section.action("Trim +", g[1], y, g[7], "Wider trim; currently " + guide.trim(), () -> guide(s -> s.withTrim(s.trim() + 1))));
        needsSite.add(section.action("Ring −", g[2], y, g[7], "A smaller accent ring around kept blocks", () -> guide(s -> s.withRing(s.ring() - 1))));
        needsSite.add(section.action("Ring +", g[3], y, g[7], "A larger accent ring; currently " + guide.ring(), () -> guide(s -> s.withRing(s.ring() + 1))));
        needsSite.add(section.action(guide.preset().label(), g[4], y, g[7], "The pattern over the field: plain, checker, stripes,"
                + " diagonal, grid, brick or herringbone. Its second color is the Pattern role.",
                () -> guide(s -> s.withPreset(Preset.values()[(s.preset().ordinal() + 1) % Preset.values().length]))));
        needsSite.add(section.action("Size " + guide.scale(), g[5], y, g[7], "The pattern's square, stripe or brick size; click for larger,"
                + " Shift-click for smaller", () -> guide(s -> s.withScale(net.minecraft.client.gui.screens.Screen.hasShiftDown()
                        ? s.scale() - 1 : s.scale() % Preset.MAX_SCALE + 1))));
        needsSite.add(section.action("Turn", g[6], y, g[7], "Turn the pattern a quarter turn", () -> guide(s -> s.withSwap(!s.swap()))));
        y += row;

        int[] b = section.columns(4);
        needsSite.add(section.action("Blend −", b[0], y, b[4], "Change fewer of the styled blocks; the rest keep what stands there",
                () -> SiteSession.edit(p -> p.withBlend(p.blend() - 10))));
        needsSite.add(section.action("Blend " + (plan == null ? 100 : plan.blend()) + "%", b[1], y, b[4],
                "How much of the site the style changes. Painted blocks always change. Click for a new arrangement.",
                () -> SiteSession.edit(p -> p.withSeed(p.seed() + 1))));
        needsSite.add(section.action("Blend +", b[2], y, b[4], "Change more of the styled blocks", () -> SiteSession.edit(p -> p.withBlend(p.blend() + 10))));
        needsSite.add(section.action(plan == null ? Ramp.EVEN.label() : plan.ramp().label(), b[3], y, b[4],
                "Even: the blend is the same everywhere. A direction fades the style in from nothing at one side to the blend at the other.",
                () -> SiteSession.edit(p -> p.withRamp(Ramp.values()[(p.ramp().ordinal() + 1) % Ramp.values().length]))));
        y += row;

        List<StyleGuide> packs = SiteSession.packs();
        if (packIndex >= packs.size()) packIndex = Math.max(0, packs.size() - 1);
        StyleGuide pack = packs.isEmpty() ? null : packs.get(packIndex);
        int[] p = section.columns(4);
        needsSite.add(section.action("Save as pack", p[0], y, p[4], "Save this guide as the style pack \"" + guide.name()
                + "\", replacing one of that name. Rename the guide by renaming a pack you apply.", () -> SiteSession.savePack(guide)));
        var choose = section.action(pack == null ? "No packs" : "◂ " + pack.name() + " ▸", p[1], y, p[4],
                "Choose a saved style pack. Packs are shared by every world.", () -> {
                    packIndex = packs.isEmpty() ? 0 : (packIndex + 1) % packs.size();
                    section.rebuild();
                });
        choose.active = packs.size() > 1;
        var apply = section.action("Apply pack", p[2], y, p[4], "Replace this site's style guide with the chosen pack. Paint,"
                + " kept blocks and the blend stay.", () -> SiteSession.edit(s -> s.withGuide(pack)));
        apply.active = pack != null && plan != null;
        var delete = section.action("Delete pack", p[3], y, p[4], "Delete the chosen pack. Sites that used it keep their guide.",
                () -> SiteSession.deletePack(pack.name()));
        delete.active = pack != null;
        return y + row;
    }

    private static String roleHelp(Role value) {
        return switch (value) {
            case BASE -> "Base: the main field of each surface";
            case PATTERN -> "Pattern: the preset's second color, such as a checkerboard's other squares";
            case TRIM -> "Trim: the edge of each surface, as wide as Trim";
            case ACCENT -> "Accent: a ring around kept blocks, as wide as Ring, such as a collar around a shaft";
            case DETAIL -> "Detail: only where you paint it, for inlays and lines";
        };
    }

    @Override public void tick() {
        boolean open = SiteSession.plan() != null;
        for (Button button : needsSite) button.active = open;
    }

    @Override public Header header() {
        SitePlan plan = SiteSession.plan();
        if (plan == null) return new Header("Mark a site on the Area page first.", PanelStyle.WHITE);
        Material material = plan.guide().materials().get(role);
        if (material == null) {
            Role fallback = role.fallback();
            return new Header(role.label() + ": no material" + (fallback == null ? "; nothing is planned until Base has one"
                    : "; uses " + fallback.label() + "'s"), role == Role.BASE ? PanelStyle.WARNING : PanelStyle.MUTED);
        }
        return new Header(role.label() + ": " + describe(material), PanelStyle.ACCENT);
    }

    static String describe(Material material) {
        return switch (material) {
            case Material.Single single -> BlockColorCatalog.name(single.block().block());
            case Material.Mix mix -> "mix of " + names(mix.entries());
            case Material.Gradient gradient -> "gradient along " + gradient.axis() + (gradient.reversed() ? " (reversed)" : "")
                    + " of " + names(gradient.steps());
        };
    }

    private static String names(List<Entry> entries) {
        var names = new ArrayList<String>();
        for (Entry entry : entries) {
            String name = BlockColorCatalog.name(entry.block());
            if (!names.contains(name)) names.add(name);
        }
        return String.join(", ", names);
    }

    @Override public List<Component> details() {
        var lines = new ArrayList<Component>();
        SitePlan plan = SiteSession.plan();
        if (plan == null) return lines;
        StyleGuide guide = plan.guide();
        SiteLayout layout = SiteSession.layout();
        lines.add(SiteSection.line("Style guide \"" + guide.name() + "\"", PanelStyle.WHITE));
        for (Role value : Role.values()) {
            Material material = guide.materials().get(value);
            int count = layout == null ? 0 : layout.count(value);
            lines.add(SiteSection.line("  " + value.label() + " · " + (material == null ? "uses " + (value.fallback() == null
                    ? "nothing" : value.fallback().label()) : describe(material)) + (count > 0 ? " · " + count + " blocks" : ""),
                    material == null ? PanelStyle.MUTED : PanelStyle.QUIET));
        }
        lines.add(SiteSection.muted("  Trim " + guide.trim() + " · Ring " + guide.ring() + " · " + guide.preset().label()
                + (guide.preset() == Preset.NONE ? "" : " size " + guide.scale() + (guide.swap() ? ", turned" : ""))));
        lines.add(SiteSection.muted("  Blend " + plan.blend() + "% · " + plan.ramp().label()));
        lines.add(Component.empty());
        if (layout != null && layout.unmaterialed() > 0) {
            lines.add(SiteSection.line(layout.unmaterialed() + " styled blocks have no material: give Base one.", PanelStyle.WARNING));
        }
        if (layout != null && layout.blended() > 0) {
            lines.add(SiteSection.muted(layout.blended() + " styled blocks are left as they are by the blend."));
        }
        lines.add(SiteSection.muted("Take from Palette uses what the Palette tab shows now: Variation's mix, Gradient's blocks, or"
                + " the block selected in any other mode. The site keeps its own copy."));
        return lines;
    }
}
