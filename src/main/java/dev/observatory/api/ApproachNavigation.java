package dev.observatory.api;

import dev.observatory.api.AirshipTelemetry.Orientation;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.Snapshot;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.AirshipTelemetry.Vector;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Loader-neutral definitions and calculations for Minecraft airship approaches, landing zones and obstructions.
 * Headings are compass degrees: north 0°, east 90°. Turns are seen from above, so a right turn is clockwise and
 * increases the heading. Distances are in blocks and speeds in blocks per second.
 */
public final class ApproachNavigation {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_GATES = 32;
    public static final long MAX_REVISION = (1L << 53) - 1;
    public static final long MAX_TELEMETRY_AGE_MILLIS = 2_000;
    public static final double WORLD_COORDINATE_LIMIT = 30_000_000;
    public static final double MAX_REFERENCE_OFFSET = 1_024;
    public static final int MAX_LANDING_ZONES = 256;
    public static final int MAX_OBSTRUCTIONS = 512;
    public static final double MIN_ARC_RADIUS = 1;
    public static final double MAX_ARC_RADIUS = 4_096;
    /** Within this horizontal distance of an arc's centre, its track and cross-track are unavailable. */
    public static final double ARC_CENTER_EXCLUSION = 1;
    public static final double MIN_ZONE_RADIUS = 0.5;
    public static final double MAX_ZONE_RADIUS = 1_024;
    public static final double MAX_TOUCHDOWN_SPEED = 1_024;
    public static final double DEFAULT_BUFFER = 4;
    public static final double MAX_BUFFER = 256;
    public static final double MIN_CYLINDER_RADIUS = 0.5;
    public static final double MAX_CYLINDER_RADIUS = 4_096;
    public static final double MAX_OBSTRUCTION_EXTENT = 8_192;
    public static final double DEFAULT_LOOKAHEAD_SECONDS = 15;
    public static final double MIN_LOOKAHEAD_SECONDS = 1;
    public static final double MAX_LOOKAHEAD_SECONDS = 120;
    public static final int MAX_CONFLICTS = 16;
    public static final double DEFAULT_PATH_SPACING = 4;
    public static final double MIN_PATH_SPACING = 0.5;
    public static final double MAX_PATH_SPACING = 64;
    public static final int MAX_PATH_POINTS = 4_096;
    static final double MIN_HEADING_LENGTH = 1e-9;
    private static final double MIN_TRACK_SPEED = 0.05;
    private static final double MIN_DRAFT_SPACING = 1;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");

    private ApproachNavigation() {}

    /**
     * How a gate is reached from the previous gate. An arc keeps its centre explicitly, so it can share a landing
     * zone's centre. Use {@link #straight()} or {@link #arc(String, double, double)}.
     */
    public record Leg(String type, String turn, Double centerX, Double centerZ) {
        public static final String STRAIGHT = "straight";
        public static final String ARC = "arc";
        public static final String LEFT = "left";
        public static final String RIGHT = "right";
        private static final Leg STRAIGHT_LEG = new Leg(STRAIGHT, null, null, null);

