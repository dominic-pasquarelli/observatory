package dev.observatory.client;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Bee;
import dev.observatory.model.ApiaryData.Finding;
import dev.observatory.model.ApiaryData.Hive;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Stats;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Panel wording for a bee check. Pure functions of the view, so tests need no game. Every line
 * says whether it is seen now, reachable airspace, or a model estimate.
 */
final class ApiaryText {
    /** How a line should be colored. */
    enum Tone { PLAIN, MUTED, HEADING, GOOD, WARNING, LOSS, MODEL }

    record Line(String text, Tone tone) {
        static final Line BLANK = new Line("", Tone.PLAIN);
    }

    /** Horizontal Direction 2D data values: south, west, north, east. */
    private static final String[] FACING = {"south", "west", "north", "east"};

    private ApiaryText() {}

    /** The header: what is being checked, or how far the check has got. */
    static String title(View view, boolean pending, boolean picked) {
        if (view == null) {
            if (pending) return "Asking the server to check this hive…";
            return picked ? "No current result. Rescan to check again." : "Pick a beehive or bee nest";
        }
        return switch (view.status()) {
            case SCANNING -> "Reading the terrain… " + view.progress() + "%";
            case SIMULATING -> "Modelling bees on a copy of the terrain…";
            case READY -> hiveName(view) + " · " + count(view.hives().size(), "hive") + " · "
                    + count(totalBees(view), "bee");
            case UNKNOWN -> "Bee check unavailable";
            case UNSUPPORTED -> "Not a vanilla hive";
        };
    }

    /** The line under the header: the model's headline, or why there is no result. */
    static Line summary(View view) {
        if (view == null) return null;
        if (view.status() != Status.READY) {
            return view.status() == Status.SCANNING || view.status() == Status.SIMULATING ? null
                    : new Line(view.note(), Tone.WARNING);
        }
        Stats stats = view.stats();
        if (stats.runs() == 0) return new Line("No bees to model. Choose Full hives to model new ones.", Tone.MUTED);
        int total = stats.home() + stats.homeless() + stats.left() + stats.died();
        int lost = stats.homeless() + stats.left();
        // Totals are over every run, so the line says how many runs and bees they count.
        var text = new StringBuilder("Model · ").append(count(stats.runs(), "run")).append(" × ")
                .append(count(stats.bees(), "bee")).append(": ").append(stats.home()).append(" of ").append(total)
                .append(" home after ").append(count(stats.days(), "day"));
        if (lost > 0) text.append(" · ").append(lost).append(" lost");
        if (stats.died() > 0) text.append(" · ").append(stats.died()).append(" died");
        return new Line(text.toString(), stats.died() > 0 || lost > 0 ? Tone.LOSS : Tone.GOOD);
    }

    /** Findings first, then what is seen now, the reachable airspace, the model totals and the note. */
    static List<Line> details(View view) {
        var lines = new ArrayList<Line>();
        if (view == null) return lines;
        for (Finding finding : view.findings()) {
            lines.add(finding.modelled() ? new Line("Model: " + finding.text(), Tone.MODEL)
                    : new Line("Now: " + finding.text(), Tone.WARNING));
        }
        if (view.status() == Status.READY || !view.hives().isEmpty()) {
            if (!lines.isEmpty()) lines.add(Line.BLANK);
            observed(view, lines);
        }
        if (view.status() == Status.READY) {
            lines.add(Line.BLANK);
            lines.add(new Line("Reachable airspace", Tone.HEADING));
            lines.add(new Line(number(view.reachCells()) + " air cells are reachable from the hive fronts within "
                    + view.radius() + " blocks" + (view.unknownCells() > 0
                            ? "; " + number(view.unknownCells()) + " are unknown because their chunks aren't ticking." : "."),
                    Tone.PLAIN));
            lines.add(new Line("The survey box ends there; it isn't a limit on how far a bee can fly.", Tone.MUTED));
            lines.add(Line.BLANK);
            model(view.stats(), view.markers(), lines);
        }
        if (!view.note().isBlank()) {
            lines.add(Line.BLANK);
            lines.add(new Line(view.note(), Tone.MUTED));
        }
        return lines;
    }

    private static void observed(View view, List<Line> lines) {
        lines.add(new Line("Seen now", Tone.HEADING));
        for (Hive hive : view.hives()) lines.add(hive(hive));
        int nectar = 0, homeless = 0, modded = 0, stung = 0;
        for (Bee bee : view.bees()) {
            if (bee.has(ApiaryData.BEE_NECTAR)) nectar++;
            if (bee.has(ApiaryData.BEE_STUNG)) stung++;
            if (bee.has(ApiaryData.BEE_UNSUPPORTED)) modded++;
            else if (bee.hive() < 0) homeless++;
        }
        if (!view.bees().isEmpty()) {
            var text = new StringBuilder(count(view.bees().size(), "bee")).append(" out of their hives");
            if (nectar > 0) text.append(" · ").append(nectar).append(" carrying nectar");
            if (homeless > 0) text.append(" · ").append(homeless).append(" without a hive here");
            if (stung > 0) text.append(" · ").append(stung).append(" stung and dying");
            if (modded > 0) text.append(" · ").append(modded).append(" modded, not modelled");
            lines.add(new Line(text.toString(), homeless > 0 || stung > 0 ? Tone.WARNING : Tone.PLAIN));
        }
        Map<MarkerKind, Integer> seen = new EnumMap<>(MarkerKind.class);
        for (Marker marker : view.markers()) {
            if (!marker.kind().modelled()) seen.merge(marker.kind(), 1, Integer::sum);
        }
        int flowers = seen.getOrDefault(MarkerKind.FLOWER, 0);
        if (view.status() == Status.READY) {
            lines.add(new Line(flowers == 0 ? "No flower touches the reachable airspace."
                    : count(flowers, "flower") + " bees can reach.", flowers == 0 ? Tone.WARNING : Tone.PLAIN));
        }
        var hazards = new ArrayList<String>();
        for (var entry : seen.entrySet()) {
            if (entry.getKey() != MarkerKind.FLOWER) hazards.add(markerName(entry.getKey()) + " ×" + entry.getValue());
        }
        if (!hazards.isEmpty()) lines.add(new Line("Hazards bees can reach: " + String.join(", ", hazards) + ".", Tone.WARNING));
    }

