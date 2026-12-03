package dev.observatory.navigation;

import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.api.ProcedureNavigation.Airfield;
import dev.observatory.api.ProcedureNavigation.Fix;
import dev.observatory.api.ProcedureNavigation.FixUser;
import dev.observatory.navigation.NavigationLibrary.ReferenceConflict;
import dev.observatory.navigation.ProcedureJson.SavedProcedure;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The reference rules between approaches, landing zones, airfields, procedures and fixes. The library runs each check
 * under its reference lock against the view captured after the last write, so the view is the current state. A
 * failed check throws {@link ReferenceConflict} naming the first record the change would leave dangling or
 * unbuildable. A route that a change leaves unbuildable is named in the order SIDs, STARs, approaches, each by name.
 */
final class ReferenceRules {
    private static final Comparator<SavedProcedure> PROCEDURE_ORDER = Comparator
            .comparingInt((SavedProcedure procedure) -> procedure.isSid() ? 0 : 1)
            .thenComparing(NavigationCatalog.byName(SavedProcedure::name, SavedProcedure::id));

    private ReferenceRules() {}

    /** An approach's gates for a write, each fix gate moved to its fix. Every fix must be in the approach's dimension. */
    static List<Gate> placeGates(NavigationCatalog view, String dimension, List<Gate> gates) {
        var placed = new ArrayList<Gate>(gates.size());
        for (Gate gate : gates) {
            if (gate == null || gate.fixId() == null) {
                placed.add(gate);
                continue;
            }
            Fix fix = fixIn(view, gate.fixId(), dimension);
            placed.add(gate.at(fix.x(), fix.z()));
        }
        return placed;
    }

    /** An approach's landing zone and airfield exist in its dimension, and the airfield lists the zone. */
    static void checkApproach(NavigationCatalog view, Route route) {
        if (route.landingZoneId() != null && !inDimension(view.zones.get(route.landingZoneId()), route.dimension())) {
            throw new ReferenceConflict("The landing zone does not exist in this dimension");
        }
        if (route.airfieldId() == null) return;
        Airfield airfield = airfieldIn(view, route.airfieldId(), route.dimension());
        if (route.landingZoneId() != null && !airfield.landingZoneIds().contains(route.landingZoneId())) {
            throw new ReferenceConflict("The landing zone does not belong to this airfield");
        }
    }

    /**
     * A procedure's airfield, a SID's landing zone and every fix exist in its dimension, and a SID departs from one
     * of its airfield's zones. A route that cannot be built throws {@link IllegalArgumentException}.
     */
    static void checkProcedure(NavigationCatalog view, SavedProcedure procedure) {
        Airfield airfield = airfieldIn(view, procedure.airfieldId(), procedure.dimension());
        if (procedure.isSid()) {
            if (!inDimension(view.zones.get(procedure.zoneId()), procedure.dimension())) {
                throw new ReferenceConflict("The landing zone does not exist in this dimension");
            }
            if (!airfield.landingZoneIds().contains(procedure.zoneId())) {
                throw new ReferenceConflict("The landing zone does not belong to this airfield");
            }
        }
        for (var point : procedure.points()) fixIn(view, point.fixId(), procedure.dimension());
        view.resolve(procedure, view.fixes::get, view.zones::get);
    }

    /**
     * An airfield's zones exist in its dimension and belong to no other airfield. An airfield that a procedure or
     * approach names keeps its dimension, and keeps the zones its SIDs depart from and its approaches land on.
     */
    static void checkAirfield(NavigationCatalog view, Airfield candidate) {
        var others = view.airfields.values().stream().filter(other -> !other.id().equals(candidate.id()))
                .sorted(NavigationCatalog.byName(Airfield::name, Airfield::id)).toList();
        for (String zoneId : candidate.landingZoneIds()) {
            if (!inDimension(view.zones.get(zoneId), candidate.dimension())) {
                throw new ReferenceConflict("The landing zone " + quoted(zoneId) + " does not exist in this dimension");
            }
            for (Airfield other : others) {
                if (other.landingZoneIds().contains(zoneId)) {
                    throw new ReferenceConflict("The landing zone " + quoted(zoneId) + " belongs to the airfield "
                            + quoted(other.name()));
                }
            }
        }
        Airfield previous = view.airfields.get(candidate.id());
        if (previous == null) return;
        if (!previous.dimension().equals(candidate.dimension())) {
            airfieldUser(view, candidate.id()).ifPresent(user -> {
                throw new ReferenceConflict(capitalized(user) + " uses this airfield");
            });
        }
        for (String removed : previous.landingZoneIds()) {
            if (candidate.landingZoneIds().contains(removed)) continue;
            for (SavedProcedure sid : procedures(view)) {
                if (sid.isSid() && sid.airfieldId().equals(candidate.id()) && sid.zoneId().equals(removed)) {
                    throw new ReferenceConflict(capitalized(describe(sid)) + " departs from the landing zone "
                            + quoted(removed));
                }
            }
            for (Route route : approaches(view)) {
                if (candidate.id().equals(route.airfieldId()) && removed.equals(route.landingZoneId())) {
                    throw new ReferenceConflict("The approach " + quoted(route.name()) + " lands on the landing zone "
                            + quoted(removed));
                }
            }
        }
    }

    /** No procedure or approach names the airfield. */
    static void checkAirfieldUnused(NavigationCatalog view, String airfieldId) {
        airfieldUser(view, airfieldId).ifPresent(user -> {
            throw new ReferenceConflict(capitalized(user) + " uses this airfield");
        });
    }

