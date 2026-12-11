package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Finding;
import dev.observatory.model.VillageData.Marker;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Span;
import dev.observatory.model.VillageData.Stats;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Turns a finished village check into a {@link View}: totals and plain-language findings. Pure
 * data, so it is unit-tested without a world. See docs/VILLAGE_CHECK.md.
 */
final class VillageReport {
    private static final String NITWIT = "minecraft:nitwit";
    private static final String NONE = "minecraft:none";

    /**
     * What the check found. {@code exits} counts steps out of the box; {@code areaComplete} is
     * false when the walk area hit its size limit; {@code areaUnknown} when it touched unloaded
     * chunks.
     */
    record Context(Scope scope, Point anchor, int radius, List<List<Span>> schedules, List<Resident> residents,
            List<Poi> pois, List<Route> routes, List<BlockPoint> cells, List<Marker> markers, int walkCells, int exits,
            boolean areaComplete, boolean areaUnknown, int unknownChunks, List<String> notes) {
        Context {
            schedules = schedules.stream().map(List::copyOf).toList();
            residents = List.copyOf(residents);
            pois = List.copyOf(pois);
            routes = List.copyOf(routes);
            cells = List.copyOf(cells);
            markers = List.copyOf(markers);
            notes = List.copyOf(notes);
        }
    }

    private VillageReport() {}

    static View build(Context context) {
        Stats stats = stats(context);
        var findings = findings(context);
        String note = (context.scope() == Scope.VILLAGE ? "Village" : "Villager") + " check: " + context.residents().size()
                + plural(context.residents().size(), " villager", " villagers") + ", " + context.routes().size()
                + plural(context.routes().size(), " planned route", " planned routes") + ".";
        for (String extra : context.notes()) note = InspectionNotices.join(note, extra);
        Status status = context.residents().isEmpty() && context.cells().isEmpty() ? Status.UNKNOWN : Status.READY;
        return new View(status, context.scope(), context.anchor(), context.radius(), 100, InspectionLimits.text(note), 0, 0,
                context.schedules(), context.residents(), context.pois(), context.routes(), context.cells(),
                context.markers(), stats, findings, Math.min(context.walkCells(), InspectionLimits.MAX_VILLAGE_AREA),
                context.unknownChunks());
    }

    static Stats stats(Context context) {
        int babies = 0, unsupported = 0;
        for (Resident resident : context.residents()) {
            if (resident.has(VillageData.RESIDENT_BABY)) babies++;
            if (resident.has(VillageData.RESIDENT_UNSUPPORTED)) unsupported++;
        }
        int beds = 0, freeBeds = 0, jobs = 0, freeJobs = 0, bells = 0;
        for (Poi poi : context.pois()) {
            switch (poi.kind()) {
                case BED -> {
                    beds++;
                    if (poi.free() > 0) freeBeds++;
                }
                case JOB -> {
                    jobs++;
                    if (poi.free() > 0) freeJobs++;
                }
                case BELL -> bells++;
            }
        }
        int reached = 0, close = 0, fellShort = 0, tooFar = 0, unknown = 0;
        for (Route route : context.routes()) {
            switch (route.outcome()) {
                case REACHED -> reached++;
                case CLOSE -> close++;
                case SHORT, NO_ROUTE -> fellShort++;
                case TOO_FAR -> tooFar++;
                case UNKNOWN -> unknown++;
            }
        }
        return new Stats(context.residents().size(), babies, unsupported, beds, freeBeds, jobs, freeJobs, bells, reached,
                close, fellShort, tooFar, unknown);
    }

