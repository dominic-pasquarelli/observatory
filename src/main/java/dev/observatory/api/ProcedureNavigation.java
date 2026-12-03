package dev.observatory.api;

import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Gate;
import dev.observatory.api.ApproachNavigation.LandingZone;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.LegGeometry;
import dev.observatory.api.ApproachNavigation.PathPoint;
import dev.observatory.api.ApproachNavigation.ReferencePath;
import dev.observatory.api.ApproachNavigation.Route;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Loader-neutral definitions and calculations for airfields and their standard departures (SIDs) and arrivals (STARs).
 * Procedures are built from fixes: shared, named saved waypoints. Legs, arcs and densified paths follow
 * {@link ApproachNavigation}. Distances are in blocks, altitudes are block Y and speeds are in blocks per second.
 */
public final class ProcedureNavigation {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_AIRFIELDS = 64;
    public static final int MAX_PROCEDURES = 256;
    public static final int MAX_AIRFIELD_ZONES = 32;
    public static final int MAX_SID_POINTS = 31;
    public static final int MAX_STAR_POINTS = 32;
    /** Consecutive route points, counting a SID's landing zone as the first, are at least this far apart horizontally. */
    public static final double MIN_POINT_SEPARATION = 1;
    public static final double MAX_SPEED = 1_024;
    public static final String SID = "sid";
    public static final String STAR = "star";
    /** The {@link FixUser#kind()} of an approach that uses a fix. */
    public static final String APPROACH = "approach";
    private static final double LIMIT = ApproachNavigation.WORLD_COORDINATE_LIMIT;
    private static final Pattern IDENT = Pattern.compile("[A-Z0-9]{2,8}");

    private ProcedureNavigation() {}

    /**
     * The authored fields of an airfield. {@code ident} is an optional chart identifier of 2 to 8 characters from
     * {@code A}–{@code Z} and {@code 0}–{@code 9}. Up to 32 landing zones are listed once each.
     */
    public record AirfieldDefinition(String name, String ident, String dimension, List<String> landingZoneIds) {
        public AirfieldDefinition {
            name = ApproachNavigation.requireLabel(name, 48);
            if (ident != null && !IDENT.matcher(ident).matches()) {
                throw new IllegalArgumentException("An airfield ident has 2 to 8 characters from A-Z and 0-9");
            }
            dimension = ApproachNavigation.requireDimension(dimension);
            Objects.requireNonNull(landingZoneIds, "landingZoneIds");
            if (landingZoneIds.size() > MAX_AIRFIELD_ZONES) {
                throw new IllegalArgumentException("An airfield lists at most " + MAX_AIRFIELD_ZONES + " landing zones");
            }
            for (String zone : landingZoneIds) ApproachNavigation.requireItemId(zone);
            landingZoneIds = List.copyOf(landingZoneIds);
            if (new HashSet<>(landingZoneIds).size() != landingZoneIds.size()) {
                throw new IllegalArgumentException("An airfield lists each landing zone once");
            }
        }
    }

    /** One saved revision of an airfield. */
    public record Airfield(String id, String name, String ident, String dimension, List<String> landingZoneIds,
            long revision) {
        public Airfield {
            id = ApproachNavigation.requireItemId(id);
            ApproachNavigation.requireRevision(revision, "airfield");
            var valid = new AirfieldDefinition(name, ident, dimension, landingZoneIds);
            name = valid.name();
            landingZoneIds = valid.landingZoneIds();
        }

        public static Airfield of(String id, long revision, AirfieldDefinition airfield) {
            return new Airfield(id, airfield.name(), airfield.ident(), airfield.dimension(), airfield.landingZoneIds(),
                    revision);
        }

        public AirfieldDefinition definition() { return new AirfieldDefinition(name, ident, dimension, landingZoneIds); }
    }

    /**
     * One fix of a procedure, in flight order. {@code leg} is the incoming leg, with the {@link ApproachNavigation}
     * arc rules; a straight leg is stored as null. The altitude window is optional at either end: only a minimum
     * means at or above, only a maximum at or below, both between, and equal values at that altitude.
     * {@code maxSpeed} is an optional limit of 0 to 1,024 blocks per second, at or below.
     */
    public record ProcedurePoint(String fixId, Leg leg, Double minAltitude, Double maxAltitude, Double maxSpeed) {
        public ProcedurePoint {
            MapMarkers.requireIdentifier(fixId);
            if (leg != null && !leg.isArc()) leg = null;
            if (minAltitude != null) ApproachNavigation.requireRange(minAltitude, -LIMIT, LIMIT, "Minimum altitude");
            if (maxAltitude != null) {
                ApproachNavigation.requireRange(maxAltitude, minAltitude == null ? -LIMIT : minAltitude, LIMIT,
                        "Maximum altitude");
            }
            if (maxSpeed != null) ApproachNavigation.requireRange(maxSpeed, 0, MAX_SPEED, "Speed limit");
        }

