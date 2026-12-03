package dev.observatory.navigation;

import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.LandingZoneDefinition;
import dev.observatory.api.ApproachNavigation.Obstruction;
import dev.observatory.api.ApproachNavigation.ObstructionDefinition;
import dev.observatory.api.ApproachNavigation.Route;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * A save's approaches, landing zones and obstructions. Each kind is its own revisioned document. Writes that touch a
 * reference between an approach and a landing zone hold one lock, so a zone cannot disappear while an approach that
 * names it is saved.
 */
public final class NavigationLibrary implements AutoCloseable {
    public static final int MAX_APPROACHES = 128;
    private static final int MAX_APPROACH_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_AREA_FILE_BYTES = 1024 * 1024;
    static final RevisionedStore.Format<Route> APPROACHES = new RevisionedStore.Format<>("approach",
            "approaches-v2.json", "approaches", 2, MAX_APPROACHES, MAX_APPROACH_FILE_BYTES, Route::id, Route::revision,
            NavigationJson::decodeRoute, byName(Route::name, Route::id),
            new RevisionedStore.Legacy("approaches-v1.json", 1));
    static final RevisionedStore.Format<LandingZone> ZONES = new RevisionedStore.Format<>("landing zone",
            "zones-v1.json", "zones", 1, ApproachNavigation.MAX_LANDING_ZONES, MAX_AREA_FILE_BYTES, LandingZone::id,
            LandingZone::revision, NavigationJson::decodeZone, byName(LandingZone::name, LandingZone::id), null);
    static final RevisionedStore.Format<Obstruction> OBSTRUCTIONS = new RevisionedStore.Format<>("obstruction",
            "obstructions-v1.json", "obstructions", 1, ApproachNavigation.MAX_OBSTRUCTIONS, MAX_AREA_FILE_BYTES,
            Obstruction::id, Obstruction::revision, NavigationJson::decodeObstruction,
            byName(Obstruction::name, Obstruction::id), null);

    private final Object references = new Object();
    private final RevisionedStore<Route> approaches;
    private final RevisionedStore<LandingZone> zones;
    private final RevisionedStore<Obstruction> obstructions;

    public NavigationLibrary(Path worldDirectory) {
        approaches = new RevisionedStore<>(worldDirectory, APPROACHES);
        zones = new RevisionedStore<>(worldDirectory, ZONES);
        obstructions = new RevisionedStore<>(worldDirectory, OBSTRUCTIONS);
    }

    /** Approaches in one dimension, or in every dimension when null, ordered by name. */
    public List<Route> approaches(String dimension) { return approaches.list(inDimension(dimension, Route::dimension)); }

    public Optional<Route> approach(String id) { return approaches.get(ApproachNavigation.requireId(id)); }

    /**
     * Stores an approach. A landing zone it names must exist in the same dimension. Pass zero to require a new ID, the
     * current revision to edit, or null to allow either.
     */
    public Route putApproach(String id, String name, String dimension, List<Gate> gates, String landingZoneId,
            Long expectedRevision) throws IOException {
        ApproachNavigation.requireId(id);
        synchronized (references) {
            return approaches.put(id, revision -> new Route(id, name, dimension, revision, gates, landingZoneId),
                    expectedRevision, route -> {
                        if (route.landingZoneId() != null && zones.get(route.landingZoneId())
                                .filter(zone -> zone.dimension().equals(route.dimension())).isEmpty()) {
                            throw new ReferenceConflict("The landing zone does not exist in this dimension");
                        }
                    });
        }
    }

    public boolean deleteApproach(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireId(id);
        synchronized (references) {
            return approaches.delete(id, expectedRevision, null);
        }
    }

    public List<LandingZone> zones(String dimension) { return zones.list(inDimension(dimension, LandingZone::dimension)); }

    public Optional<LandingZone> zone(String id) { return zones.get(ApproachNavigation.requireItemId(id)); }

    /** Stores a landing zone. A zone that an approach names cannot move to another dimension. */
    public LandingZone putZone(String id, LandingZoneDefinition zone, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        Objects.requireNonNull(zone, "zone");
        synchronized (references) {
            return zones.put(id, revision -> LandingZone.of(id, revision, zone), expectedRevision, candidate -> {
                if (zones.get(id).filter(previous -> !previous.dimension().equals(candidate.dimension())).isPresent()
                        && referenced(id)) {
                    throw new ReferenceConflict("An approach uses this landing zone");
                }
            });
        }
    }

    /** Removes a landing zone that no approach names. */
    public boolean deleteZone(String id, Long expectedRevision) throws IOException {
        ApproachNavigation.requireItemId(id);
        synchronized (references) {
            return zones.delete(id, expectedRevision, zone -> {
                if (referenced(id)) throw new ReferenceConflict("An approach uses this landing zone");
            });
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

    @Override
    public void close() {
        try {
            approaches.close();
        } finally {
            try {
                zones.close();
            } finally {
                obstructions.close();
            }
        }
    }

    private boolean referenced(String zoneId) {
        return !approaches.list(route -> zoneId.equals(route.landingZoneId())).isEmpty();
    }

    private static <T> java.util.function.Predicate<T> inDimension(String dimension, Function<T, String> of) {
        if (dimension == null) return ignored -> true;
        ApproachNavigation.requireDimension(dimension);
        return value -> dimension.equals(of.apply(value));
    }

    private static <T> Comparator<T> byName(Function<T, String> name, Function<T, String> id) {
        return Comparator.comparing(name, String.CASE_INSENSITIVE_ORDER).thenComparing(id);
    }

    /** A write would leave an approach naming a landing zone that is missing or in another dimension. */
    public static final class ReferenceConflict extends IllegalStateException {
        ReferenceConflict(String message) { super(message); }
    }
}
