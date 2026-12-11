package dev.observatory.client;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Finding;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Span;
import dev.observatory.model.VillageData.Stats;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import dev.observatory.village.VillageWords;
import java.util.ArrayList;
import java.util.List;

/**
 * Panel wording for a village check. Pure functions of the view, so tests need no game. Lines
 * keep what is seen now, the walk area and the planned routes apart: planned routes are what
 * the villagers' own path search would plan on the blocks as they stand, not recordings.
 */
final class VillageText {
    /** How a line should be colored. */
    enum Tone { PLAIN, MUTED, HEADING, GOOD, WARNING, SHORT }

    record Line(String text, Tone tone) {
        static final Line BLANK = new Line("", Tone.PLAIN);
    }

    private VillageText() {}

    /** The header: what is being checked, or how far the check has got. */
    static String title(View view, boolean pending, boolean picked, Scope scope) {
        if (view == null) {
            if (pending) return scope == Scope.VILLAGE ? "Asking the server to check this village…"
                    : "Asking the server to check this villager…";
            return picked ? "No current result. Rescan to check again." : "Pick a bell or select a villager";
        }
        return switch (view.status()) {
            case SCANNING -> "Mapping walkable ground… " + view.progress() + "%";
            case ROUTING -> "Planning routes… " + view.progress() + "%";
            case READY -> view.scope() == Scope.VILLAGE ? villageTitle(view) : villagerTitle(view);
            case UNKNOWN -> "Village check unavailable";
            case UNSUPPORTED -> "Not a vanilla villager";
        };
    }

    /** The line under the header: how the planned routes end, or why there is no result. */
    static Line summary(View view) {
        if (view == null) return null;
        if (view.status() != Status.READY) {
            return view.status() == Status.SCANNING || view.status() == Status.ROUTING ? null
                    : new Line(view.note(), Tone.WARNING);
        }
        Stats stats = view.stats();
        int arrive = stats.reached() + stats.close();
        int total = arrive + stats.fellShort() + stats.tooFar() + stats.unknown();
        if (total == 0) return new Line("No routes to plan: no villager here remembers a place in the check.", Tone.MUTED);
        var text = new StringBuilder("Planned routes: ").append(arrive).append(" of ").append(total).append(" arrive");
        if (stats.fellShort() > 0) {
            text.append(" · ").append(stats.fellShort()).append(stats.fellShort() == 1 ? " falls short" : " fall short");
        }
        if (stats.tooFar() > 0) text.append(" · ").append(stats.tooFar()).append(" too far to plan");
        if (stats.unknown() > 0) text.append(" · ").append(stats.unknown()).append(" unknown");
        Tone tone = stats.fellShort() > 0 ? Tone.SHORT : stats.tooFar() + stats.unknown() > 0 ? Tone.WARNING : Tone.GOOD;
        return new Line(text.toString(), tone);
    }

    /** Findings first, then the villagers and their routes, the places, the walk area and the note. */
    static List<Line> details(View view) {
        var lines = new ArrayList<Line>();
        if (view == null) return lines;
        for (Finding finding : view.findings()) {
            lines.add(new Line(finding.text(), switch (finding.level()) {
                case WARNING -> Tone.WARNING;
                case GOOD -> Tone.GOOD;
                case NOTE -> Tone.PLAIN;
            }));
        }
        if (view.status() == Status.READY) {
            if (!lines.isEmpty()) lines.add(Line.BLANK);
            residents(view, lines);
            lines.add(Line.BLANK);
            places(view, lines);
            lines.add(Line.BLANK);
            area(view, lines);
        }
        if (!view.note().isBlank()) {
            lines.add(Line.BLANK);
            lines.add(new Line(view.note(), Tone.MUTED));
        }
        return lines;
    }