        /** A fix reached by a straight leg, without constraints. */
        public ProcedurePoint(String fixId) { this(fixId, null, null, null, null); }

        /** The fix's Y moved into this point's altitude window. */
        public double nominalAltitude(double fixY) { return ProcedureNavigation.nominalAltitude(fixY, minAltitude, maxAltitude); }
    }

    /**
     * The authored fields of a SID or STAR. A SID names the landing zone it departs from and has 1 to 31 points. A
     * STAR has no zone and 2 to 32 points, and its first point has no incoming leg.
     */
    public record ProcedureDefinition(String name, String kind, String airfieldId, String dimension, String zoneId,
            List<ProcedurePoint> points) {
        public ProcedureDefinition {
            name = ApproachNavigation.requireLabel(name, 64);
            if (!SID.equals(kind) && !STAR.equals(kind)) throw new IllegalArgumentException("Procedure kind must be sid or star");
            ApproachNavigation.requireItemId(airfieldId);
            dimension = ApproachNavigation.requireDimension(dimension);
            Objects.requireNonNull(points, "points");
            for (ProcedurePoint point : points) {
                if (point == null) throw new IllegalArgumentException("A procedure point is missing");
            }
            points = List.copyOf(points);
            if (SID.equals(kind)) {
                if (zoneId == null) throw new IllegalArgumentException("A SID departs from a landing zone");
                ApproachNavigation.requireItemId(zoneId);
                if (points.isEmpty() || points.size() > MAX_SID_POINTS) {
                    throw new IllegalArgumentException("A SID needs 1 to " + MAX_SID_POINTS + " points");
                }
            } else {
                if (zoneId != null) throw new IllegalArgumentException("A STAR has no departure landing zone");
                if (points.size() < 2 || points.size() > MAX_STAR_POINTS) {
                    throw new IllegalArgumentException("A STAR needs 2 to " + MAX_STAR_POINTS + " points");
                }
                if (points.getFirst().leg() != null) throw new IllegalArgumentException("A STAR's first point has no incoming leg");
            }
        }

        public boolean isSid() { return SID.equals(kind); }
    }

    /** A saved waypoint used as a fix: a {@code manual} marker with absolute coordinates and no expiry. */
    public record Fix(String id, String name, String category, String dimension, double x, double y, double z) {
        public Fix {
            MapMarkers.requireIdentifier(id);
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(dimension, "dimension");
        }

        /** The fix a saved marker provides, or empty for a temporary, attached or publisher-owned marker. */
        public static Optional<Fix> of(MapMarkers.Stored marker) {
            if (!MapMarkers.MANUAL_SOURCE.equals(marker.source()) || marker.expiresAt() != null
                    || marker.airshipId() != null || marker.x() == null || marker.y() == null || marker.z() == null) {
                return Optional.empty();
            }
            return Optional.of(new Fix(marker.id(), marker.label(), marker.category(), marker.dimension(), marker.x(),
                    marker.y(), marker.z()));
        }

        /** The fix a marker write would leave behind, or empty when the result is not a saved waypoint. */
        public static Optional<Fix> of(String source, String id, MapMarkers.Draft marker) {
            if (!MapMarkers.MANUAL_SOURCE.equals(source) || marker.ttlSeconds() != null || marker.airshipId() != null) {
                return Optional.empty();
            }
            return Optional.of(new Fix(id, marker.label(), marker.category(), marker.dimension(), marker.x(), marker.y(),
                    marker.z()));
        }
    }

    /** A SID, STAR or approach that uses a fix. {@code kind} is {@code sid}, {@code star} or {@code approach}. */
    public record FixUser(String kind, String id, String name) {}

    /** A saved waypoint in one dimension and every procedure and approach that uses it. */
    public record FixUsage(String id, String name, String category, double x, double y, double z, List<FixUser> usedBy) {
        public FixUsage { usedBy = List.copyOf(usedBy); }
    }

    /** An approach that a STAR feeds. */
    public record Feed(String id, String name) {}

    /** A procedure point with its fix's name and position and its nominal altitude. */
    public record ResolvedPoint(String fixId, String name, double x, double y, double z, Leg leg, Double minAltitude,
            Double maxAltitude, Double maxSpeed, double nominalAltitude) {}

