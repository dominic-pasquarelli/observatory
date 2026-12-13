package dev.observatory.client.palette.site;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.ClientPanel;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.site.Paint;
import dev.observatory.palette.site.Role;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import dev.observatory.palette.site.StyleGuide;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;

/**
 * The Site tab's tools in the world: marking corners, picking blocks to keep, and painting, plus the
 * live progress of a site. While a tool is on, left clicks in the world go to it instead of breaking
 * or using anything, and a right click returns to the panel. Client thread only.
 */
public final class SiteTools {
    /** What the next clicks in the world do. */
    public enum Tool { NONE, CORNERS, KEEP, PAINT }

    /** One brush: a paint to apply, or null to clear paint. */
    public record Brush(String label, @Nullable Paint paint) {}

    /** Recounts progress this often while a site is open and ghosts show. */
    private static final int LIVE_TICKS = 10;
    /** Painting while the button is held repeats this often. */
    private static final int DRAG_TICKS = 2;

    private static Tool tool = Tool.NONE;
    private static BlockPos firstCorner;
    private static String firstFrame;
    private static Brush brush = new Brush("Accent", Paint.role(Role.ACCENT));
    private static int brushSize = 1;
    private static boolean ghosts = true;
    private static boolean held;
    private static long lastPaintTick;
    private static int ticks;
    private static Progress progress;
    private static int layer;
    private static String message;
    private static SiteLayout builtLayout;

    /** How much of the open site is built, from the live world. */
    public record Progress(int planned, int done, int missing, int unknown) {}

    private SiteTools() {}

    public static Tool tool() { return tool; }

    public static boolean active() { return tool != Tool.NONE; }

    public static Brush brush() { return brush; }

    public static void setBrush(Brush value) { brush = value; }

    public static int brushSize() { return brushSize; }

    public static void setBrushSize(int value) { brushSize = value == 3 ? 3 : 1; }

    public static boolean ghosts() { return ghosts; }

    public static void setGhosts(boolean value) { ghosts = value; }

    /** The slice the layer editor shows, counted from the box's low side along its plane's normal. */
    public static int layer() { return layer; }

    public static void setLayer(int value) { layer = Math.max(0, value); }

    public static @Nullable Progress progress() { return progress; }

    /** The last thing a tool said, for the panel; null when nothing. */
    public static @Nullable String message() { return message; }

    /** Closes the panel so the next clicks in the world go to {@code value}. */
    public static void start(Tool value) {
        var game = Minecraft.getInstance();
        if (game.player == null) return;
        tool = value;
        held = false;
        if (value == Tool.CORNERS) {
            firstCorner = null;
            firstFrame = null;
        }
        message = null;
        ClientPanel.close();
    }

    /** Ends the tool and returns to the Site tab. */
    public static void finish() {
        if (tool == Tool.NONE) return;
        tool = Tool.NONE;
        held = false;
        firstCorner = null;
        ClientPanel.open(Tab.SITE);
    }

    /** A left button press or release while a tool is on. */
    public static void leftButton(Minecraft game, boolean press) {
        held = press && tool == Tool.PAINT;
        if (!press) return;
        switch (tool) {
            case CORNERS -> markCorner(game);
            case KEEP -> pickKeep(game);
            case PAINT -> paintAimed(game);
            case NONE -> {}
        }
    }

    private static @Nullable BlockHitResult aimed(Minecraft game) {
        return game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }

    private static void say(Minecraft game, String text) {
        message = text;
        if (game.player != null) game.player.displayClientMessage(Component.literal(text), true);
    }

