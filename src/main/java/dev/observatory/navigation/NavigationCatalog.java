package dev.observatory.navigation;

import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.api.ProcedureNavigation.Airfield;
import dev.observatory.api.ProcedureNavigation.Fix;
import dev.observatory.api.ProcedureNavigation.FixUsage;
import dev.observatory.api.ProcedureNavigation.FixUser;
import dev.observatory.api.ProcedureNavigation.Procedure;
import dev.observatory.api.ProcedureNavigation.ProcedureGeometry;
import dev.observatory.navigation.ProcedureJson.SavedProcedure;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * One immutable view of the records that reference each other: approaches, landing zones, airfields, procedures and
 * fixes. The library captures a new view after each write that can change a reference, so a reader resolves fixes
 * and zones against one consistent state without waiting for a write. Resolution happens once per view.
 */
final class NavigationCatalog {
    private static final Comparator<FixUser> USER_ORDER = Comparator.comparingInt((FixUser user) -> kindOrder(user.kind()))
            .thenComparing(FixUser::name, String.CASE_INSENSITIVE_ORDER).thenComparing(FixUser::id);

    final Map<String, Route> approaches;
    final Map<String, LandingZone> zones;
    final Map<String, Airfield> airfields;
    final Map<String, SavedProcedure> procedures;
    final Map<String, Fix> fixes;
    private final List<Route> sortedApproaches;
    private final Map<String, Route> resolvedApproaches;
    private final List<Procedure> resolvedProcedures;
    private final Map<String, Procedure> resolvedById;
    private final Map<String, List<FixUser>> users;

    NavigationCatalog(Map<String, Route> approaches, Map<String, LandingZone> zones, Map<String, Airfield> airfields,
            Map<String, SavedProcedure> procedures, Map<String, Fix> fixes) {
        this.approaches = Map.copyOf(approaches);
        this.zones = Map.copyOf(zones);
        this.airfields = Map.copyOf(airfields);
        this.procedures = Map.copyOf(procedures);
        this.fixes = Map.copyOf(fixes);

        sortedApproaches = this.approaches.values().stream().sorted(byName(Route::name, Route::id)).toList();
        var placed = new LinkedHashMap<String, Route>();
        for (Route route : sortedApproaches) placed.put(route.id(), placeOrKeep(route));
        resolvedApproaches = placed;

        var resolved = new ArrayList<Procedure>();
        for (SavedProcedure procedure : this.procedures.values()) {
            try {
                resolved.add(resolve(procedure, this.fixes::get, this.zones::get));
            } catch (IllegalArgumentException unresolved) {
                // Only a damaged or hand-edited save reaches this. Reads report the procedure as unresolved.
            }
        }
        resolved.sort(byName(Procedure::name, Procedure::id));
        resolvedProcedures = List.copyOf(resolved);
        var byId = new HashMap<String, Procedure>();
        for (Procedure procedure : resolvedProcedures) byId.put(procedure.id(), procedure);
        resolvedById = Map.copyOf(byId);

        var used = new HashMap<String, List<FixUser>>();
        for (SavedProcedure procedure : this.procedures.values()) {
            var user = new FixUser(procedure.kind(), procedure.id(), procedure.name());
            procedure.points().stream().map(point -> point.fixId()).distinct()
                    .forEach(fix -> used.computeIfAbsent(fix, ignored -> new ArrayList<>()).add(user));
        }
        for (Route route : this.approaches.values()) {
            var user = new FixUser(ProcedureNavigation.APPROACH, route.id(), route.name());
            route.gates().stream().map(gate -> gate.fixId()).filter(fix -> fix != null).distinct()
                    .forEach(fix -> used.computeIfAbsent(fix, ignored -> new ArrayList<>()).add(user));
        }
        var ordered = new HashMap<String, List<FixUser>>();
        used.forEach((fix, list) -> ordered.put(fix, list.stream().sorted(USER_ORDER).toList()));
        users = Map.copyOf(ordered);
    }

