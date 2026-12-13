package dev.observatory.client;

import static dev.observatory.client.PanelText.heading;
import static dev.observatory.client.PanelText.muted;
import static dev.observatory.client.PanelText.typeName;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.EndermanBlock;
import dev.observatory.model.InspectionData.EndermanView;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Cell;
import dev.observatory.model.TeleportData.Layer;
import dev.observatory.model.TeleportData.Status;
import dev.observatory.model.TeleportData.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Enderman wording for the Inspector: its teleport triggers, the stare check, griefing, and the teleport
 * check's odds. See docs/ENDERMEN.md. The string methods are plain so tests can read them.
 */
final class TeleportText {
    private TeleportText() {}

    // Enderman details

    static void describe(EndermanView view, List<Component> lines) {
        heading(lines, "Teleport triggers");
        for (String line : triggers(view)) lines.add(line.startsWith("!") ? warn(line.substring(1)) : Component.literal(line));
        lines.add(muted("Damage dealt by a mob or player doesn't make it teleport; other damage does 9 times in 10."));
        lines.add(muted("A projectile or splash potion never hurts it: it tries up to 64 teleports instead."));
        lines.add(Component.empty());
        heading(lines, "Stare and chase");
        for (String line : stare(view)) lines.add(line.startsWith("!") ? warn(line.substring(1)) : Component.literal(line));
        lines.add(Component.empty());
        heading(lines, "Blocks");
        for (String line : griefing(view)) lines.add(line.startsWith("!") ? warn(line.substring(1)) : Component.literal(line));
        lines.add(muted("Uses the mobGriefing rule; a mod can still forbid it, or stop anger from a stare."));
    }

    /** Lines starting with "!" are warnings. */
    static List<String> triggers(EndermanView view) {
        var lines = new ArrayList<String>();
        if (view.wet()) lines.add("!Wet: water, rain or a bubble column hurts it every tick, so it teleports almost at once");
        else lines.add("Dry: water, rain or a bubble column would make it teleport almost at once");
        if (!view.day()) {
            lines.add("Daylight: night, no daylight teleport");
        } else if (view.daylightWaitTicks() > 0) {
            lines.add("Daylight: day, but it changed target " + seconds(view.daylightWaitTicks())
                    + " too recently to roll");
        } else if (view.daylightChance() > 0) {
            double perSecond = 1 - Math.pow(1 - view.daylightChance(), 20);
            lines.add(String.format(Locale.ROOT, "!Daylight: light %.2f under open sky, %s a second to teleport",
                    view.light(), percent(perSecond)));
        } else {
            lines.add(String.format(Locale.ROOT, "Daylight: day, but %s, so no daylight teleport",
                    !view.sky() ? "no open sky above it" : "light " + String.format(Locale.ROOT, "%.2f", view.light()) + " is 0.50 or less"));
        }
        return lines;
    }

    static List<String> stare(EndermanView view) {
        var lines = new ArrayList<String>();
        if (view.viewerDistance() < 0) {
            lines.add("You are in another dimension.");
        } else if (view.viewerMasked()) {
            lines.add("You wear an ender mask, such as a carved pumpkin: your stare can't anger it.");
        } else if (view.viewerDistance() > 64) {
            lines.add(String.format(Locale.ROOT, "You are %.0f blocks away, past its 64-block follow range.", view.viewerDistance()));
        } else {
            lines.add(String.format(Locale.ROOT, "%sYou are %.1f blocks away. A look within %.1f° of its eyes angers it%s.",
                    view.viewerLooking() ? "!" : "", view.viewerDistance(), view.stareCone(),
                    view.viewerLooking() ? ": you are looking at it now" : view.viewerSight() ? "" : "; it is out of your sight"));
            if (view.viewerDistance() < 4) lines.add("Closer than 4 blocks, a look while it chases you makes it teleport away.");
        }
        if (view.chaseTarget() != null) {
            String chase = String.format(Locale.ROOT, "Chasing %s, %.1f blocks away", view.chaseTarget(), view.chaseDistance());
            if (!view.chasePlayer()) chase += "; it only teleports toward players it chases";
            else if (view.chaseDistance() > 16) chase += ": unless looked at, it tries to teleport toward it after about 1.5 s, then every 0.1 s until one lands";
            lines.add("!" + chase);
        } else if (view.creepy()) {
            lines.add("!Angry and screaming");
        } else {
            lines.add("Not chasing anything");
        }
        return lines;
    }