    private static void markCorner(Minecraft game) {
        BlockHitResult hit = aimed(game);
        if (hit == null || game.level == null) {
            say(game, "Aim at a block to mark a corner");
            return;
        }
        BlockPos pos = hit.getBlockPos().immutable();
        String frame = SiteWorld.frame(game.level, pos);
        if (firstCorner == null) {
            firstCorner = pos;
            firstFrame = frame;
            say(game, "First corner " + pos.toShortString() + " · now left-click the opposite corner");
            return;
        }
        if (!frame.equals(firstFrame)) {
            say(game, SiteWorld.ship(frame) || SiteWorld.ship(firstFrame)
                    ? "Both corners must be on the same ship, or both in the world" : "Both corners must be in the same place");
            return;
        }
        String problem = SiteBox.problem(firstCorner.getX(), firstCorner.getY(), firstCorner.getZ(), pos.getX(), pos.getY(), pos.getZ());
        if (problem != null) {
            say(game, problem);
            return;
        }
        SiteBox box = SiteBox.between(firstCorner.getX(), firstCorner.getY(), firstCorner.getZ(), pos.getX(), pos.getY(), pos.getZ());
        boolean done = SiteSession.plan() == null || creatingNew ? SiteSession.create(frame, box, starterGuide())
                : SiteSession.rebox(frame, box);
        creatingNew = false;
        say(game, done ? "Site marked: " + box.sizeX() + " × " + box.sizeY() + " × " + box.sizeZ()
                + (SiteWorld.ship(frame) ? " on a ship" : "") : "Couldn't make a site here; the Site tab says why");
        finish();
    }

    private static boolean creatingNew;

    /** Marks a new site with the next two clicks instead of moving the open one. */
    public static void startNew() {
        creatingNew = true;
        start(Tool.CORNERS);
    }

    private static StyleGuide starterGuide() {
        SitePlan open = SiteSession.plan();
        return open != null ? open.guide() : StyleGuide.empty("Style");
    }

    private static void pickKeep(Minecraft game) {
        BlockHitResult hit = aimed(game);
        SitePlan plan = SiteSession.plan();
        if (hit == null || game.level == null || plan == null) {
            say(game, plan == null ? "Mark a site first" : "Aim at a block to keep");
            return;
        }
        BlockPos pos = hit.getBlockPos();
        if (!plan.box().contains(pos.getX(), pos.getY(), pos.getZ())) {
            say(game, "That block is outside the site");
            return;
        }
        if (Screen.hasShiftDown()) {
            Paint current = plan.paintAt(pos.getX(), pos.getY(), pos.getZ());
            boolean keep = current == null || current.kind() != Paint.Kind.KEEP;
            SiteSession.paint(pos.getX(), pos.getY(), pos.getZ(), keep ? Paint.KEEP : null);
            say(game, (keep ? "Keeping this one block " : "No longer keeping this one block ") + pos.toShortString());
            return;
        }
        String id = SiteWorld.id(game.level.getBlockState(pos));
        boolean kept = !plan.keep().contains(id);
        if (kept && plan.keep().size() >= SitePlan.MAX_KEEP) {
            say(game, "A site keeps at most " + SitePlan.MAX_KEEP + " kinds of block");
            return;
        }
        SiteSession.edit(p -> p.withKept(id, kept));
        say(game, (kept ? "Keeping every " : "No longer keeping ") + BlockColorCatalog.name(id) + " in the site");
    }

    private static void paintAimed(Minecraft game) {
        BlockHitResult hit = aimed(game);
        SitePlan plan = SiteSession.plan();
        if (hit == null || plan == null) {
            if (plan == null) say(game, "Mark a site first");
            return;
        }
        // Shift paints the space in front of the aimed face, to plan blocks where there is air now.
        BlockPos pos = Screen.hasShiftDown() ? hit.getBlockPos().relative(hit.getDirection()) : hit.getBlockPos();
        if (game.level != null) lastPaintTick = game.level.getGameTime();
        int changed = paintAround(plan, pos);
        if (changed == 0 && !plan.box().contains(pos.getX(), pos.getY(), pos.getZ())) say(game, "That block is outside the site");
    }

