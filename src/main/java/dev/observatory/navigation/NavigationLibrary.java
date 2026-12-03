package dev.observatory.navigation;

import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Obstruction;
import dev.observatory.api.ApproachNavigation.ObstructionDefinition;
import dev.observatory.api.ApproachNavigation.Route;
import dev.observatory.api.ProcedureNavigation;
import dev.observatory.api.ProcedureNavigation.Airfield;
import dev.observatory.api.ProcedureNavigation.AirfieldDefinition;
import dev.observatory.api.ProcedureNavigation.Fix;
import dev.observatory.api.ProcedureNavigation.FixUsage;
import dev.observatory.api.ProcedureNavigation.Procedure;
import dev.observatory.api.ProcedureNavigation.ProcedureDefinition;
import dev.observatory.api.ProcedureNavigation.ProcedureGeometry;
import dev.observatory.navigation.ProcedureJson.SavedProcedure;
import dev.observatory.navigation.RevisionedStore.Legacy;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A save's approaches, landing zones, obstructions, airfields and procedures. Each kind is its own revisioned
 * document. Every write that can change a reference, including a change to a waypoint used as a fix, holds one lock
 * and checks {@link ReferenceRules}, so a reference cannot dangle and a fix cannot move a route out of shape.
 *
 * <p>Lock order: this library's reference lock, then the marker store, then a revisioned store. None of the inner
 * locks calls out. Reads never take a lock: they use the {@link NavigationCatalog} captured after the last write.
 */
public final class NavigationLibrary implements AutoCloseable {
    public static final int MAX_APPROACHES = 128;
    private static final int MAX_APPROACH_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_AREA_FILE_BYTES = 1024 * 1024;
    private static final int MAX_PROCEDURE_FILE_BYTES = 4 * 1024 * 1024;
    static final RevisionedStore.Format<Route> APPROACHES = new RevisionedStore.Format<>("approach",
            "approaches-v3.json", "approaches", 3, MAX_APPROACHES, MAX_APPROACH_FILE_BYTES, Route::id, Route::revision,
            NavigationJson::decodeRoute, NavigationCatalog.byName(Route::name, Route::id),
            List.of(new Legacy("approaches-v2.json", 2), new Legacy("approaches-v1.json", 1)));
    static final RevisionedStore.Format<LandingZone> ZONES = new RevisionedStore.Format<>("landing zone",
            "zones-v1.json", "zones", 1, ApproachNavigation.MAX_LANDING_ZONES, MAX_AREA_FILE_BYTES, LandingZone::id,
            LandingZone::revision, NavigationJson::decodeZone,
            NavigationCatalog.byName(LandingZone::name, LandingZone::id), List.of());
    static final RevisionedStore.Format<Obstruction> OBSTRUCTIONS = new RevisionedStore.Format<>("obstruction",
            "obstructions-v1.json", "obstructions", 1, ApproachNavigation.MAX_OBSTRUCTIONS, MAX_AREA_FILE_BYTES,
            Obstruction::id, Obstruction::revision, NavigationJson::decodeObstruction,
            NavigationCatalog.byName(Obstruction::name, Obstruction::id), List.of());
    static final RevisionedStore.Format<Airfield> AIRFIELDS = new RevisionedStore.Format<>("airfield",
            "airfields-v1.json", "airfields", 1, ProcedureNavigation.MAX_AIRFIELDS, MAX_AREA_FILE_BYTES, Airfield::id,
            Airfield::revision, ProcedureJson::decodeAirfield, NavigationCatalog.byName(Airfield::name, Airfield::id),
            List.of());
    static final RevisionedStore.Format<SavedProcedure> PROCEDURES = new RevisionedStore.Format<>("procedure",
            "procedures-v1.json", "procedures", 1, ProcedureNavigation.MAX_PROCEDURES, MAX_PROCEDURE_FILE_BYTES,
            SavedProcedure::id, SavedProcedure::revision, ProcedureJson::decodeProcedure,
            NavigationCatalog.byName(SavedProcedure::name, SavedProcedure::id), List.of());

    private final Object references = new Object();
    private final FixSource fixes;
    private final RevisionedStore<Route> approaches;
    private final RevisionedStore<LandingZone> zones;
    private final RevisionedStore<Obstruction> obstructions;
    private final RevisionedStore<Airfield> airfields;
    private final RevisionedStore<SavedProcedure> procedures;
    private volatile NavigationCatalog catalog = NavigationCatalog.empty();

    /** A library whose save has no waypoints to use as fixes. */
    public NavigationLibrary(Path worldDirectory) { this(worldDirectory, FixSource.NONE); }

