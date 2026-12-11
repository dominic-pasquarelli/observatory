package dev.observatory.client;

import dev.observatory.client.WanderClient.Layer;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.Preference;
import dev.observatory.model.WanderData.Rule;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import dev.observatory.wander.PickOdds;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Plain-language text for the wander check. Pure: it reads only the view, so every sentence can
 * be tested without a game. Next-pick odds, area pull and path cost stay in their own blocks, as
 * they answer different questions. See docs/WANDER_ODDS.md.
 */
final class WanderText {
    private WanderText() {}

    enum Tone { PLAIN, MUTED, HEADING, WARNING }

    record Line(String text, Tone tone) {
        static Line of(String text) { return new Line(text, Tone.PLAIN); }
        static Line muted(String text) { return new Line(text, Tone.MUTED); }
        static Line heading(String text) { return new Line(text, Tone.HEADING); }
        static Line warning(String text) { return new Line(text, Tone.WARNING); }
    }

    /** The block's title; {@code name} is the mob's display type name. */
    static String title(View view, boolean pending, String name) {
        if (view == null) return pending ? "Wander odds: asking the server…" : "Wander odds";
        return switch (view.status()) {
            case SCANNING -> "Wander odds: checking " + name + "… " + view.progress() + "%";
            case READY -> "Wander odds for " + name;
            case UNKNOWN -> "Wander odds unknown";
            case UNSUPPORTED -> "Wander odds not modelled for " + name;
        };
    }

    /** What a finished check found, blocked out by question. */
    static List<Line> details(View view) {
        var lines = new ArrayList<Line>();
        if (view == null) return lines;
        if (view.status() != Status.READY) {
            for (String note : view.notes()) lines.add(view.status() == Status.SCANNING ? Line.muted(note) : Line.warning(note));
            return lines;
        }
        Cell bestNext = null, bestPull = null;
        int costly = 0, highestCost = 0, unreachable = 0;
        for (Cell cell : view.cells()) {
            if (cell.next() > 0 && (bestNext == null || cell.next() > bestNext.next())) bestNext = cell;
            if (cell.pull() > 0 && (bestPull == null || cell.pull() > bestPull.pull())) bestPull = cell;
            if (cell.cost() > 0) {
                costly++;
                highestCost = Math.max(highestCost, cell.cost());
            }
            if ((cell.next() > 0 || cell.pull() > 0) && cell.has(WanderData.CELL_UNREACHABLE)) unreachable++;
        }

        var start = view.start();
        lines.add(Line.heading("Next pick, from where it stood at " + (int) Math.floor(start.x()) + " "
                + (int) Math.floor(start.y()) + " " + (int) Math.floor(start.z())));
        if (view.next() == null) {
            lines.add(Line.warning("Not drawn; the notes below say why."));
        } else {
            lines.add(bestNext == null ? Line.of("No spot can be picked; it stays put.")
                    : Line.of("Likeliest spot " + percent(view.next(bestNext)) + " at " + at(bestNext) + ", "
                            + times(view, bestNext, Layer.NEXT) + ". Stays put " + percent(view.nextNone()) + "."));
            if (view.nextUnreachable() > 0) {
                lines.add(Line.warning(percent(view.nextUnreachable()) + " of next picks are spots it can't walk to; "
                        + "it heads for them and stops short."));
            }
            if (view.nextUnknown() > 0) {
                lines.add(Line.warning(percent(view.nextUnknown()) + " of its draws land in unloaded chunks, so these "
                        + "odds are uncertain."));
            }
            lines.add(Line.muted(rule(view.next())));
        }

        lines.add(Line.of(""));
        lines.add(Line.heading("Area pull, over " + view.starts() + " standing " + (view.starts() == 1 ? "spot" : "spots")));
        if (view.area() == null || view.starts() == 0) {
            lines.add(Line.warning("No standing spot in the checked box counts toward the area pull."));
        } else {
            lines.add(bestPull == null ? Line.of("No spot can be picked from anywhere in the area.")
                    : Line.of("Likeliest spot " + percent(view.pull(bestPull)) + " at " + at(bestPull) + ", "
                            + times(view, bestPull, Layer.AREA) + "."));
            int across = 2 * view.radius() + 1;
            lines.add(Line.muted("Each spot's chance of being picked if the mob could be anywhere it can walk to in the "
                    + "checked box, " + across + " blocks across. It shows which spots draw wanders, not how long the mob "
                    + "stays."));
            lines.add(Line.muted(rule(view.area())));
            if (view.area().share() < 1) {
                lines.add(Line.warning("These odds cover at least " + percent(view.area().share())
                        + " of its picks; its other picks aren't drawn."));
            }
        }
        if (unreachable > 0) {
            lines.add(Line.warning(unreachable + (unreachable == 1 ? " spot it can be sent to is" : " spots it can be sent to are")
                    + " out of its walking reach."));
        }

        lines.add(Line.of(""));
        lines.add(Line.heading("Path cost"));
        lines.add(costly == 0 ? Line.of("No standing spot in the checked area adds route cost.")
                : Line.of(costly + (costly == 1 ? " spot adds" : " spots add") + " route cost, up to " + highestCost
                        + (highestCost == 255 ? " or more" : "") + "."));
        lines.add(Line.muted("Water, danger near fire and closed doors cost extra. Routes go around them, and a "
                + "wander pick never lands on one."));

        if (!view.notes().isEmpty()) {
            lines.add(Line.of(""));
            lines.add(Line.heading("Notes"));
            for (String note : view.notes()) lines.add(Line.muted(note));
        }
        return lines;
    }