        public Leg {
            if (STRAIGHT.equals(type)) {
                if (turn != null || centerX != null || centerZ != null) {
                    throw new IllegalArgumentException("A straight leg has no turn or centre");
                }
            } else if (ARC.equals(type)) {
                if (!LEFT.equals(turn) && !RIGHT.equals(turn)) throw new IllegalArgumentException("An arc turns left or right");
                if (centerX == null || centerZ == null) throw new IllegalArgumentException("An arc needs a centre");
                requireRange(centerX, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Arc centerX");
                requireRange(centerZ, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Arc centerZ");
            } else {
                throw new IllegalArgumentException("Leg type must be straight or arc");
            }
        }

        public static Leg straight() { return STRAIGHT_LEG; }

        public static Leg arc(String turn, double centerX, double centerZ) { return new Leg(ARC, turn, centerX, centerZ); }

        public boolean isArc() { return ARC.equals(type); }

        public boolean turnsRight() { return RIGHT.equals(turn); }
    }

    /**
     * A checkpoint in blocks with a compass heading and optional speed cap in blocks per second. {@code leg} describes
     * the incoming leg from the previous gate. A straight leg is stored as null, so it compares equal to an absent leg.
     * {@code fixId} optionally names a shared fix, a saved {@code manual} waypoint. A saved approach then takes the
     * gate's X and Z from the fix when it is read. The gate keeps its own Y and other fields.
     */
    public record Gate(String name, double x, double y, double z, double headingDegrees,
            double horizontalTolerance, double verticalTolerance, double headingToleranceDegrees, Double maxSpeed,
            Leg leg, String fixId) {
        public Gate {
            name = requireLabel(name, 48);
            requireRange(x, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Gate x");
            requireRange(y, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Gate y");
            requireRange(z, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Gate z");
            headingDegrees = normalizeBowOffset(headingDegrees);
            requireRange(horizontalTolerance, 0.125, 1_024, "Horizontal tolerance");
            requireRange(verticalTolerance, 0.125, 1_024, "Vertical tolerance");
            requireRange(headingToleranceDegrees, 0, 180, "Heading tolerance");
            if (maxSpeed != null) requireRange(maxSpeed, 0, 1_024, "Maximum speed");
            if (leg != null && !leg.isArc()) leg = null;
            if (fixId != null) MapMarkers.requireIdentifier(fixId);
        }

        /** A gate at its own position, without a fix. */
        public Gate(String name, double x, double y, double z, double headingDegrees, double horizontalTolerance,
                double verticalTolerance, double headingToleranceDegrees, Double maxSpeed, Leg leg) {
            this(name, x, y, z, headingDegrees, horizontalTolerance, verticalTolerance, headingToleranceDegrees,
                    maxSpeed, leg, null);
        }

        /** A gate reached by a straight leg. */
        public Gate(String name, double x, double y, double z, double headingDegrees, double horizontalTolerance,
                double verticalTolerance, double headingToleranceDegrees, Double maxSpeed) {
            this(name, x, y, z, headingDegrees, horizontalTolerance, verticalTolerance, headingToleranceDegrees,
                    maxSpeed, null, null);
        }

        public Vector position() { return new Vector(x, y, z); }

        /** This gate moved horizontally, for example to its fix's current position. Every other field is kept. */
        public Gate at(double x, double z) {
            return new Gate(name, x, y, z, headingDegrees, horizontalTolerance, verticalTolerance,
                    headingToleranceDegrees, maxSpeed, leg, fixId);
        }
    }

    /**
     * One immutable revision of a route. Gates are traversed in their listed order. The first gate has no incoming
     * leg. {@code landingZoneId} optionally names a landing zone in the same dimension. {@code airfieldId} optionally
     * names an airfield in the same dimension. When both are set, the airfield lists the landing zone.
     */
    public record Route(String id, String name, String dimension, long revision, List<Gate> gates,
            String landingZoneId, String airfieldId) {
        public Route {
            id = requireId(id);
            name = requireLabel(name, 64);
            dimension = requireDimension(dimension);
            requireRevision(revision, "approach");
            gates = List.copyOf(Objects.requireNonNull(gates, "gates"));
            if (gates.size() < 2 || gates.size() > MAX_GATES) {
                throw new IllegalArgumentException("An approach needs 2 to " + MAX_GATES + " gates");
            }
            if (gates.getFirst().leg() != null) throw new IllegalArgumentException("The first gate has no incoming leg");
            for (int index = 1; index < gates.size(); index++) {
                if (distance(gates.get(index - 1).position(), gates.get(index).position()) == 0) {
                    throw new IllegalArgumentException("Consecutive gates must occupy different positions");
                }
                LegGeometry.between(index, gates.get(index - 1), gates.get(index));
            }
            if (landingZoneId != null) requireItemId(landingZoneId);
            if (airfieldId != null) requireItemId(airfieldId);
        }

        public Route(String id, String name, String dimension, long revision, List<Gate> gates, String landingZoneId) {
            this(id, name, dimension, revision, gates, landingZoneId, null);
        }

        public Route(String id, String name, String dimension, long revision, List<Gate> gates) {
            this(id, name, dimension, revision, gates, null, null);
        }

        /** The same revision with other gates, for example gates moved to their fixes' current positions. */
        public Route withGates(List<Gate> gates) {
            return new Route(id, name, dimension, revision, gates, landingZoneId, airfieldId);
        }

        /** The exact parameters of each leg, in order. Element {@code i} reaches gate {@code i + 1}. */
        public List<LegGeometry> legs() {
            var legs = new ArrayList<LegGeometry>(gates.size() - 1);
            for (int index = 1; index < gates.size(); index++) {
                legs.add(LegGeometry.between(index, gates.get(index - 1), gates.get(index)));
            }
            return List.copyOf(legs);
        }
    }

    /**
     * The exact horizontal shape of the leg that reaches gate {@code gate}. Altitude varies linearly with horizontal
     * distance along it. {@code length} is horizontal. Courses are absent for a vertical-only straight leg. Arc fields
     * are null for straight legs. An arc's interior lies on {@code radius}, the mean of the gates' distances from
     * the centre, and its ends are exactly the gates.
     */
    public record LegGeometry(int gate, String type, Vector start, Vector end, double length,
            Double startCourseDegrees, Double endCourseDegrees, String turn, Double centerX, Double centerZ,
            Double radius, Double startBearingDegrees, Double sweepDegrees) {
        public LegGeometry {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
        }

        static LegGeometry between(int gate, Gate from, Gate to) {
            return ApproachNavigation.leg(gate, from.position(), to.position(), to.leg());
        }

        public boolean isArc() { return Leg.ARC.equals(type); }

        public boolean turnsRight() { return Leg.RIGHT.equals(turn); }

        /** A point at a fraction of the leg's horizontal length. The fraction is clamped to the leg. */
        public Vector pointAt(double fraction) {
            double f = Math.clamp(fraction, 0, 1);
            if (f == 0) return start;
            if (f == 1) return end;
            double y = start.y() + f * (end.y() - start.y());
            if (!isArc()) return new Vector(start.x() + f * (end.x() - start.x()), y, start.z() + f * (end.z() - start.z()));
            double bearing = Math.toRadians(bearingAt(f * sweepDegrees));
            return new Vector(centerX + radius * Math.sin(bearing), y, centerZ - radius * Math.cos(bearing));
        }

        /** The compass direction of travel at a fraction of the leg, or null for a vertical-only leg. */
        public Double courseAt(double fraction) {
            if (!isArc()) return startCourseDegrees;
            return trackAtProgress(Math.clamp(fraction, 0, 1) * sweepDegrees);
        }

        /** Bearing from the centre after turning {@code progress} degrees from the start. */
        double bearingAt(double progress) {
            return normalizeHeading(turnsRight() ? startBearingDegrees + progress : startBearingDegrees - progress);
        }

        double trackAtProgress(double progress) {
            return normalizeHeading(bearingAt(progress) + (turnsRight() ? 90 : -90));
        }

        /** Degrees turned from the start at a horizontal position's projection, clamped to the nearer end. */
        double arcProgress(double x, double z) {
            double dx = x - centerX, dz = z - centerZ;
            if (Math.hypot(dx, dz) < MIN_HEADING_LENGTH) return 0;
            double bearing = compass(dx, dz);
            double turned = normalizeHeading(turnsRight() ? bearing - startBearingDegrees : startBearingDegrees - bearing);
            if (turned <= sweepDegrees) return turned;
            return turned - sweepDegrees <= 360 - turned ? sweepDegrees : 0;
        }

        /** Fraction of a straight leg at a horizontal position's projection, clamped to the leg. */
        double straightFraction(double x, double z) {
            if (length < MIN_HEADING_LENGTH) return 1;
            double projection = (x - start.x()) * ((end.x() - start.x()) / length)
                    + (z - start.z()) * ((end.z() - start.z()) / length);
            return Math.clamp(projection / length, 0, 1);
        }
    }

    /** Editable gates derived from the latest uninterrupted observed track segment. */
    public record Draft(String name, String dimension, List<Gate> gates, long sampledAt, long firstSequence,
            long lastSequence, boolean inferredHeadings) {
        public Draft { gates = List.copyOf(gates); }
    }

    /** The authored fields of a circular landing zone. {@code y} is the touchdown surface. */
    public record LandingZoneDefinition(String name, String category, String dimension, double x, double y, double z,
            double radius, Double headingDegrees, Double maxTouchdownSpeed) {
        public LandingZoneDefinition {
            name = requireLabel(name, 48);
            MapMarkers.requireCategory(category);
            dimension = requireDimension(dimension);
            requireRange(x, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Zone x");
            requireRange(y, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Zone y");
            requireRange(z, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Zone z");
            requireRange(radius, MIN_ZONE_RADIUS, MAX_ZONE_RADIUS, "Zone radius");
            if (headingDegrees != null) headingDegrees = normalizeBowOffset(headingDegrees);
            if (maxTouchdownSpeed != null) requireRange(maxTouchdownSpeed, 0, MAX_TOUCHDOWN_SPEED, "Touchdown speed");
        }
    }

    /** One saved revision of a landing zone. */
    public record LandingZone(String id, String name, String category, String dimension, long revision,
            double x, double y, double z, double radius, Double headingDegrees, Double maxTouchdownSpeed) {
        public LandingZone {
            id = requireItemId(id);
            requireRevision(revision, "landing zone");
            var valid = new LandingZoneDefinition(name, category, dimension, x, y, z, radius, headingDegrees,
                    maxTouchdownSpeed);
            name = valid.name();
            headingDegrees = valid.headingDegrees();
        }

        public static LandingZone of(String id, long revision, LandingZoneDefinition zone) {
            return new LandingZone(id, zone.name(), zone.category(), zone.dimension(), revision, zone.x(), zone.y(),
                    zone.z(), zone.radius(), zone.headingDegrees(), zone.maxTouchdownSpeed());
        }

        public LandingZoneDefinition definition() {
            return new LandingZoneDefinition(name, category, dimension, x, y, z, radius, headingDegrees, maxTouchdownSpeed);
        }
    }

    /** An axis-aligned reference volume in parent-world blocks. */
    public sealed interface Shape permits Cylinder, Box {
        /** {@code cylinder} or {@code box}, as in the JSON form. */
        String type();
    }

    /** A vertical cylinder around {@code x}, {@code z}, from {@code minY} to {@code maxY}. */
    public record Cylinder(double x, double z, double radius, double minY, double maxY) implements Shape {
        public static final String TYPE = "cylinder";

        public Cylinder {
            requireRange(x, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Cylinder x");
            requireRange(z, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, "Cylinder z");
            requireRange(radius, MIN_CYLINDER_RADIUS, MAX_CYLINDER_RADIUS, "Cylinder radius");
            requireSpan(minY, maxY, "Cylinder Y");
        }

        @Override public String type() { return TYPE; }
    }

    /** An axis-aligned box from its minimum to its maximum corner. */
    public record Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) implements Shape {
        public static final String TYPE = "box";

        public Box {
            requireSpan(minX, maxX, "Box X");
            requireSpan(minY, maxY, "Box Y");
            requireSpan(minZ, maxZ, "Box Z");
        }

        @Override public String type() { return TYPE; }
    }

    /** The authored fields of an obstruction. A null buffer uses the default warning margin. */
    public record ObstructionDefinition(String name, String dimension, Double buffer, Shape shape) {
        public ObstructionDefinition {
            name = requireLabel(name, 48);
            dimension = requireDimension(dimension);
            buffer = buffer == null ? DEFAULT_BUFFER : buffer;
            requireRange(buffer, 0, MAX_BUFFER, "Obstruction buffer");
            Objects.requireNonNull(shape, "shape");
        }
    }

    /** One saved revision of a pilot-drawn obstruction. It is a reference volume, not detected terrain. */
    public record Obstruction(String id, String name, String dimension, long revision, double buffer, Shape shape) {
        public Obstruction {
            id = requireItemId(id);
            requireRevision(revision, "obstruction");
            var valid = new ObstructionDefinition(name, dimension, buffer, shape);
            name = valid.name();
        }

        public static Obstruction of(String id, long revision, ObstructionDefinition obstruction) {
            return new Obstruction(id, obstruction.name(), obstruction.dimension(), revision, obstruction.buffer(),
                    obstruction.shape());
        }

        public ObstructionDefinition definition() { return new ObstructionDefinition(name, dimension, buffer, shape); }
    }

    /**
     * A predicted entry into an obstruction inflated by its buffer. An entry already in progress has
     * {@code inside} set, zero seconds, and the current reference position as its entry.
     */
    public record Conflict(String obstructionId, String name, boolean inside, double secondsToEntry, Vector entry) {}

    /**
     * The observed reference point's relation to an arc leg. Distance and progress are absent without a position.
     * Progress is the clamped angle turned from the start of the arc.
     */
    public record ArcGuidance(String turn, double centerX, double centerZ, double radius, double startBearingDegrees,
            double sweepDegrees, Double distanceFromCenter, Double progressDegrees) {}

    /** The reference point's horizontal and vertical relation to the route's landing zone. */
    public record LandingZoneGuidance(String id, double horizontalDistance, boolean inside, double heightAboveSurface,
            Boolean withinTouchdownSpeed) {}

    /**
     * Advice for one revision, one gate and one observation. Positive cross-track means right of the
     * incoming course. Positive altitude error means above the gate. Path altitude interpolates the
     * incoming leg at the observed position, bounded by the leg's endpoints. Positive vertical path
     * error means above that profile. Positive heading error calls for a clockwise turn.
     * Distance and error fields are absent whenever the position is unavailable. {@code legType} is
     * {@code entry} for the first gate. On an arc, {@code courseDegrees} is the arrival course at the gate and
     * {@code desiredTrackDegrees} is the tangent at the projected point. Conflicts are absent without a position.
     */
    public record Guidance(int schemaVersion, String status, String approachId, long revision, String dimension,
            UUID airshipId, int gateIndex, int gateCount, Long sampledAt, Long sequence, Vector position, Vector pivotPosition,
            Gate nextGate, Double distanceToGate, Double horizontalDistance, Double crossTrack, Double altitudeError,
            Double pathAltitude, Double verticalPathError, Double courseDegrees, Double noseHeadingDegrees,
            Double groundTrackDegrees, Double headingErrorDegrees, Double currentSpeed, Double horizontalSpeed,
            boolean withinGate, String legType, Double desiredTrackDegrees, ArcGuidance arc, Double alongTrackRemaining,
            LandingZoneGuidance landingZone, double lookaheadSeconds, List<Conflict> conflicts,
            boolean conflictsTruncated) {
        public Guidance { conflicts = conflicts == null ? null : List.copyOf(conflicts); }
    }

    /** Predicted obstruction conflicts for one craft, independent of any approach. */
    public record Hazards(int schemaVersion, String status, UUID airshipId, String dimension, Long sampledAt,
            Long sequence, Vector position, Vector pivotPosition, Vector velocity, double lookaheadSeconds,
            List<Conflict> conflicts, boolean conflictsTruncated) {
        public Hazards { conflicts = conflicts == null ? null : List.copyOf(conflicts); }
    }

    /** One densified reference point. {@code distance} is cumulative horizontal distance from the first gate. */
    public record PathPoint(double x, double y, double z, double distance, Double courseDegrees, int leg) {}

    /**
     * A densified reference path along consecutive legs. {@code spacing} is the horizontal spacing used, which is
     * coarser than requested when the path would otherwise exceed {@link #MAX_PATH_POINTS}. {@code length} is the
     * total horizontal length.
     */
    public record ReferencePath(double requestedSpacing, double spacing, double length, List<PathPoint> path) {
        public ReferencePath { path = List.copyOf(path); }
    }

    /**
     * A route's leg parameters and densified reference path. {@code spacing} is the horizontal spacing used, which is
     * coarser than requested when the path would otherwise exceed {@link #MAX_PATH_POINTS}.
     */
    public record Geometry(int schemaVersion, String approachId, long revision, String dimension,
            double requestedSpacing, double spacing, double length, List<LegGeometry> legs, List<PathPoint> path) {
        public Geometry {
            legs = List.copyOf(legs);
            path = List.copyOf(path);
        }
    }

    public static String requireId(String id) {
        if (id == null || id.equals("draft") || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid approach ID");
        }
        return id;
    }

    /** Landing zone and obstruction IDs use the approach syntax without its reserved word. */
    public static String requireItemId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid navigation ID");
        return id;
    }

    public static String requireDimension(String dimension) {
        if (dimension == null || dimension.length() > 128 || !DIMENSION.matcher(dimension).matches()) {
            throw new IllegalArgumentException("Invalid resource ID for dimension");
        }
        return dimension;
    }

    /** Validates a lookahead of 1 to 120 seconds. */
    public static double requireLookahead(double seconds) {
        requireRange(seconds, MIN_LOOKAHEAD_SECONDS, MAX_LOOKAHEAD_SECONDS, "Lookahead");
        return seconds;
    }

    /**
     * The exact parameters of a leg from {@code start} to {@code end}. A null or straight leg is straight. An arc needs
     * both gates 1 to 4,096 blocks from its centre, within 0.5 blocks or 1% of each other, and a sweep that is neither
     * zero nor a full turn.
     */
    public static LegGeometry leg(int gate, Vector start, Vector end, Leg leg) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (leg == null || !leg.isArc()) {
            Double course = courseBetween(start, end);
            return new LegGeometry(gate, Leg.STRAIGHT, start, end, Math.hypot(end.x() - start.x(), end.z() - start.z()),
                    course, course, null, null, null, null, null, null);
        }
        double cx = leg.centerX(), cz = leg.centerZ();
        double startRadius = Math.hypot(start.x() - cx, start.z() - cz);
        double endRadius = Math.hypot(end.x() - cx, end.z() - cz);
        requireRange(startRadius, MIN_ARC_RADIUS, MAX_ARC_RADIUS, "Arc radius at the previous gate");
        requireRange(endRadius, MIN_ARC_RADIUS, MAX_ARC_RADIUS, "Arc radius at the gate");
        if (Math.abs(startRadius - endRadius) > Math.max(0.5, 0.01 * startRadius)) {
            throw new IllegalArgumentException("Both gates of an arc must be the same distance from its centre");
        }
        double radius = (startRadius + endRadius) / 2;
        double startBearing = compass(start.x() - cx, start.z() - cz);
        double endBearing = compass(end.x() - cx, end.z() - cz);
        double sweep = normalizeHeading(leg.turnsRight() ? endBearing - startBearing : startBearing - endBearing);
        if (!(sweep > 0 && sweep < 360)) throw new IllegalArgumentException("An arc must turn between its gates");
        double turn = leg.turnsRight() ? 90 : -90;
        return new LegGeometry(gate, Leg.ARC, start, end, radius * Math.toRadians(sweep),
                normalizeHeading(startBearing + turn), normalizeHeading(endBearing + turn), leg.turn(), cx, cz, radius,
                startBearing, sweep);
    }

    /**
     * The route's legs and a densified reference path. Points are evenly spaced along each leg's horizontal length,
     * gates included once each. A vertical-only leg adds only its end. Spacing is 0.5 to 64 blocks.
     */
    public static Geometry geometry(Route route, double spacing) {
        Objects.requireNonNull(route, "route");
        List<LegGeometry> legs = route.legs();
        ReferencePath path = referencePath(legs, spacing);
        return new Geometry(SCHEMA_VERSION, route.id(), route.revision(), route.dimension(), spacing, path.spacing(),
                path.length(), legs, path.path());
    }

    /**
     * A densified path along consecutive legs, as {@link #geometry(Route, double)} builds it for a route. Each leg
     * should start where the previous one ends. Points are evenly spaced along each leg's horizontal length, joins
     * included once each, and altitude varies linearly along each leg between its end points. A path point's
     * {@code leg} is its leg's {@link LegGeometry#gate()}. Spacing is 0.5 to 64 blocks.
     */
    public static ReferencePath referencePath(List<LegGeometry> legs, double spacing) {
        Objects.requireNonNull(legs, "legs");
        if (legs.isEmpty()) throw new IllegalArgumentException("A reference path needs at least one leg");
        requireRange(spacing, MIN_PATH_SPACING, MAX_PATH_SPACING, "Path spacing");
        double total = 0;
        for (LegGeometry leg : legs) total += leg.length();
        // Each leg contributes at most length / spacing + 1 points, so this spacing keeps the path within the cap.
        double used = Math.max(spacing, total / (MAX_PATH_POINTS - 1 - legs.size()));
        int[] segments = new int[legs.size()];
        long points = 1;
        for (int index = 0; index < segments.length; index++) {
            segments[index] = (int) Math.max(1, Math.ceil(legs.get(index).length() / used));
            points += segments[index];
        }
        if (points > MAX_PATH_POINTS) throw new IllegalStateException("Path exceeded its point limit");

        var path = new ArrayList<PathPoint>((int) points);
        LegGeometry first = legs.getFirst();
        path.add(new PathPoint(first.start().x(), first.start().y(), first.start().z(), 0, first.startCourseDegrees(),
                first.gate()));
        double travelled = 0;
        for (int index = 0; index < segments.length; index++) {
            LegGeometry leg = legs.get(index);
            for (int step = 1; step <= segments[index]; step++) {
                double fraction = (double) step / segments[index];
                Vector point = leg.pointAt(fraction);
                path.add(new PathPoint(point.x(), point.y(), point.z(), travelled + leg.length() * fraction,
                        leg.courseAt(fraction), leg.gate()));
            }
            travelled += leg.length();
        }
        return new ReferencePath(spacing, used, travelled, path);
    }

    public static Guidance guide(Route route, int gateIndex, UUID airshipId, Snapshot snapshot,
            double bowOffsetDegrees, long nowMillis) {
        return guide(route, gateIndex, airshipId, snapshot, bowOffsetDegrees, null, nowMillis);
    }

    /**
     * Evaluates an observed ship against a selected gate. The reference offset is measured in craft-local
     * blocks from the physics pivot. The bow offset is clockwise from the craft-local positive Z axis.
     */
    public static Guidance guide(Route route, int gateIndex, UUID airshipId, Snapshot snapshot,
            double bowOffsetDegrees, Vector localReferenceOffset, long nowMillis) {
        return guide(route, gateIndex, airshipId, snapshot, bowOffsetDegrees, localReferenceOffset, null, List.of(),
                DEFAULT_LOOKAHEAD_SECONDS, nowMillis);
    }

    /**
     * Evaluates an observed ship against a selected gate, the route's landing zone and obstructions in the route's
     * dimension. Pass the zone that the route names, or null. Obstructions in other dimensions are ignored.
     */
    public static Guidance guide(Route route, int gateIndex, UUID airshipId, Snapshot snapshot,
            double bowOffsetDegrees, Vector localReferenceOffset, LandingZone landingZone,
            List<Obstruction> obstructions, double lookaheadSeconds, long nowMillis) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(obstructions, "obstructions");
        if (gateIndex < 0 || gateIndex >= route.gates().size()) throw new IllegalArgumentException("Unknown gate index");
        double bow = normalizeBowOffset(bowOffsetDegrees);
        Vector offset = referenceOffset(localReferenceOffset);
        double lookahead = requireLookahead(lookaheadSeconds);
        if (landingZone != null && (!landingZone.id().equals(route.landingZoneId())
                || !landingZone.dimension().equals(route.dimension()))) {
            throw new IllegalArgumentException("The landing zone is not the one this route names");
        }

        Gate gate = route.gates().get(gateIndex);
        LegGeometry leg = gateIndex == 0 ? null : LegGeometry.between(gateIndex, route.gates().get(gateIndex - 1), gate);
        Double course = leg == null ? Double.valueOf(gate.headingDegrees()) : leg.endCourseDegrees();
        var observed = observe(airshipId, snapshot, route.dimension(), offset, nowMillis);
        if (observed.status() != null) {
            return unavailable(observed.status(), route, gateIndex, airshipId, snapshot, gate, course, leg, lookahead);
        }

        Vector pivot = observed.pivot();
        Vector position = observed.position();
        Vector velocity = observed.velocity();
        Double speed = velocity == null ? null : finiteOrNull(length(velocity));
        Double horizontalSpeed = velocity == null ? null : finiteOrNull(Math.hypot(velocity.x(), velocity.z()));
        Double groundTrack = horizontalSpeed == null || horizontalSpeed < MIN_TRACK_SPEED
                ? null : compass(velocity.x(), velocity.z());
        Double nose = noseHeading(observed.rotation(), observed.ship().headingDegrees(), bow);
        Double headingError = nose == null ? null : signedHeadingError(gate.headingDegrees(), nose);
        double dx = position.x() - gate.x();
        double dy = position.y() - gate.y();
        double dz = position.z() - gate.z();
        double horizontalDistance = Math.hypot(dx, dz);

        Double crossTrack;
        double pathAltitude;
        Double desiredTrack;
        Double alongTrackRemaining;
        ArcGuidance arc = null;
        if (leg != null && leg.isArc()) {
            double fromCenter = Math.hypot(position.x() - leg.centerX(), position.z() - leg.centerZ());
            double progress = leg.arcProgress(position.x(), position.z());
            boolean centred = fromCenter < ARC_CENTER_EXCLUSION;
            crossTrack = centred ? null : leg.turnsRight() ? leg.radius() - fromCenter : fromCenter - leg.radius();
            desiredTrack = centred ? null : leg.trackAtProgress(progress);
            pathAltitude = leg.start().y() + progress / leg.sweepDegrees() * (leg.end().y() - leg.start().y());
            alongTrackRemaining = leg.radius() * Math.toRadians(leg.sweepDegrees() - progress);
            arc = arcGuidance(leg, fromCenter, progress);
        } else {
            crossTrack = course == null ? null : rightOfCourse(course, dx, dz);
            pathAltitude = pathAltitude(route, gateIndex, position);
            desiredTrack = course;
            alongTrackRemaining = leg == null ? null
                    : leg.length() * (1 - leg.straightFraction(position.x(), position.z()));
        }
        boolean within = horizontalDistance <= gate.horizontalTolerance() && Math.abs(dy) <= gate.verticalTolerance()
                && headingError != null && Math.abs(headingError) <= gate.headingToleranceDegrees()
                && (gate.maxSpeed() == null || speed != null && speed <= gate.maxSpeed());
        var conflicts = predictConflicts(position, velocity, inDimension(obstructions, route.dimension()), lookahead);
        return new Guidance(SCHEMA_VERSION, "ready", route.id(), route.revision(), route.dimension(), airshipId,
                gateIndex, route.gates().size(), snapshot.sampledAt(), snapshot.sequence(), position, pivot, gate,
                Math.hypot(horizontalDistance, dy), horizontalDistance, crossTrack, dy, pathAltitude,
                position.y() - pathAltitude, course, nose, groundTrack, headingError, speed, horizontalSpeed, within,
                legType(leg), desiredTrack, arc, alongTrackRemaining, zoneGuidance(landingZone, position, speed),
                lookahead, capped(conflicts), conflicts.size() > MAX_CONFLICTS);
    }

    /**
     * Predicts conflicts with obstructions in the craft's dimension, without an approach. The reference offset is in
     * craft-local blocks from the physics pivot, as for guidance.
     */
    public static Hazards hazards(UUID airshipId, Snapshot snapshot, List<Obstruction> obstructions,
            double lookaheadSeconds, Vector localReferenceOffset, long nowMillis) {
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(obstructions, "obstructions");
        Vector offset = referenceOffset(localReferenceOffset);
        double lookahead = requireLookahead(lookaheadSeconds);
        var observed = observe(airshipId, snapshot, null, offset, nowMillis);
        Long sampledAt = snapshot == null ? null : snapshot.sampledAt();
        Long sequence = snapshot == null ? null : snapshot.sequence();
        if (observed.status() != null) {
            return new Hazards(SCHEMA_VERSION, observed.status(), airshipId,
                    observed.ship() == null ? null : observed.ship().dimension(), sampledAt, sequence, null, null, null,
                    lookahead, null, false);
        }
        String dimension = observed.ship().dimension();
        var conflicts = predictConflicts(observed.position(), observed.velocity(), inDimension(obstructions, dimension),
                lookahead);
        return new Hazards(SCHEMA_VERSION, "ready", airshipId, dimension, sampledAt, sequence, observed.position(),
                observed.pivot(), observed.velocity(), lookahead, capped(conflicts), conflicts.size() > MAX_CONFLICTS);
    }

    /**
     * Every conflict along a linear extrapolation, sorted by entry time and then obstruction ID. Shapes are inflated by
     * their buffers. A null velocity reports only obstructions the position is already inside. The caller selects
     * obstructions from the craft's dimension.
     */
    public static List<Conflict> predictConflicts(Vector position, Vector velocity, List<Obstruction> obstructions,
            double lookaheadSeconds) {
        Objects.requireNonNull(position, "position");
        return ConflictPrediction.predict(position, velocity, obstructions, requireLookahead(lookaheadSeconds));
    }

    /** Derives up to four editable gates from actual samples along the latest uninterrupted moving segment. */
    public static Optional<Draft> draft(String shipName, Trajectory track, double bowOffsetDegrees) {
        Objects.requireNonNull(track, "track");
        double bow = normalizeBowOffset(bowOffsetDegrees);
        List<Sample> samples = track.samples();
        if (samples.size() < 2) return Optional.empty();

        int first = samples.size() - 1;
        while (first > 0 && !samples.get(first).breakBefore()) first--;
        var spaced = new ArrayList<Sample>();
        if (!chartPosition(samples.get(first).position())) return Optional.empty();
        spaced.add(samples.get(first));
        for (int index = first + 1; index < samples.size(); index++) {
            Sample sample = samples.get(index);
            if (!chartPosition(sample.position())) return Optional.empty();
            if (distance(spaced.getLast().position(), sample.position()) >= MIN_DRAFT_SPACING) spaced.add(sample);
        }
        if (spaced.size() < 2) return Optional.empty();
        Sample last = samples.getLast();
        if (spaced.size() == 2 && distance(spaced.getFirst().position(), last.position()) < MIN_DRAFT_SPACING) {
            return Optional.empty();
        }
        if (distance(spaced.get(spaced.size() - 2).position(), last.position()) >= MIN_DRAFT_SPACING) {
            spaced.set(spaced.size() - 1, last);
        } else {
            // A reversal near the end is another observed leg, even when it is shorter than the normal spacing.
            spaced.add(last);
        }

        double[] along = new double[spaced.size()];
        for (int index = 1; index < along.length; index++) {
            along[index] = along[index - 1] + distance(spaced.get(index - 1).position(), spaced.get(index).position());
        }
        String[] names = switch (Math.min(spaced.size(), 4)) {
            case 2 -> new String[]{"Entry", "Dock"};
            case 3 -> new String[]{"Entry", "Final", "Dock"};
            default -> new String[]{"Entry", "Lineup", "Final", "Dock"};
        };
        var gates = new ArrayList<Gate>(names.length);
        boolean inferredHeadings = false;
        int selected = 0;
        for (int gateIndex = 0; gateIndex < names.length; gateIndex++) {
            if (gateIndex == names.length - 1) {
                selected = spaced.size() - 1;
            } else if (gateIndex > 0) {
                double fraction = (double) gateIndex / (names.length - 1);
                selected = nearestSample(along, selected + 1, spaced.size() - names.length + gateIndex,
                        along[along.length - 1] * fraction);
            }
            Sample sample = spaced.get(selected);
            Vector position = sample.position();
            if (!gates.isEmpty() && distance(gates.getLast().position(), position) == 0) return Optional.empty();
            Double heading = noseHeading(normalized(sample.orientation()), null, bow);
            if (heading == null) {
                heading = observedCourse(spaced, selected);
                if (heading == null) return Optional.empty();
                inferredHeadings = true;
            }
            boolean dock = gateIndex == names.length - 1;
            gates.add(new Gate(names[gateIndex], position.x(), position.y(), position.z(), heading,
                    dock ? 1 : 4, dock ? 1 : 3, dock ? 10 : 25, null));
        }
        return Optional.of(new Draft(draftName(shipName), track.dimension(), gates, last.sampledAt(),
                spaced.getFirst().sequence(), last.sequence(), inferredHeadings));
    }

    /** A pose resolved to the reference point, or the reason it is unavailable. */
    private record Observed(String status, State ship, Vector pivot, Vector position, Vector velocity,
            Orientation rotation) {
        static Observed failed(String status, State ship) { return new Observed(status, ship, null, null, null, null); }
    }

    private static Observed observe(UUID airshipId, Snapshot snapshot, String dimension, Vector offset, long nowMillis) {
        if (snapshot == null || !snapshot.availability().equals("available")) {
            return Observed.failed("telemetry_unavailable", null);
        }
        if (snapshot.sampledAt() < nowMillis - MAX_TELEMETRY_AGE_MILLIS
                || snapshot.sampledAt() > nowMillis + MAX_TELEMETRY_AGE_MILLIS) {
            return Observed.failed("stale", null);
        }
        State ship = snapshot.airships().stream().filter(state -> state.id().equals(airshipId)).findFirst().orElse(null);
        if (ship == null) return Observed.failed("airship_unavailable", null);
        if (dimension != null && !ship.dimension().equals(dimension)) return Observed.failed("wrong_dimension", ship);

        Vector pivot = ship.position();
        if (!chartPosition(pivot)) return Observed.failed("telemetry_unavailable", ship);
        Orientation rotation = normalized(ship.orientation());
        if (offset != null && rotation == null) return Observed.failed("reference_unavailable", ship);
        Vector rotatedOffset = offset == null ? null : rotate(rotation, offset);
        Vector position = rotatedOffset == null ? pivot : add(pivot, rotatedOffset);
        return new Observed(null, ship, pivot, position, referenceVelocity(ship, rotatedOffset), rotation);
    }

    private static Vector referenceOffset(Vector localReferenceOffset) {
        if (localReferenceOffset == null) return null;
        double offsetLength = length(localReferenceOffset);
        requireRange(offsetLength, 0, MAX_REFERENCE_OFFSET, "Craft reference offset length");
        return offsetLength == 0 ? null : localReferenceOffset;
    }

    private static String legType(LegGeometry leg) { return leg == null ? "entry" : leg.type(); }

    private static ArcGuidance arcGuidance(LegGeometry leg, Double fromCenter, Double progress) {
        return new ArcGuidance(leg.turn(), leg.centerX(), leg.centerZ(), leg.radius(), leg.startBearingDegrees(),
                leg.sweepDegrees(), fromCenter, progress);
    }

    private static LandingZoneGuidance zoneGuidance(LandingZone zone, Vector position, Double speed) {
        if (zone == null) return null;
        double horizontal = Math.hypot(position.x() - zone.x(), position.z() - zone.z());
        Boolean slowEnough = zone.maxTouchdownSpeed() == null || speed == null ? null : speed <= zone.maxTouchdownSpeed();
        return new LandingZoneGuidance(zone.id(), horizontal, horizontal <= zone.radius(), position.y() - zone.y(),
                slowEnough);
    }

    private static List<Obstruction> inDimension(List<Obstruction> obstructions, String dimension) {
        return obstructions.stream().filter(obstruction -> obstruction.dimension().equals(dimension)).toList();
    }

    private static List<Conflict> capped(List<Conflict> conflicts) {
        return conflicts.size() > MAX_CONFLICTS ? conflicts.subList(0, MAX_CONFLICTS) : conflicts;
    }

    private static String draftName(String name) {
        if (name == null || name.isBlank() || name.codePoints().anyMatch(ApproachNavigation::invalidLabelCharacter)) {
            return "Captured approach";
        }
        String cleaned = name.strip();
        int end = cleaned.offsetByCodePoints(0, Math.min(cleaned.codePointCount(0, cleaned.length()), 48));
        return cleaned.substring(0, end) + " approach";
    }

    private static int nearestSample(double[] distances, int start, int end, double target) {
        int best = start;
        for (int index = start + 1; index <= end; index++) {
            if (Math.abs(distances[index] - target) < Math.abs(distances[best] - target)) best = index;
        }
        return best;
    }

    private static Double observedCourse(List<Sample> samples, int index) {
        // Prefer arrival course at the gate. The first fix uses the departing course.
        for (int prior = index - 1; prior >= 0; prior--) {
            Double course = courseBetween(samples.get(prior).position(), samples.get(index).position());
            if (course != null) return course;
        }
        for (int next = index + 1; next < samples.size(); next++) {
            Double course = courseBetween(samples.get(index).position(), samples.get(next).position());
            if (course != null) return course;
        }
        return null;
    }

    private static Double courseBetween(Vector previous, Vector next) {
        double dx = next.x() - previous.x();
        double dz = next.z() - previous.z();
        return Math.hypot(dx, dz) < MIN_HEADING_LENGTH ? null : compass(dx, dz);
    }

    private static double pathAltitude(Route route, int gateIndex, Vector position) {
        Gate gate = route.gates().get(gateIndex);
        if (gateIndex == 0) return gate.y();
        Gate previous = route.gates().get(gateIndex - 1);
        double legX = gate.x() - previous.x();
        double legZ = gate.z() - previous.z();
        double length = Math.hypot(legX, legZ);
        if (length < MIN_HEADING_LENGTH) return gate.y();
        double projection = (position.x() - previous.x()) * (legX / length)
                + (position.z() - previous.z()) * (legZ / length);
        double progress = Math.clamp(projection / length, 0, 1);
        return previous.y() + progress * (gate.y() - previous.y());
    }

    private static Guidance unavailable(String status, Route route, int gateIndex, UUID airshipId,
            Snapshot snapshot, Gate gate, Double course, LegGeometry leg, double lookahead) {
        boolean arc = leg != null && leg.isArc();
        return new Guidance(SCHEMA_VERSION, status, route.id(), route.revision(), route.dimension(), airshipId,
                gateIndex, route.gates().size(), snapshot == null ? null : snapshot.sampledAt(),
                snapshot == null ? null : snapshot.sequence(),
                null, null, gate, null, null, null, null, null, null, course, null, null, null, null, null, false,
                legType(leg), arc ? null : course, arc ? arcGuidance(leg, null, null) : null, null, null, lookahead,
                null, false);
    }

    private static Double noseHeading(Orientation rotation, Double minecraftYaw, double bowOffset) {
        if (rotation == null) return minecraftYaw == null ? null : normalizeHeading(minecraftYaw + 180 + bowOffset);
        double radians = Math.toRadians(bowOffset);
        Vector worldBow = rotate(rotation, new Vector(-Math.sin(radians), 0, Math.cos(radians)));
        return Math.hypot(worldBow.x(), worldBow.z()) < MIN_HEADING_LENGTH ? null : compass(worldBow.x(), worldBow.z());
    }

    static double compass(double x, double z) {
        return normalizeHeading(Math.toDegrees(Math.atan2(x, -z)));
    }

    private static double signedHeadingError(double desired, double observed) {
        return normalizeHeading(desired - observed + 180) - 180;
    }

    private static double rightOfCourse(double course, double dx, double dz) {
        double radians = Math.toRadians(course);
        return dx * Math.cos(radians) + dz * Math.sin(radians);
    }

    static double normalizeHeading(double degrees) {
        double angle = degrees % 360;
        if (angle == 0) return 0;
        if (angle < 0) angle += 360;
        return angle == 360 ? 0 : angle;
    }

    private static double normalizeBowOffset(double degrees) {
        requireRange(degrees, -360, 360, "Heading");
        return normalizeHeading(degrees);
    }

    private static Orientation normalized(Orientation rotation) {
        if (rotation == null) return null;
        double length = Math.hypot(Math.hypot(rotation.x(), rotation.y()), Math.hypot(rotation.z(), rotation.w()));
        if (!Double.isFinite(length) || length < MIN_HEADING_LENGTH) return null;
        return new Orientation(rotation.x() / length, rotation.y() / length, rotation.z() / length, rotation.w() / length);
    }

    private static Vector rotate(Orientation rotation, Vector value) {
        Vector imaginary = new Vector(rotation.x(), rotation.y(), rotation.z());
        Vector partial = cross(imaginary, value);
        Vector rest = cross(imaginary, partial);
        return new Vector(value.x() + 2 * (rotation.w() * partial.x() + rest.x()),
                value.y() + 2 * (rotation.w() * partial.y() + rest.y()),
                value.z() + 2 * (rotation.w() * partial.z() + rest.z()));
    }

    private static Vector referenceVelocity(State ship, Vector rotatedOffset) {
        Vector velocity = ship.linearVelocity();
        if (rotatedOffset == null || velocity == null) return velocity;
        Vector angular = ship.angularVelocity();
        if (angular == null) return null;
        // Linear rate at the pivot plus angular rate crossed with the world-space offset.
        double x = velocity.x() + (angular.y() * rotatedOffset.z() - angular.z() * rotatedOffset.y());
        double y = velocity.y() + (angular.z() * rotatedOffset.x() - angular.x() * rotatedOffset.z());
        double z = velocity.z() + (angular.x() * rotatedOffset.y() - angular.y() * rotatedOffset.x());
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) ? new Vector(x, y, z) : null;
    }

    private static Vector cross(Vector left, Vector right) {
        return new Vector(left.y() * right.z() - left.z() * right.y(), left.z() * right.x() - left.x() * right.z(),
                left.x() * right.y() - left.y() * right.x());
    }

    private static Vector add(Vector left, Vector right) {
        return new Vector(left.x() + right.x(), left.y() + right.y(), left.z() + right.z());
    }

    private static double distance(Vector first, Vector second) {
        return Math.hypot(Math.hypot(first.x() - second.x(), first.z() - second.z()), first.y() - second.y());
    }

    static double length(Vector value) { return Math.hypot(Math.hypot(value.x(), value.z()), value.y()); }

    private static boolean chartPosition(Vector value) {
        return Math.abs(value.x()) <= WORLD_COORDINATE_LIMIT && Math.abs(value.y()) <= WORLD_COORDINATE_LIMIT
                && Math.abs(value.z()) <= WORLD_COORDINATE_LIMIT;
    }

    private static Double finiteOrNull(double value) { return Double.isFinite(value) ? value : null; }

    static void requireRevision(long revision, String kind) {
        if (revision < 1 || revision > MAX_REVISION) throw new IllegalArgumentException("Invalid " + kind + " revision");
    }

    private static void requireSpan(double minimum, double maximum, String axis) {
        requireRange(minimum, -WORLD_COORDINATE_LIMIT, WORLD_COORDINATE_LIMIT, axis + " minimum");
        requireRange(maximum, minimum, WORLD_COORDINATE_LIMIT, axis + " maximum");
        if (maximum - minimum > MAX_OBSTRUCTION_EXTENT) {
            throw new IllegalArgumentException(axis + " extent must be at most " + MAX_OBSTRUCTION_EXTENT + " blocks");
        }
    }

    static String requireLabel(String label, int limit) {
        if (label == null || label.codePoints().anyMatch(ApproachNavigation::invalidLabelCharacter)) {
            throw new IllegalArgumentException("Approach names must be a single line without control characters");
        }
        String cleaned = label.strip();
        if (cleaned.isEmpty() || cleaned.codePointCount(0, cleaned.length()) > limit) {
            throw new IllegalArgumentException("Approach names must contain 1 to " + limit + " characters");
        }
        return cleaned;
    }

    private static boolean invalidLabelCharacter(int codePoint) {
        return Character.isISOControl(codePoint) || codePoint == 0x2028 || codePoint == 0x2029
                || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE);
    }

    static void requireRange(double value, double minimum, double maximum, String field) {
        if (!Double.isFinite(value) || value < minimum || value > maximum) {
            throw new IllegalArgumentException(field + " must be between " + minimum + " and " + maximum);
        }
    }
}