    /** {@code fixes} must change only through {@link #changeFix}, so the library can check each change. */
    public NavigationLibrary(Path worldDirectory, FixSource fixes) {
        this.fixes = Objects.requireNonNull(fixes, "fixes");
        approaches = new RevisionedStore<>(worldDirectory, APPROACHES);
        zones = new RevisionedStore<>(worldDirectory, ZONES);
        obstructions = new RevisionedStore<>(worldDirectory, OBSTRUCTIONS);
        airfields = new RevisionedStore<>(worldDirectory, AIRFIELDS);
        procedures = new RevisionedStore<>(worldDirectory, PROCEDURES);
        synchronized (references) {
            refresh();
        }
    }

    /** Approaches in one dimension, or in every dimension when null, ordered by name. Fix gates are at their fixes. */
    public List<Route> approaches(String dimension) { return catalog.approaches(inDimension(dimension, Route::dimension)); }

    public Optional<Route> approach(String id) { return catalog.approach(ApproachNavigation.requireId(id)); }

    /** Stores an approach without an airfield. */
    public Route putApproach(String id, String name, String dimension, List<Gate> gates, String landingZoneId,
            Long expectedRevision) throws IOException {
        return putApproach(id, name, dimension, gates, landingZoneId, null, expectedRevision);
    }

    /**
     * Stores an approach. Its landing zone and airfield must exist in the same dimension, and the airfield must list
     * the zone. Each fix gate takes the X and Z of a waypoint in the same dimension. Pass zero to require a new ID,
     * the current revision to edit, or null to allow either.
     */
    public Route putApproach(String id, String name, String dimension, List<Gate> gates, String landingZoneId,
            String airfieldId, Long expectedRevision) throws IOException {
        ApproachNavigation.requireId(id);
        ApproachNavigation.requireDimension(dimension);
        Objects.requireNonNull(gates, "gates");
        synchronized (references) {
            var view = catalog;
            List<Gate> placed = ReferenceRules.placeGates(view, dimension, gates);
            try {
                return approaches.put(id, revision -> new Route(id, name, dimension, revision, placed, landingZoneId,
                        airfieldId), expectedRevision, route -> ReferenceRules.checkApproach(view, route));
            } finally {
                refresh();
            }
        }
    }

    public boolean deleteApproach(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireId(id);
        synchronized (references) {
            try {
                return approaches.delete(id, expectedRevision, null);
            } finally {
                refresh();
            }
        }
    }

    public List<LandingZone> zones(String dimension) { return zones.list(inDimension(dimension, LandingZone::dimension)); }

    public Optional<LandingZone> zone(String id) { return zones.get(ApproachNavigation.requireItemId(id)); }

    /**
     * Stores a landing zone. A zone that an approach, airfield or SID names cannot move to another dimension, and a
     * move must leave every SID that departs from it buildable.
     */
    public LandingZone putZone(String id, LandingZoneDefinition zone, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        Objects.requireNonNull(zone, "zone");
        synchronized (references) {
            var view = catalog;
            try {
                return zones.put(id, revision -> LandingZone.of(id, revision, zone), expectedRevision,
                        candidate -> ReferenceRules.checkZoneChange(view, candidate));
            } finally {
                refresh();
            }
        }
    }

    /** Removes a landing zone that no approach, airfield or SID names. */
    public boolean deleteZone(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        synchronized (references) {
            var view = catalog;
            try {
                return zones.delete(id, expectedRevision, zone -> ReferenceRules.checkZoneUnused(view, id));
            } finally {
                refresh();
            }
        }
    }

    public List<Obstruction> obstructions(String dimension) {
        return obstructions.list(inDimension(dimension, Obstruction::dimension));
    }

    public Optional<Obstruction> obstruction(String id) { return obstructions.get(ApproachNavigation.requireItemId(id)); }

    public Obstruction putObstruction(String id, ObstructionDefinition obstruction, Long expectedRevision)
            throws IOException {
        ApproachNavigation.requireItemId(id);
        Objects.requireNonNull(obstruction, "obstruction");
        return obstructions.put(id, revision -> Obstruction.of(id, revision, obstruction), expectedRevision, null);
    }

    public boolean deleteObstruction(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        return obstructions.delete(id, expectedRevision, null);
    }

    public List<Airfield> airfields(String dimension) { return airfields.list(inDimension(dimension, Airfield::dimension)); }

    public Optional<Airfield> airfield(String id) { return airfields.get(ApproachNavigation.requireItemId(id)); }

    /**
     * Stores an airfield. Its landing zones must exist in its dimension and belong to no other airfield. An airfield
     * that a procedure or approach names keeps its dimension and the zones they use.
     */
    public Airfield putAirfield(String id, AirfieldDefinition airfield, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        Objects.requireNonNull(airfield, "airfield");
        synchronized (references) {
            var view = catalog;
            try {
                return airfields.put(id, revision -> Airfield.of(id, revision, airfield), expectedRevision,
                        candidate -> ReferenceRules.checkAirfield(view, candidate));
            } finally {
                refresh();
            }
        }
    }