    /**
     * One revision of a procedure, resolved against the current fixes. {@code feeds} lists the approaches a STAR
     * feeds, possibly none, and is null for a SID.
     */
    public record Procedure(String id, String name, String kind, String airfieldId, String dimension, long revision,
            String zoneId, List<ResolvedPoint> points, List<Feed> feeds) {
        public Procedure {
            points = List.copyOf(points);
            feeds = feeds == null ? null : List.copyOf(feeds);
        }

        public boolean isSid() { return SID.equals(kind); }
    }

    /** A SID's departure landing zone. {@code y} is its touchdown surface. */
    public record DepartureZone(String id, String name, double x, double y, double z, double radius) {}

    /**
     * A point on a procedure's route. A SID's first route point is its landing zone's centre, with {@code zoneId} set
     * and {@code y} on the touchdown surface. The others are fixes with {@code fixId} set. {@code distance} is the
     * cumulative horizontal distance along the route.
     */
    public record RoutePoint(String zoneId, String fixId, String name, double x, double y, double z, Leg leg,
            Double minAltitude, Double maxAltitude, Double maxSpeed, double nominalAltitude, double distance) {}

    /**
     * A procedure's route points, leg parameters and densified reference path. Leg {@code gate} values and path
     * {@code leg} values index {@code points}. Leg ends and path points carry nominal altitudes.
     */
    public record ProcedureGeometry(int schemaVersion, String procedureId, String kind, long revision, String dimension,
            String airfieldId, DepartureZone zone, List<Feed> feeds, List<RoutePoint> points, double requestedSpacing,
            double spacing, double length, List<LegGeometry> legs, List<PathPoint> path) {
        public ProcedureGeometry {
            feeds = feeds == null ? null : List.copyOf(feeds);
            points = List.copyOf(points);
            legs = List.copyOf(legs);
            path = List.copyOf(path);
        }
    }

    /** A fix's Y moved into an optional altitude window. */
    public static double nominalAltitude(double y, Double minAltitude, Double maxAltitude) {
        double altitude = y;
        if (minAltitude != null && altitude < minAltitude) altitude = minAltitude;
        if (maxAltitude != null && altitude > maxAltitude) altitude = maxAltitude;
        return altitude;
    }

    /**
     * Resolves a procedure against fixes and, for a SID, its departure zone, and checks that it can be built. Every
     * fix must exist in the procedure's dimension. Consecutive route points must be at least 1 block apart
     * horizontally, and each arc must meet the {@link ApproachNavigation#leg} rules at the fixes' positions.
     * {@code feeds} are the approaches a STAR feeds; a SID ignores them.
     */
    public static Procedure resolve(String id, long revision, ProcedureDefinition procedure,
            Function<String, Optional<Fix>> fixes, LandingZone zone, List<Feed> feeds) {
        ApproachNavigation.requireItemId(id);
        ApproachNavigation.requireRevision(revision, "procedure");
        Objects.requireNonNull(procedure, "procedure");
        Objects.requireNonNull(fixes, "fixes");
        var points = new ArrayList<ResolvedPoint>(procedure.points().size());
        for (ProcedurePoint point : procedure.points()) {
            Fix fix = fix(fixes, point.fixId(), procedure.dimension());
            points.add(new ResolvedPoint(point.fixId(), fix.name(), fix.x(), fix.y(), fix.z(), point.leg(),
                    point.minAltitude(), point.maxAltitude(), point.maxSpeed(), point.nominalAltitude(fix.y())));
        }
        var resolved = new Procedure(id, procedure.name(), procedure.kind(), procedure.airfieldId(),
                procedure.dimension(), revision, procedure.zoneId(), points,
                procedure.isSid() ? null : feeds == null ? List.of() : feeds);
        legs(resolved, zone);
        return resolved;
    }

