package dev.observatory.client.palette.buildmode;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.ClientPanel;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BuildStock;
import dev.observatory.palette.GradientSpan.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;

/** Build mode's part in the game's ticks, clicks and HUD. Client thread only. */
public final class BuildInput {
    /** Inventory is counted this often, in ticks. */
    private static final int RESTOCK_TICKS = 5;
    /** How many low blocks the HUD names before summing up the rest. */
    private static final int LOW_LINES = 3;
    private static int ticks;

    private BuildInput() {}

    /** A line of the HUD and the color of its bar; {@code bar} is -1 for none. */
    public record Line(String text, int bar) {}

    public static void tick(Minecraft game) {
        if (++ticks % RESTOCK_TICKS != 0 || game.player == null) return;
        var counts = HandSwap.counts(game.player.getInventory());
        BuildMode.restock(block -> counts.getOrDefault(block, 0), game.player.getAbilities().instabuild);
    }

    /** What the toggle key does: stop, resume the last plan, or start with what the Palette tab shows. */
    public static void toggle(Minecraft game) {
        if (game.player == null) return;
        if (BuildMode.active()) {
            BuildMode.stop();
            game.player.displayClientMessage(Component.literal("Build mode off"), true);
            return;
        }
        if (BuildMode.resume()) return;
        var plan = PanelPlans.current();
        if (plan == null) {
            game.player.displayClientMessage(Component.literal(
                    "Open Palette, make a mix in Variation or a gradient in Gradient, then press Build"), true);
            return;
        }
        BuildMode.arm(plan);
    }

    /** What the instant-replace key does: turn it on or off while building. */
    public static void toggleReplace(Minecraft game) {
        if (game.player == null) return;
        if (!BuildMode.active()) {
            game.player.displayClientMessage(Component.literal("Start build mode first: Palette → Variation or Gradient → Build"), true);
            return;
        }
        InstantReplace.setEnabled(!InstantReplace.enabled());
        game.player.displayClientMessage(Component.literal(InstantReplace.enabled()
                ? "Instant replace on · the first block you break sets what gets replaced" : "Instant replace off"), true);
    }

    /** Marks a gradient's start or end at the aimed block, then returns to the panel; false when no block is aimed. */
    public static boolean completeMark(Minecraft game) {
        var anchor = BuildMode.marking();
        if (anchor == null) return false;
        if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return false;
        var pos = hit.getBlockPos();
        BuildMode.setAnchor(anchor, new Point(pos.getX(), pos.getY(), pos.getZ()));
        BuildMode.cancelMark();
        ClientPanel.open(Tab.PALETTE);
        return true;
    }

    public static void cancelMark() {
        if (BuildMode.marking() == null) return;
        BuildMode.cancelMark();
        ClientPanel.open(Tab.PALETTE);
    }

    /** Closes the panel so the next left click on a block marks the gradient's {@code anchor}. */
    public static void markInWorld(BuildMode.Anchor anchor) {
        if (Minecraft.getInstance().player == null) return;
        BuildMode.mark(anchor);
        PalettePanel.highlight(null);
        ClientPanel.close();
    }

    /** The HUD lines while marking or building, or an empty list. */
    public static List<Line> hud(int accent, int warning, int danger) {
        var lines = new ArrayList<Line>();
        var anchor = BuildMode.marking();
        if (anchor != null) {
            lines.add(new Line("Build · Left-click the gradient's " + anchor.name().toLowerCase(Locale.ROOT)
                    + " block · Right-click to cancel", accent));
            return lines;
        }
        var plan = BuildMode.plan();
        if (!BuildMode.active() || plan == null) return lines;
        String missing = BuildMode.missing();
        if (missing != null) {
            lines.add(new Line("Building " + plan.name() + " · needs " + missing + " · Palette → Gradient", warning));
            return lines;
        }
        lines.add(new Line("Building " + plan.name() + " · hold any of its blocks and place"
                + (BuildMode.creative() ? " · Creative: blocks are free" : ""), accent));
        if (InstantReplace.enabled()) {
            String target = InstantReplace.target();
            lines.add(new Line("Instant replace · " + (target == null ? "break a block to choose what to replace"
                    : "refilling broken " + dev.observatory.client.palette.BlockColorCatalog.name(target) + " and pattern blocks"), accent));
        }
        int named = 0, more = 0;
        for (BuildStock.Level level : BuildMode.levels()) {
            if (!level.out() && !level.low()) continue;
            if (named == LOW_LINES) {
                more++;
                continue;
            }
            named++;
            String name = dev.observatory.client.palette.BlockColorCatalog.name(level.block());
            lines.add(level.out() ? new Line("Out of " + name + " · the closest color you carry stands in", danger)
                    : new Line("Low: " + name + " · " + level.count() + " left, about " + level.placements() + " placements", warning));
        }
        if (more > 0) lines.add(new Line("+" + more + " more running low", warning));
        return lines;
    }

    /** Short text for the panel about where a gradient lies, or null when nothing is marked. */
    public static @Nullable String spanText() {
        var start = BuildMode.start();
        if (start == null) return null;
        String from = "start " + start.x() + " " + start.y() + " " + start.z();
        if (BuildMode.spanKind() == BuildMode.SpanKind.THICKNESS) return from;
        var end = BuildMode.end();
        return end == null ? from : from + " · end " + end.x() + " " + end.y() + " " + end.z();
    }
}