    /**
     * A landing zone that something names keeps its dimension, and a move must leave every SID that departs from it
     * buildable.
     */
    static void checkZoneChange(NavigationCatalog view, LandingZone candidate) {
        LandingZone previous = view.zones.get(candidate.id());
        if (previous == null) return;
        if (!previous.dimension().equals(candidate.dimension())) checkZoneUnused(view, candidate.id());
        if (previous.x() == candidate.x() && previous.z() == candidate.z()) return;
        Function<String, LandingZone> moved = id -> id.equals(candidate.id()) ? candidate : view.zones.get(id);
        for (SavedProcedure sid : procedures(view)) {
            if (!sid.isSid() || !sid.zoneId().equals(candidate.id())) continue;
            if (buildable(view, sid, view.fixes::get, view.zones::get) && !buildable(view, sid, view.fixes::get, moved)) {
                throw new ReferenceConflict("Moving this landing zone would break " + describe(sid));
            }
        }
    }

    /** No approach, airfield or SID names the landing zone. */
    static void checkZoneUnused(NavigationCatalog view, String zoneId) {
        if (view.approaches.values().stream().anyMatch(route -> zoneId.equals(route.landingZoneId()))) {
            throw new ReferenceConflict("An approach uses this landing zone");
        }
        view.airfields.values().stream().filter(airfield -> airfield.landingZoneIds().contains(zoneId))
                .min(NavigationCatalog.byName(Airfield::name, Airfield::id)).ifPresent(airfield -> {
                    throw new ReferenceConflict("The airfield " + quoted(airfield.name()) + " lists this landing zone");
                });
        for (SavedProcedure sid : procedures(view)) {
            if (sid.isSid() && sid.zoneId().equals(zoneId)) {
                throw new ReferenceConflict(capitalized(describe(sid)) + " departs from this landing zone");
            }
        }
    }

    /**
     * A waypoint that a procedure or approach uses stays a saved waypoint in its dimension, and a move must leave
     * every user buildable, arcs included. {@code after} is null when the write removes the waypoint or makes it
     * temporary or attached. A user that a damaged save already broke does not block the change.
     */
    static void checkFixChange(NavigationCatalog view, String fixId, Fix after) {
        Fix before = view.fixes.get(fixId);
        List<FixUser> users = view.users(fixId);
        if (before == null || users.isEmpty()) return;
        String first = describe(users.getFirst());
        if (after == null) throw new ReferenceConflict(capitalized(first) + " uses this waypoint");
        if (!after.dimension().equals(before.dimension())) {
            throw new ReferenceConflict(capitalized(first) + " uses this waypoint in its current dimension");
        }
        if (after.x() == before.x() && after.z() == before.z()) return;
        Function<String, Fix> moved = id -> id.equals(fixId) ? after : view.fixes.get(id);
        for (FixUser user : users) {
            if (buildable(view, user, view.fixes::get) && !buildable(view, user, moved)) {
                throw new ReferenceConflict("Moving this waypoint would break " + describe(user));
            }
        }
    }

    private static boolean buildable(NavigationCatalog view, FixUser user, Function<String, Fix> fixes) {
        if (ProcedureNavigation.APPROACH.equals(user.kind())) {
            try {
                view.place(view.approaches.get(user.id()), fixes);
                return true;
            } catch (IllegalArgumentException broken) {
                return false;
            }
        }
        return buildable(view, view.procedures.get(user.id()), fixes, view.zones::get);
    }

    private static boolean buildable(NavigationCatalog view, SavedProcedure procedure, Function<String, Fix> fixes,
            Function<String, LandingZone> zones) {
        try {
            view.resolve(procedure, fixes, zones);
            return true;
        } catch (IllegalArgumentException broken) {
            return false;
        }
    }

    private static Optional<String> airfieldUser(NavigationCatalog view, String airfieldId) {
        return Stream.concat(
                procedures(view).stream().filter(procedure -> procedure.airfieldId().equals(airfieldId))
                        .map(ReferenceRules::describe),
                approaches(view).stream().filter(route -> airfieldId.equals(route.airfieldId()))
                        .map(route -> "the approach " + quoted(route.name())))
                .findFirst();
    }

    private static Fix fixIn(NavigationCatalog view, String fixId, String dimension) {
        Fix fix = view.fixes.get(fixId);
        if (fix == null || !fix.dimension().equals(dimension)) {
            throw new ReferenceConflict("The waypoint " + quoted(fixId) + " does not exist in this dimension");
        }
        return fix;
    }

    private static Airfield airfieldIn(NavigationCatalog view, String airfieldId, String dimension) {
        Airfield airfield = view.airfields.get(airfieldId);
        if (airfield == null || !airfield.dimension().equals(dimension)) {
            throw new ReferenceConflict("The airfield does not exist in this dimension");
        }
        return airfield;
    }

    private static boolean inDimension(LandingZone zone, String dimension) {
        return zone != null && zone.dimension().equals(dimension);
    }

    private static List<SavedProcedure> procedures(NavigationCatalog view) {
        return view.procedures.values().stream().sorted(PROCEDURE_ORDER).toList();
    }

    private static List<Route> approaches(NavigationCatalog view) {
        return view.approaches.values().stream().sorted(NavigationCatalog.byName(Route::name, Route::id)).toList();
    }

    private static String describe(SavedProcedure procedure) {
        return describe(new FixUser(procedure.kind(), procedure.id(), procedure.name()));
    }

    private static String describe(FixUser user) {
        String kind = switch (user.kind()) {
            case ProcedureNavigation.SID -> "SID";
            case ProcedureNavigation.STAR -> "STAR";
            default -> "approach";
        };
        return "the " + kind + " " + quoted(user.name());
    }

    private static String quoted(String text) { return "\"" + text + "\""; }

    private static String capitalized(String text) { return Character.toUpperCase(text.charAt(0)) + text.substring(1); }
}