    private static void residents(View view, List<Line> lines) {
        lines.add(new Line("Villagers and planned routes", Tone.HEADING));
        if (view.residents().isEmpty()) {
            lines.add(new Line("No loaded villager is in the check.", Tone.MUTED));
            return;
        }
        for (int index = 0; index < view.residents().size(); index++) {
            Resident resident = view.residents().get(index);
            lines.add(new Line(capitalize(VillageWords.label(resident)) + flags(resident), Tone.PLAIN));
            if (resident.has(VillageData.RESIDENT_UNSUPPORTED)) {
                lines.add(new Line("  Modded villager: its walking isn't planned.", Tone.MUTED));
                continue;
            }
            String schedule = schedule(view, resident);
            if (!schedule.isEmpty()) lines.add(new Line("  " + schedule, Tone.MUTED));
            for (Purpose purpose : Purpose.values()) {
                Line route = placeLine(view, index, resident, purpose);
                if (route != null) lines.add(route);
            }
            Line day = dayLine(view, index);
            if (day != null) lines.add(day);
        }
        lines.add(new Line("Routes are what the villagers' own path search plans on the blocks as they stand; "
                + "not recordings of where they walked.", Tone.MUTED));
    }

    /** One place a villager remembers and how the route from where it stands ends. */
    private static Line placeLine(View view, int index, Resident resident, Purpose purpose) {
        int place = resident.place(purpose);
        if (place < 0) {
            boolean expected = purpose == Purpose.HOME
                    || purpose == Purpose.WORK && !resident.has(VillageData.RESIDENT_BABY)
                            && !"minecraft:nitwit".equals(resident.profession());
            return expected ? new Line("  No " + VillageWords.noun(purpose) + " in the check.", Tone.MUTED) : null;
        }
        Poi poi = view.pois().get(place);
        var text = new StringBuilder("  ").append(capitalize(VillageWords.noun(purpose))).append(' ')
                .append(poi.x()).append(' ').append(poi.y()).append(' ').append(poi.z());
        Route route = find(view, index, null, purpose);
        if (route == null) return new Line(text.append(": not planned.").toString(), Tone.MUTED);
        text.append(": ").append(outcome(route));
        return new Line(text.toString(), tone(route.outcome()));
    }

    /** The day's routes between places, in schedule order. */
    private static Line dayLine(View view, int index) {
        var legs = new ArrayList<Route>();
        for (Route route : view.routes()) if (route.resident() == index && !route.now()) legs.add(route);
        if (legs.isEmpty()) return null;
        var text = new StringBuilder("  Day: ");
        boolean short_ = false, unsure = false;
        for (int leg = 0; leg < legs.size(); leg++) {
            Route route = legs.get(leg);
            if (leg > 0) text.append(" · ");
            text.append(VillageWords.noun(route.from())).append(" → ").append(VillageWords.noun(route.to()))
                    .append(' ').append(route.outcome().arrives() ? "arrives" : shortWord(route.outcome()));
            short_ |= route.outcome() == Outcome.SHORT || route.outcome() == Outcome.NO_ROUTE;
            unsure |= route.outcome() == Outcome.TOO_FAR || route.outcome() == Outcome.UNKNOWN;
        }
        return new Line(text.toString(), short_ ? Tone.SHORT : unsure ? Tone.WARNING : Tone.GOOD);
    }

    /** How a route ends, in a few words. */
    static String outcome(Route route) {
        String searches = route.searches() > 1 ? " in " + route.searches() + " searches" : "";
        return switch (route.outcome()) {
            case REACHED -> "arrives" + searches;
            case CLOSE -> "arrives beside it" + searches;
            case SHORT -> "stops " + Words.count(route.gap(), "block") + " short" + searches;
            case TOO_FAR -> "too far to plan (" + route.gap() + " blocks): walks in random hops";
            case NO_ROUTE -> "no route";
            case UNKNOWN -> "unknown: needs unloaded chunks";
        };
    }

    private static String shortWord(Outcome outcome) {
        return switch (outcome) {
            case REACHED, CLOSE -> "arrives";
            case SHORT -> "falls short";
            case TOO_FAR -> "too far";
            case NO_ROUTE -> "no route";
            case UNKNOWN -> "unknown";
        };
    }

    private static Tone tone(Outcome outcome) {
        return switch (outcome) {
            case REACHED, CLOSE -> Tone.GOOD;
            case SHORT, NO_ROUTE -> Tone.SHORT;
            case TOO_FAR, UNKNOWN -> Tone.WARNING;
        };
    }