    static List<String> griefing(EndermanView view) {
        var lines = new ArrayList<String>();
        if (!view.griefing()) {
            lines.add("mobGriefing is off: it can't take or place blocks.");
            if (view.carried() != null) lines.add("Carrying " + blockName(view.carried()));
            return lines;
        }
        if (view.carried() != null) {
            lines.add("!Carrying " + blockName(view.carried()) + ". About once in 100 s it tries to set it down nearby.");
            if (view.placeSpots().isEmpty()) lines.add("No spot within reach would take it now.");
            for (EndermanBlock spot : view.placeSpots()) {
                lines.add(String.format(Locale.ROOT, "  %d, %d, %d · %s of tries", spot.x(), spot.y(), spot.z(), percent(spot.chance())));
            }
        } else if (view.holdable().isEmpty()) {
            lines.add("Empty-handed; nothing it can pick up is within reach.");
        } else {
            lines.add(String.format(Locale.ROOT, "!Empty-handed. About once a second it tries to take a block: %s of tries take one here",
                    percent(view.pickupChance())));
            for (EndermanBlock block : view.holdable()) {
                lines.add(String.format(Locale.ROOT, "  %s at %d, %d, %d · %s", blockName(block.block()), block.x(), block.y(), block.z(),
                        percent(block.chance())));
            }
        }
        return lines;
    }

    // The teleport check

    /** The title, findings and legend; empty when nothing is held or asked for. */
    static List<Component> block(View view, boolean pending) {
        var lines = new ArrayList<Component>();
        if (view == null && !pending) return lines;
        if (view == null || pending && view.status() != Status.READY) {
            lines.add(Component.literal("Teleport odds · asking the server…").withColor(PanelStyle.WHITE));
            return lines;
        }
        switch (view.status()) {
            case SCANNING -> lines.add(Component.literal("Teleport odds · checking " + view.progress() + "%").withColor(PanelStyle.WHITE));
            case UNKNOWN, UNSUPPORTED -> {
                lines.add(Component.literal("Teleport odds unavailable").withColor(PanelStyle.WARNING));
                for (String note : view.notes()) lines.add(muted(note));
            }
            case READY -> {
                lines.add(Component.literal("Teleport odds for one try").withColor(PanelStyle.ACCENT));
                if (view.random() != null) for (String line : layer(view.random())) lines.add(Component.literal(line));
                if (view.chase() != null) {
                    lines.add(Component.empty());
                    for (String line : layer(view.chase())) lines.add(Component.literal(line));
                }
                for (String note : view.notes()) lines.add(muted(note));
                lines.add(Component.empty());
                lines.addAll(legend());
            }
        }
        return lines;
    }