    /** How a rule picks, in one sentence. */
    static String rule(Rule rule) {
        int across = 2 * rule.horizontal() + 1, up = 2 * rule.vertical() + 1;
        return switch (rule.source()) {
            case VILLAGER_IDLE -> "A villager's free stroll in its village";
            case VILLAGER_NEAR_PLACE -> "A villager's stroll near its workstation or bell";
            case STROLL -> "The plain random stroll";
            case STROLL_DRY -> "The stroll that avoids water";
            case GOLEM -> "An iron golem's stroll anywhere";
        } + ": best of " + PickOdds.TRIES + " random draws in a " + across + " × " + up + " × "
                + across + " box. " + (rule.sampler() == Sampler.LAND
                        ? "A draw inside the ground moves up to its surface, so deep ground catches more draws. "
                        : "Only draws that land on a standing spot count. ")
                + preference(rule.preference());
    }

    static String preference(Preference preference) {
        return switch (preference) {
            case NONE -> "Every spot scores the same, so the first usable draw wins.";
            case GRASS -> "It keeps a draw on grass over others, then the brightest.";
            case MYCELIUM -> "It keeps a draw on mycelium over others, then the brightest.";
            case DARK -> "It keeps the darkest draw.";
            case LIGHT -> "It keeps the brightest draw.";
            case NYLIUM -> "It keeps a draw on crimson nylium, away from what repels it.";
            case INFESTABLE -> "It keeps a draw on stone it can hide in.";
        };
    }

    static String layerName(Layer layer) {
        return switch (layer) {
            case NEXT -> "Next pick";
            case AREA -> "Area pull";
            case COST -> "Path cost";
            case OFF -> "Off";
        };
    }

    static String layerHelp(Layer layer) {
        return switch (layer) {
            case NEXT -> "Each spot's chance of being the mob's next random wander target, from where it stood when checked";
            case AREA -> "Each spot's chance of being picked, averaged over every spot the mob can walk to in the checked box";
            case COST -> "The extra cost the route search adds for each standing spot, such as water or danger near fire";
            case OFF -> "No heat tiles; reach marks still show if they are on";
        };
    }

    /** A chance as a short percentage that never rounds a real chance down to zero. */
    static String percent(double chance) {
        if (!(chance > 0)) return "0%";
        if (chance < 0.001) return "under 0.1%";
        if (chance < 0.1) return String.format(Locale.ROOT, "%.1f%%", chance * 100);
        if (chance > 0.995 && chance < 1) return "over 99%";
        return Math.round(chance * 100) + "%";
    }

    private static String at(Cell cell) { return cell.x() + " " + cell.y() + " " + cell.z(); }

    /** A spot's chance against an even share, as "3.2 times an even share". */
    static String times(View view, Cell cell, Layer layer) {
        double ratio = WanderHeat.ratio(view, cell, layer, WanderHeat.even(view, layer));
        return ratio >= 10 ? Math.round(ratio) + " times an even share"
                : String.format(Locale.ROOT, "%.1f times an even share", ratio);
    }
}