    private static Line hive(Hive hive) {
        var text = new StringBuilder(hive.has(ApiaryData.HIVE_NEST) ? "Nest " : "Hive ")
                .append(hive.x()).append(' ').append(hive.y()).append(' ').append(hive.z());
        if (hive.has(ApiaryData.HIVE_CLICKED)) text.append(" (picked)");
        text.append(", facing ").append(hive.facing() >= 0 && hive.facing() < FACING.length ? FACING[hive.facing()] : "?")
                .append(": ").append(hive.inside()).append(" in, ").append(hive.outside()).append(" out, honey ")
                .append(hive.honey()).append(" of 5");
        boolean problem = false;
        if (hive.has(ApiaryData.HIVE_FRONT_BLOCKED)) {
            text.append(" · front blocked");
            problem = true;
        }
        if (hive.has(ApiaryData.HIVE_FIRE_NEARBY)) {
            text.append(" · fire beside it");
            problem = true;
        }
        if (hive.has(ApiaryData.HIVE_UNSUPPORTED)) {
            text.append(" · modded, not modelled");
            problem = true;
        }
        return new Line(text.toString(), problem ? Tone.WARNING : Tone.PLAIN);
    }

    private static void model(Stats stats, List<Marker> markers, List<Line> lines) {
        if (stats.runs() == 0) {
            lines.add(new Line("Model estimate: nothing modelled.", Tone.HEADING));
            return;
        }
        lines.add(new Line("Model estimate: " + count(stats.runs(), "run") + " of " + count(stats.days(), "day")
                + ", " + count(stats.bees(), "bee") + " each", Tone.HEADING));
        lines.add(new Line("At the end: " + stats.home() + " home, " + stats.homeless() + " homeless, "
                + stats.left() + " left the area, " + stats.died() + " died.",
                stats.homeless() + stats.left() + stats.died() > 0 ? Tone.LOSS : Tone.GOOD));
        lines.add(new Line(count(stats.pollinations(), "pollination") + " · " + count(stats.honey(), "honey delivery")
                + ".", Tone.PLAIN));
        lines.add(new Line("Forgot the hive " + times(stats.forgot()) + " · route home failed " + times(stats.routeFailed())
                + " · turned away by a full hive " + times(stats.hiveFull()) + ".",
                stats.forgot() + stats.routeFailed() > 0 ? Tone.LOSS : Tone.PLAIN));
        lines.add(new Line("Of the time bees spent outside: " + percent(stats.beyondForgetPermille())
                + " more than 32 blocks from home, " + percent(stats.nightOutsidePermille()) + " at night.", Tone.PLAIN));
        Map<MarkerKind, Integer> events = new EnumMap<>(MarkerKind.class);
        for (Marker marker : markers) if (marker.kind().modelled()) events.merge(marker.kind(), marker.count(), Integer::sum);
        if (!events.isEmpty()) {
            var parts = new ArrayList<String>();
            for (var entry : events.entrySet()) parts.add(markerName(entry.getKey()) + " ×" + entry.getValue());
            lines.add(new Line("Marked in the world: " + String.join(", ", parts) + ".", Tone.MODEL));
        }
        lines.add(new Line("Estimates from replaying vanilla bee rules on a copy of the terrain in clear weather; "
                + "not a recording.", Tone.MUTED));
    }

    /** A count with thousands separators, as 244,630. */
    static String number(long value) { return String.format(Locale.ROOT, "%,d", value); }

    /** What a marker shows, as a short label. */
    static String markerName(MarkerKind kind) {
        return switch (kind) {
            case FLOWER -> "flowers";
            case WITHER_ROSE -> "wither roses";
            case CACTUS -> "cactus";
            case FIRE -> "fire";
            case LAVA -> "lava";
            case POWDER_SNOW -> "powder snow";
            case LOST -> "forgot the hive";
            case ROUTE_FAILED -> "no route home";
            case LEFT_AREA -> "left the area";
            case DEATH -> "deaths";
        };
    }

    private static String hiveName(View view) {
        for (Hive hive : view.hives()) {
            if (hive.has(ApiaryData.HIVE_CLICKED)) return hive.has(ApiaryData.HIVE_NEST) ? "Bee nest" : "Beehive";
        }
        return "Beehive";
    }

    private static int totalBees(View view) {
        int total = view.bees().size();
        for (Hive hive : view.hives()) total += hive.inside();
        return total;
    }

    static String count(int value, String noun) {
        if (value == 1) return "1 " + noun;
        boolean consonantY = noun.length() > 1 && noun.endsWith("y") && "aeiou".indexOf(noun.charAt(noun.length() - 2)) < 0;
        String plural = consonantY ? noun.substring(0, noun.length() - 1) + "ies" : noun + "s";
        return value + " " + plural;
    }

    private static String times(int value) { return value == 1 ? "once" : value + " times"; }

    private static String percent(int permille) {
        return String.format(Locale.ROOT, "%.1f%%", permille / 10.0);
    }
}