    static List<String> layer(Layer layer) {
        var lines = new ArrayList<String>();
        if (layer.kind() == TeleportData.Kind.RANDOM) {
            lines.add("Random teleport (damage, daylight, water, stare up close): lands " + percent(layer.landed()));
        } else {
            lines.add((layer.hypothetical() ? "Chase toward " + layer.target() + " (what-if): lands "
                    : "Chase toward " + layer.target() + ": lands ") + percent(layer.landed()));
        }
        var fails = new ArrayList<String>();
        addFail(fails, layer.noFloor(), "no floor");
        addFail(fails, layer.waterFloor(), "water on the floor");
        addFail(fails, layer.blocked(), "too little room");
        addFail(fails, layer.liquid(), "fluid at the body");
        addFail(fails, layer.unknown(), "unknown");
        if (!fails.isEmpty()) lines.add("  Fails: " + String.join(", ", fails));
        if (layer.kind() == TeleportData.Kind.RANDOM) {
            double upper = layer.projectileMisses(), lower = layer.projectileMissesAtLeast();
            lines.add("  An arrow fails all 64 tries " + (Math.abs(upper - lower) < 1e-4 ? percent(upper)
                    : percent(lower) + " to " + percent(upper)) + " of the time; it then stays put, still unhurt");
        }
        lines.add("  Lands in " + layer.allCells() + " blocks" + (layer.cells().size() < layer.allCells()
                ? "; the " + layer.cells().size() + " likeliest are drawn" : ""));
        return lines;
    }

    private static void addFail(List<String> fails, float share, String why) {
        if (share > 0.0005) fails.add(percent(share) + " " + why);
    }

    static List<Component> legend() {
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("Legend: showing " + layerName(TeleportClient.layer()).toLowerCase(Locale.ROOT)
                + "; change it in Overlays").withColor(PanelStyle.WHITE));
        lines.add(Component.empty().append(swatch(WanderOverlay.LESS_COLOR)).append(label(" less likely than an even share  "))
                .append(swatch(WanderOverlay.EVEN_COLOR)).append(label(" about even  "))
                .append(swatch(WanderOverlay.MORE_COLOR)).append(label(" likelier")));
        lines.add(Component.empty().append(swatch(TeleportOverlay.FAILED_COLOR)).append(label(" comes down, no room  "))
                .append(swatch(TeleportOverlay.LIQUID_COLOR)).append(label(" comes down, fluid  "))
                .append(swatch(TeleportOverlay.SQUARE_COLOR)).append(label(" chase square  "))
                .append(swatch(TeleportOverlay.START_COLOR)).append(label(" where it stood")));
        return lines;
    }

    static String layerName(TeleportClient.Layer layer) {
        return switch (layer) {
            case RANDOM -> "Random landings";
            case CHASE -> "Chase landings";
            case FAILED -> "Failed landings";
            case OFF -> "Off";
        };
    }

    static String layerHelp(TeleportClient.Layer layer) {
        return switch (layer) {
            case RANDOM -> "Where an enderman's random teleport lands, after damage, in daylight, when wet or stared at up close.";
            case CHASE -> "Where its teleport toward its target lands, from 16 blocks toward it.";
            case FAILED -> "Where random teleports come down but the body has no room or would touch a fluid.";
            case OFF -> "No teleport tiles.";
        };
    }

    /** Each landing block's share if every landing block were equally likely; 0 when none lands. */
    static double even(Layer layer) {
        int spots = 0;
        for (Cell cell : layer.cells()) if (cell.landed() > 0) spots++;
        // Cut short, the unsent blocks may hold landings too; every block with a share bounds them.
        if (layer.cells().size() < layer.allCells()) spots = layer.allCells();
        return spots == 0 ? 0 : layer.landed() / spots;
    }

    static String percent(double share) {
        if (share <= 0) return "0%";
        if (share >= 0.995) return share >= 1 ? "100%" : "over 99%";
        if (share < 0.001) return "under 0.1%";
        return share >= 0.1 ? Math.round(share * 100) + "%" : String.format(Locale.ROOT, "%.1f%%", share * 100);
    }

    private static String seconds(int ticks) { return (ticks + 19) / 20 + " s"; }

    private static String blockName(String id) { return typeName(id); }

    private static Component warn(String text) { return Component.literal(text).withColor(PanelStyle.WARNING); }
    private static MutableComponent swatch(int rgb) { return Component.literal("■").withColor(rgb); }
    private static MutableComponent label(String text) { return Component.literal(text).withColor(PanelStyle.MUTED); }
}