    /**
     * The legs of a resolved procedure. Leg {@code gate} values index the route points: for a SID, point 0 is its
     * zone's centre and point {@code i} is fix {@code i - 1}; for a STAR, point {@code i} is fix {@code i}. Leg ends
     * carry nominal altitudes. A SID needs the zone it names.
     */
    public static List<LegGeometry> legs(Procedure procedure, LandingZone zone) {
        Objects.requireNonNull(procedure, "procedure");
        var positions = new ArrayList<Vector>(procedure.points().size() + 1);
        var incoming = new ArrayList<Leg>(procedure.points().size() + 1);
        if (procedure.isSid()) {
            requireDepartureZone(procedure, zone);
            positions.add(new Vector(zone.x(), zone.y(), zone.z()));
            incoming.add(null);
        }
        for (ResolvedPoint point : procedure.points()) {
            positions.add(new Vector(point.x(), point.nominalAltitude(), point.z()));
            incoming.add(point.leg());
        }
        if (positions.size() < 2) throw new IllegalArgumentException("A procedure route needs at least two points");
        if (incoming.getFirst() != null) throw new IllegalArgumentException("The first route point has no incoming leg");
        var legs = new ArrayList<LegGeometry>(positions.size() - 1);
        for (int index = 1; index < positions.size(); index++) {
            Vector from = positions.get(index - 1);
            Vector to = positions.get(index);
            if (!(Math.hypot(to.x() - from.x(), to.z() - from.z()) >= MIN_POINT_SEPARATION)) {
                throw new IllegalArgumentException("Consecutive procedure points must be at least "
                        + MIN_POINT_SEPARATION + " block apart horizontally");
            }
            legs.add(ApproachNavigation.leg(index, from, to, incoming.get(index)));
        }
        return List.copyOf(legs);
    }

    /**
     * A resolved procedure's route points, legs and densified reference path, with the spacing rules of
     * {@link ApproachNavigation#geometry}. Altitude follows the nominal altitudes linearly with distance.
     */
    public static ProcedureGeometry geometry(Procedure procedure, LandingZone zone, double spacing) {
        List<LegGeometry> legs = legs(procedure, zone);
        ReferencePath path = ApproachNavigation.referencePath(legs, spacing);
        var points = new ArrayList<RoutePoint>(legs.size() + 1);
        DepartureZone departure = null;
        if (procedure.isSid()) {
            departure = new DepartureZone(zone.id(), zone.name(), zone.x(), zone.y(), zone.z(), zone.radius());
            points.add(new RoutePoint(zone.id(), null, zone.name(), zone.x(), zone.y(), zone.z(), null, null, null, null,
                    zone.y(), 0));
        }
        double distance = 0;
        for (ResolvedPoint point : procedure.points()) {
            if (!points.isEmpty()) distance += legs.get(points.size() - 1).length();
            points.add(new RoutePoint(null, point.fixId(), point.name(), point.x(), point.y(), point.z(), point.leg(),
                    point.minAltitude(), point.maxAltitude(), point.maxSpeed(), point.nominalAltitude(), distance));
        }
        return new ProcedureGeometry(SCHEMA_VERSION, procedure.id(), procedure.kind(), procedure.revision(),
                procedure.dimension(), procedure.airfieldId(), departure, procedure.feeds(), points, spacing,
                path.spacing(), path.length(), legs, path.path());
    }

    /**
     * The approaches a STAR feeds, in the given order: those that name the STAR's airfield and whose first gate uses
     * the STAR's last fix. A SID feeds nothing and returns null.
     */
    public static List<Feed> feeds(ProcedureDefinition procedure, List<Route> approaches) {
        Objects.requireNonNull(procedure, "procedure");
        if (procedure.isSid()) return null;
        String last = procedure.points().getLast().fixId();
        return approaches.stream()
                .filter(route -> procedure.airfieldId().equals(route.airfieldId())
                        && procedure.dimension().equals(route.dimension())
                        && last.equals(route.gates().getFirst().fixId()))
                .map(route -> new Feed(route.id(), route.name())).toList();
    }

    /**
     * An approach with each fix gate moved to its fix's position. Every fix must exist in the approach's dimension,
     * and the moved gates must still form a valid route.
     */
    public static Route placeGates(Route route, Function<String, Optional<Fix>> fixes) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(fixes, "fixes");
        if (route.gates().stream().allMatch(gate -> gate.fixId() == null)) return route;
        var gates = new ArrayList<Gate>(route.gates().size());
        for (Gate gate : route.gates()) {
            if (gate.fixId() == null) {
                gates.add(gate);
            } else {
                Fix fix = fix(fixes, gate.fixId(), route.dimension());
                gates.add(gate.at(fix.x(), fix.z()));
            }
        }
        return route.withGates(gates);
    }

    private static Fix fix(Function<String, Optional<Fix>> fixes, String id, String dimension) {
        return fixes.apply(id).filter(fix -> fix.dimension().equals(dimension))
                .orElseThrow(() -> new IllegalArgumentException("Waypoint " + id + " is not a fix in this dimension"));
    }

    private static void requireDepartureZone(Procedure procedure, LandingZone zone) {
        if (zone == null || !zone.id().equals(procedure.zoneId()) || !zone.dimension().equals(procedure.dimension())) {
            throw new IllegalArgumentException("A SID needs the landing zone it departs from");
        }
    }
}