    /**
     * A villager's schedule as clock times, with what it is doing now:
     * "Now work · idle 06:00, work 08:00, meet 15:00, idle 17:00, rest 18:00".
     */
    static String schedule(View view, Resident resident) {
        var text = new StringBuilder("Now ").append(VillageWords.activity(resident.now()));
        if (resident.has(VillageData.RESIDENT_SLEEPING)) text.append(" (asleep)");
        if (resident.schedule() < 0 || resident.schedule() >= view.schedules().size()) {
            return text.append(" · schedule not read").toString();
        }
        List<Span> spans = view.schedules().get(resident.schedule());
        text.append(" · ");
        for (int index = 0; index < spans.size(); index++) {
            Span span = spans.get(index);
            if (index > 0) text.append(", ");
            text.append(VillageWords.activity(span.activity())).append(' ').append(VillageWords.clock(span.tick()));
        }
        return text.toString();
    }

    private static void places(View view, List<Line> lines) {
        Stats stats = view.stats();
        lines.add(new Line("Places seen now", Tone.HEADING));
        lines.add(new Line(Words.count(stats.beds(), "bed") + " (" + stats.freeBeds() + " free) · "
                + Words.count(stats.jobs(), "workstation") + " (" + stats.freeJobs() + " free) · "
                + Words.count(stats.bells(), "bell"), Tone.PLAIN));
        int unreached = 0;
        var example = "";
        for (Poi poi : view.pois()) {
            if (!poi.has(VillageData.POI_UNREACHED)) continue;
            if (unreached++ == 0) example = kindNoun(poi) + " at " + poi.x() + " " + poi.y() + " " + poi.z();
        }
        if (unreached > 0) {
            lines.add(new Line(unreached == 1 ? "No walkable spot is close enough to use the " + example + "."
                    : unreached + " places have no walkable spot close enough to use them, such as the " + example + ".",
                    Tone.SHORT));
        }
        if (stats.babies() > 0 || stats.unsupported() > 0) {
            var text = new StringBuilder(Words.count(stats.villagers(), "villager"));
            if (stats.babies() > 0) text.append(" · ").append(stats.babies()).append(stats.babies() == 1 ? " baby" : " babies");
            if (stats.unsupported() > 0) text.append(" · ").append(stats.unsupported()).append(" modded, not planned");
            lines.add(new Line(text.toString(), Tone.PLAIN));
        }
    }

    private static void area(View view, List<Line> lines) {
        int side = view.radius() * 2 + 1;
        lines.add(new Line("Walk area", Tone.HEADING));
        lines.add(new Line(Words.number(view.walkCells()) + " standing spots connect to "
                + (view.scope() == Scope.VILLAGE ? "the bell and the villagers" : "the villager") + " within the checked "
                + side + "×" + side + " box" + (view.truncated() ? "; the nearest " + Words.number(view.cells().size())
                        + " are drawn." : "."), Tone.PLAIN));
        int exits = 0;
        for (VillageData.Marker marker : view.markers()) if (marker.kind() == VillageData.MarkerKind.EXIT) exits++;
        if (exits > 0) lines.add(new Line("Walkable ground leaves the box at " + Words.count(exits, "marked spot") + ".", Tone.PLAIN));
        if (view.unknownChunks() > 0) {
            lines.add(new Line(Words.count(view.unknownChunks(), "chunk") + " in the box aren't loaded, so the area and "
                    + "routes there are unknown.", Tone.WARNING));
        }
        lines.add(new Line("The box is where the check stops, not how far villagers wander.", Tone.MUTED));
    }

    private static String villageTitle(View view) {
        Point at = view.anchor();
        return "Bell at " + (int) Math.floor(at.x()) + " " + (int) Math.floor(at.y()) + " " + (int) Math.floor(at.z())
                + " · " + Words.count(view.stats().villagers(), "villager") + " · " + Words.count(view.stats().beds(), "bed");
    }

    private static String villagerTitle(View view) {
        for (Resident resident : view.residents()) {
            if (resident.has(VillageData.RESIDENT_SELECTED)) return capitalize(VillageWords.label(resident));
        }
        return "Villager check";
    }

    private static String flags(Resident resident) {
        return resident.has(VillageData.RESIDENT_SELECTED) ? " (selected)" : "";
    }

    private static String kindNoun(Poi poi) {
        return switch (poi.kind()) {
            case BED -> "bed";
            case JOB -> "workstation";
            case BELL -> "bell";
        };
    }

    private static Route find(View view, int resident, Purpose from, Purpose to) {
        for (Route route : view.routes()) {
            if (route.resident() == resident && route.from() == from && route.to() == to) return route;
        }
        return null;
    }

    static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