    static List<Finding> findings(Context context) {
        var lines = new LinkedHashSet<String>();
        var residents = context.residents();
        for (Purpose purpose : Purpose.values()) {
            var stuck = new ArrayList<Route>();
            for (Route route : context.routes()) {
                if (route.now() && route.to() == purpose && fellShort(route.outcome())) stuck.add(route);
            }
            if (stuck.isEmpty()) continue;
            Route example = stuck.getFirst();
            lines.add(count(stuck.size(), "villager can't walk to its ", "villagers can't walk to their ") + noun(purpose)
                    + ": the route from " + label(residents.get(example.resident())) + " " + ending(example) + ". "
                    + consequence(purpose));
        }
        var dayShort = new ArrayList<Route>();
        for (Route route : context.routes()) if (!route.now() && fellShort(route.outcome())) dayShort.add(route);
        if (!dayShort.isEmpty()) {
            Route example = dayShort.getFirst();
            lines.add(count(dayShort.size(), "route", "routes") + " between places through the day "
                    + (dayShort.size() == 1 ? "falls" : "fall") + " short: from " + noun(example.from()) + " to "
                    + noun(example.to()) + ", " + label(residents.get(example.resident())) + " " + ending(example) + ".");
        }
        int tooFar = 0;
        Route farExample = null;
        for (Route route : context.routes()) {
            if (route.now() && route.outcome() == Outcome.TOO_FAR) {
                tooFar++;
                if (farExample == null) farExample = route;
            }
        }
        if (farExample != null) {
            lines.add(count(tooFar, "place is", "places are") + " too far to walk straight to, such as the "
                    + noun(farExample.to()) + " of " + label(residents.get(farExample.resident()))
                    + ". Past 150 blocks to a bed or 100 to anything else, villagers head there in random hops,"
                    + " which this check doesn't plan.");
        }
        int unreachedBeds = 0, unreachedJobs = 0;
        for (Poi poi : context.pois()) {
            if (!poi.has(VillageData.POI_UNREACHED) || poi.free() == 0) continue;
            if (poi.kind() == PoiKind.BED) unreachedBeds++;
            if (poi.kind() == PoiKind.JOB) unreachedJobs++;
        }
        if (unreachedBeds > 0) {
            lines.add(count(unreachedBeds, "free bed has", "free beds have") + " no standing spot beside "
                    + (unreachedBeds == 1 ? "it" : "them") + " in the walk area, so no villager here can walk to "
                    + (unreachedBeds == 1 ? "it" : "them") + ".");
        }
        if (unreachedJobs > 0) {
            lines.add(count(unreachedJobs, "free workstation has", "free workstations have")
                    + " no standing spot beside " + (unreachedJobs == 1 ? "it" : "them")
                    + " in the walk area, so no villager here can walk to " + (unreachedJobs == 1 ? "it" : "them") + ".");
        }
        int homeless = 0, jobless = 0;
        for (Resident resident : residents) {
            if (resident.has(VillageData.RESIDENT_UNSUPPORTED)) continue;
            if (resident.home() < 0) homeless++;
            boolean mayWork = !resident.has(VillageData.RESIDENT_BABY) && !NITWIT.equals(resident.profession());
            if (mayWork && resident.job() < 0) jobless++;
        }
        if (homeless > 0) {
            int freeBeds = 0;
            for (Poi poi : context.pois()) if (poi.kind() == PoiKind.BED && poi.free() > 0) freeBeds++;
            lines.add(count(homeless, "villager has", "villagers have") + " no bed"
                    + (freeBeds == 0 ? " and there is no free bed in the check." : "; " + count(freeBeds, "free bed is", "free beds are")
                            + " in the check."));
        }
        if (jobless > 0) {
            lines.add(count(jobless, "adult villager has", "adult villagers have") + " no workstation.");
        }
        int unsupported = 0;
        for (Resident resident : residents) if (resident.has(VillageData.RESIDENT_UNSUPPORTED)) unsupported++;
        if (unsupported > 0) {
            lines.add(count(unsupported, "villager uses", "villagers use") + " walking rules or a body this check doesn't"
                    + " model, so " + (unsupported == 1 ? "it has" : "they have") + " no planned routes.");
        }
        if (context.exits() > 0) {
            int side = 2 * context.radius() + 1;
            lines.add("Walkable ground leaves the checked " + side + "×" + side + " box in " + context.exits()
                    + plural(context.exits(), " place", " places") + " (marked). Villagers can walk on from there;"
                    + " the box is not how far they wander.");
        }
        if (!context.areaComplete()) {
            lines.add("The walk area passed " + String.format(Locale.ROOT, "%,d", InspectionLimits.MAX_VILLAGE_AREA)
                    + " standing spots and stopped there; it may be larger.");
        }
        if (context.unknownChunks() > 0 || context.areaUnknown()) {
            lines.add("Some chunks the check needed aren't loaded, so routes and the walk area near them are unknown.");
        }
        boolean allArrive = !context.routes().isEmpty();
        for (Route route : context.routes()) allArrive &= route.outcome().arrives();
        if (allArrive) {
            lines.add("Every planned route arrives: each villager can walk to each of its places.");
        }
        return lines.stream().limit(InspectionLimits.MAX_VILLAGE_FINDINGS)
                .map(line -> new Finding(InspectionLimits.text(line))).toList();
    }

    private static boolean fellShort(Outcome outcome) { return outcome == Outcome.SHORT || outcome == Outcome.NO_ROUTE; }

    private static String ending(Route route) {
        if (route.outcome() == Outcome.NO_ROUTE || route.nodes().isEmpty()) return "finds no way";
        BlockPoint end = route.nodes().getLast();
        return "stops " + route.gap() + plural(route.gap(), " block", " blocks") + " short at " + end.x() + " " + end.y()
                + " " + end.z();
    }

    private static String consequence(Purpose purpose) {
        return switch (purpose) {
            case HOME -> "A villager whose routes keep falling short gives its bed up after 60 seconds.";
            case WORK -> "A villager whose routes keep falling short gives its workstation up after 60 seconds.";
            case MEET -> "A villager whose routes keep falling short forgets the bell after 10 seconds.";
        };
    }

    static String noun(Purpose purpose) {
        return switch (purpose) {
            case HOME -> "bed";
            case WORK -> "workstation";
            case MEET -> "meeting bell";
        };
    }

    /** A villager in a sentence: its custom name, or its profession and where it stands. */
    static String label(Resident resident) {
        String who;
        if (!resident.name().isBlank() && !resident.name().equals("Villager")) {
            who = resident.name();
        } else {
            String profession = resident.profession();
            int colon = profession.indexOf(':');
            String job = (colon >= 0 ? profession.substring(colon + 1) : profession).replace('_', ' ');
            who = NONE.equals(profession) || job.isBlank() ? "an unemployed villager" : "the " + job;
            if (resident.has(VillageData.RESIDENT_BABY)) who = "a baby villager";
        }
        Point at = resident.position();
        return who + " at " + (int) Math.floor(at.x()) + " " + (int) Math.floor(at.y()) + " " + (int) Math.floor(at.z());
    }

    private static String count(int count, String one, String many) { return count + " " + (count == 1 ? one : many); }

    private static String plural(int count, String one, String many) { return count == 1 ? one : many; }
}