    /** Removes an airfield that no procedure or approach names. */
    public boolean deleteAirfield(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        synchronized (references) {
            var view = catalog;
            try {
                return airfields.delete(id, expectedRevision, airfield -> ReferenceRules.checkAirfieldUnused(view, id));
            } finally {
                refresh();
            }
        }
    }

    /**
     * Resolved procedures in one dimension, optionally for one airfield and kind, ordered by name. A procedure that a
     * damaged save left without a fix or zone is left out.
     */
    public List<Procedure> procedures(String dimension, String airfieldId, String kind) {
        ApproachNavigation.requireDimension(dimension);
        if (airfieldId != null) ApproachNavigation.requireItemId(airfieldId);
        if (kind != null && !ProcedureNavigation.SID.equals(kind) && !ProcedureNavigation.STAR.equals(kind)) {
            throw new IllegalArgumentException("Procedure kind must be sid or star");
        }
        return catalog.procedures(procedure -> procedure.dimension().equals(dimension)
                && (airfieldId == null || procedure.airfieldId().equals(airfieldId))
                && (kind == null || procedure.kind().equals(kind)));
    }

    /** A resolved procedure. One that a damaged save left without a fix or zone throws {@link Unresolved}. */
    public Optional<Procedure> procedure(String id) { return catalog.procedure(ApproachNavigation.requireItemId(id)); }

    /** A resolved procedure's route points, legs and densified path. */
    public Optional<ProcedureGeometry> procedureGeometry(String id, double spacing) {
        return catalog.geometry(ApproachNavigation.requireItemId(id), spacing);
    }

    /**
     * Stores a SID or STAR and returns it resolved. Its airfield, a SID's landing zone and every fix must exist in its
     * dimension, a SID must depart from one of its airfield's zones, and the route must build.
     */
    public Procedure putProcedure(String id, ProcedureDefinition procedure, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        Objects.requireNonNull(procedure, "procedure");
        synchronized (references) {
            var view = catalog;
            try {
                procedures.put(id, revision -> SavedProcedure.of(id, revision, procedure), expectedRevision,
                        candidate -> ReferenceRules.checkProcedure(view, candidate));
            } finally {
                refresh();
            }
            return catalog.procedure(id).orElseThrow();
        }
    }

    public boolean deleteProcedure(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        synchronized (references) {
            try {
                return procedures.delete(id, expectedRevision, null);
            } finally {
                refresh();
            }
        }
    }

    /** The dimension's saved waypoints by name, each with the SIDs, STARs and approaches that use it. */
    public List<FixUsage> fixes(String dimension) {
        return catalog.fixUsage(ApproachNavigation.requireDimension(dimension));
    }

    /**
     * Changes or removes a waypoint that may be a fix. {@code after} is the fix the write leaves, or null when it
     * removes the waypoint or makes it temporary or attached. The write runs only when {@link ReferenceRules} allow
     * the change, under the reference lock.
     */
    public <T> T changeFix(String id, Fix after, IOSupplier<T> write) throws IOException {
        Objects.requireNonNull(write, "write");
        synchronized (references) {
            ReferenceRules.checkFixChange(catalog, id, after);
            try {
                return write.get();
            } finally {
                refresh();
            }
        }
    }

    @Override
    public void close() {
        try {
            approaches.close();
        } finally {
            try {
                zones.close();
            } finally {
                try {
                    obstructions.close();
                } finally {
                    try {
                        airfields.close();
                    } finally {
                        procedures.close();
                    }
                }
            }
        }
    }

    /** Captures the stores' current state. Callers hold the reference lock. */
    private void refresh() {
        catalog = new NavigationCatalog(approaches.entries(), zones.entries(), airfields.entries(),
                procedures.entries(), fixes.fixes());
    }

    private static <T> Predicate<T> inDimension(String dimension, Function<T, String> of) {
        if (dimension == null) return ignored -> true;
        ApproachNavigation.requireDimension(dimension);
        return value -> dimension.equals(of.apply(value));
    }

    /** A write that may fail with an I/O error. */
    @FunctionalInterface
    public interface IOSupplier<T> {
        T get() throws IOException;
    }

    /** A write would leave a reference dangling or a route that uses a fix or zone unbuildable. */
    public static final class ReferenceConflict extends IllegalStateException {
        ReferenceConflict(String message) { super(message); }
    }

    /** A saved procedure names a fix or landing zone that a damaged or hand-edited save no longer has. */
    public static final class Unresolved extends IllegalStateException {
        private final String id;
        private final long revision;

        Unresolved(String id, long revision) {
            super("The procedure names a waypoint or landing zone that is missing");
            this.id = id;
            this.revision = revision;
        }

        public String id() { return id; }

        /** The saved revision, so the procedure can still be replaced or deleted. */
        public long revision() { return revision; }
    }
}