    /** Paints the brush on {@code pos}, or a 3 by 3 square across the site's surface around it. */
    private static int paintAround(SitePlan plan, BlockPos pos) {
        SiteBox box = plan.box();
        SiteBox.Axis normal = plan.plane().normal(box);
        int reach = brushSize / 2;
        int changed = 0;
        SitePlan next = plan;
        for (int a = -reach; a <= reach; a++) {
            for (int b = -reach; b <= reach; b++) {
                int x = pos.getX() + (normal == SiteBox.Axis.X ? 0 : a);
                int y = pos.getY() + (normal == SiteBox.Axis.Y ? 0 : normal == SiteBox.Axis.X ? a : b);
                int z = pos.getZ() + (normal == SiteBox.Axis.Z ? 0 : b);
                if (!box.contains(x, y, z)) continue;
                SitePlan painted = next.painted(x, y, z, brush.paint());
                if (painted != next) changed++;
                next = painted;
            }
        }
        final SitePlan result = next;
        if (changed > 0) SiteSession.edit(p -> result);
        return changed;
    }

    /** Paints one position from the layer editor. */
    public static void paintCell(int x, int y, int z) {
        SitePlan plan = SiteSession.plan();
        if (plan != null) paintAround(plan, new BlockPos(x, y, z));
    }

    /** Called each client tick: drag painting and live progress. */
    public static void tick(Minecraft game) {
        if (game.level == null) return;
        if (tool == Tool.PAINT && held && game.screen == null && game.level.getGameTime() - lastPaintTick >= DRAG_TICKS) {
            paintAimed(game);
        }
        if (++ticks % LIVE_TICKS != 0) return;
        SiteLayout layout = SiteSession.layout();
        if (layout == null) {
            progress = null;
            return;
        }
        progress = measure(game, layout);
        SiteGhosts.refresh(game.level, layout);
        followEdits(layout);
    }

    /** Re-arms build mode when the site it builds was edited, so the hand follows the latest plan. */
    private static void followEdits(SiteLayout layout) {
        var armed = BuildMode.plan();
        if (!BuildMode.active() || armed == null || !armed.bounded()) {
            builtLayout = null;
            return;
        }
        if (builtLayout == null) builtLayout = layout;
        if (builtLayout == layout) return;
        builtLayout = layout;
        var plan = layout.buildPlan();
        if (plan == null) BuildMode.stop();
        else BuildMode.arm(plan);
    }

    private static Progress measure(Minecraft game, SiteLayout layout) {
        SiteBox box = layout.box();
        int planned = 0, done = 0, unknown = 0;
        for (int i = 0; i < box.volume(); i++) {
            Entry wanted = layout.block(i);
            if (wanted == null) continue;
            planned++;
            String now = SiteWorld.idAt(game.level, box.x(i), box.y(i), box.z(i));
            if (now == null) unknown++;
            else if (now.equals(wanted.block())) done++;
        }
        return new Progress(planned, done, planned - done - unknown, unknown);
    }

    /** The HUD lines while a tool is on, or an empty list. */
    public static List<String> hud() {
        var lines = new ArrayList<String>();
        switch (tool) {
            case CORNERS -> lines.add(firstCorner == null ? "Site · Left-click the first corner block · Right-click to cancel"
                    : "Site · First corner " + firstCorner.toShortString() + " · Left-click the opposite corner · Right-click to cancel");
            case KEEP -> lines.add("Site · Left-click a block to keep every block of its kind · Shift-click keeps just one · Right-click when done");
            case PAINT -> lines.add("Site · Painting " + brush.label() + (brushSize == 3 ? " 3×3" : "")
                    + " · Hold left to paint · Shift paints in front of the face · Right-click when done");
            case NONE -> {}
        }
        return lines;
    }

    /** The plane a site's brush and layer editor use. */
    public static SiteBox.Axis normal(SitePlan plan) { return plan.plane().normal(plan.box()); }

    /** Forgets tools on logout. */
    public static void reset() {
        tool = Tool.NONE;
        held = false;
        firstCorner = null;
        progress = null;
        message = null;
        builtLayout = null;
        creatingNew = false;
        layer = 0;
        SiteGhosts.reset();
    }
}