    static NavigationCatalog empty() { return new NavigationCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of()); }

    /** Saved approaches ordered by name, with fix gates at their fixes' positions. */
    List<Route> approaches(Predicate<Route> filter) {
        return resolvedApproaches.values().stream().filter(filter).toList();
    }

    Optional<Route> approach(String id) { return Optional.ofNullable(resolvedApproaches.get(id)); }

    /** Resolvable procedures ordered by name. A procedure that names a missing fix or zone is left out. */
    List<Procedure> procedures(Predicate<Procedure> filter) { return resolvedProcedures.stream().filter(filter).toList(); }

    /** A resolved procedure. One that names a missing fix or zone throws {@link NavigationLibrary.Unresolved}. */
    Optional<Procedure> procedure(String id) {
        Procedure resolved = resolvedById.get(id);
        if (resolved != null) return Optional.of(resolved);
        SavedProcedure saved = procedures.get(id);
        if (saved != null) throw new NavigationLibrary.Unresolved(saved.id(), saved.revision());
        return Optional.empty();
    }

    Optional<ProcedureGeometry> geometry(String id, double spacing) {
        return procedure(id).map(procedure -> ProcedureNavigation.geometry(procedure,
                procedure.isSid() ? zones.get(procedure.zoneId()) : null, spacing));
    }

    /** The procedures and approaches that name a fix: SIDs, then STARs, then approaches, each by name. */
    List<FixUser> users(String fixId) { return users.getOrDefault(fixId, List.of()); }

    /** The dimension's saved waypoints by name, each with its users. */
    List<FixUsage> fixUsage(String dimension) {
        return fixes.values().stream().filter(fix -> fix.dimension().equals(dimension))
                .sorted(byName(Fix::name, Fix::id))
                .map(fix -> new FixUsage(fix.id(), fix.name(), fix.category(), fix.x(), fix.y(), fix.z(), users(fix.id())))
                .toList();
    }

    /**
     * Resolves a saved procedure against fix and zone lookups, which a write check may override. Throws
     * {@link IllegalArgumentException} when a reference is missing or the route cannot be built.
     */
    Procedure resolve(SavedProcedure procedure, Function<String, Fix> fixLookup,
            Function<String, LandingZone> zoneLookup) {
        var definition = procedure.definition();
        LandingZone zone = procedure.isSid() ? zoneLookup.apply(procedure.zoneId()) : null;
        return ProcedureNavigation.resolve(procedure.id(), procedure.revision(), definition,
                fix -> Optional.ofNullable(fixLookup.apply(fix)), zone,
                ProcedureNavigation.feeds(definition, sortedApproaches));
    }

    /** An approach with its fix gates placed by a fix lookup. Throws when a fix is missing or the route breaks. */
    Route place(Route route, Function<String, Fix> fixLookup) {
        return ProcedureNavigation.placeGates(route, fix -> Optional.ofNullable(fixLookup.apply(fix)));
    }

    /**
     * Places fix gates for reading. A gate whose fix a damaged save lost keeps the position it was saved with, and
     * a route that would not build keeps every saved position, so a read never fails.
     */
    private Route placeOrKeep(Route route) {
        if (route.gates().stream().allMatch(gate -> gate.fixId() == null)) return route;
        var gates = new ArrayList<Gate>(route.gates().size());
        for (Gate gate : route.gates()) {
            Fix fix = gate.fixId() == null ? null : fixes.get(gate.fixId());
            gates.add(fix != null && fix.dimension().equals(route.dimension()) ? gate.at(fix.x(), fix.z()) : gate);
        }
        try {
            return route.withGates(gates);
        } catch (IllegalArgumentException broken) {
            return route;
        }
    }

    private static int kindOrder(String kind) {
        return switch (kind) {
            case ProcedureNavigation.SID -> 0;
            case ProcedureNavigation.STAR -> 1;
            default -> 2;
        };
    }

    static <T> Comparator<T> byName(Function<T, String> name, Function<T, String> id) {
        return Comparator.comparing(name, String.CASE_INSENSITIVE_ORDER).thenComparing(id);
    }
}
