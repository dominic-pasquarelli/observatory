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

/** Loader-neutral definitions and calculations for Minecraft airship approaches. */
public final class ApproachNavigation {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_GATES = 32;
    public static final long MAX_REVISION = (1L << 53) - 1;
    public static final long MAX_TELEMETRY_AGE_MILLIS = 2_000;
    public static final double WORLD_COORDINATE_LIMIT = 30_000_000;
    public static final double MAX_REFERENCE_OFFSET = 1_024;
    private static final double MIN_HEADING_LENGTH = 1e-9;
    private static final double MIN_TRACK_SPEED = 0.05;
    private static final double MIN_DRAFT_SPACING = 1;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/_.-]+");

    private ApproachNavigation() {}

    /** A checkpoint in blocks with a compass heading (north 0°, east 90°) and optional speed cap in blocks per second. */
    public record Gate(String name, double x, double y, double z, double headingDegrees,
            double horizontalTolerance, double verticalTolerance, double headingToleranceDegrees, Double maxSpeed) {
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
        }

        public Vector position() { return new Vector(x, y, z); }
    }

    /** One immutable revision of a route. Gates are traversed in their listed order. */
    public record Route(String id, String name, String dimension, long revision, List<Gate> gates) {
        public Route {
            id = requireId(id);
            name = requireLabel(name, 64);
            dimension = requireDimension(dimension);
            if (revision < 1 || revision > MAX_REVISION) throw new IllegalArgumentException("Invalid approach revision");
            gates = List.copyOf(Objects.requireNonNull(gates, "gates"));
            if (gates.size() < 2 || gates.size() > MAX_GATES) {
                throw new IllegalArgumentException("An approach needs 2 to " + MAX_GATES + " gates");
            }
            for (int index = 1; index < gates.size(); index++) {
                if (distance(gates.get(index - 1).position(), gates.get(index).position()) == 0) {
                    throw new IllegalArgumentException("Consecutive gates must occupy different positions");
                }
            }
        }
    }

    /** Editable gates derived from the latest uninterrupted observed track segment. */
    public record Draft(String name, String dimension, List<Gate> gates, long sampledAt, long firstSequence,
            long lastSequence, boolean inferredHeadings) {
        public Draft { gates = List.copyOf(gates); }
    }

    /**
     * Advice for one revision, one gate and one observation. Positive cross-track means right of the
     * incoming course. Positive altitude error means above the gate. Path altitude interpolates the
     * incoming leg at the observed position, bounded by the leg's endpoints. Positive vertical path
     * error means above that profile. Positive heading error calls for a clockwise turn.
     * Distance and error fields are absent whenever the position is unavailable.
     */
    public record Guidance(int schemaVersion, String status, String approachId, long revision, String dimension,
            UUID airshipId, int gateIndex, int gateCount, Long sampledAt, Long sequence, Vector position, Vector pivotPosition,
            Gate nextGate, Double distanceToGate, Double horizontalDistance, Double crossTrack, Double altitudeError,
            Double pathAltitude, Double verticalPathError, Double courseDegrees, Double noseHeadingDegrees,
            Double groundTrackDegrees, Double headingErrorDegrees, Double currentSpeed, Double horizontalSpeed,
            boolean withinGate) {}

    public static String requireId(String id) {
        if (id == null || id.equals("draft") || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid approach ID");
        }
        return id;
    }

    public static String requireDimension(String dimension) {
        if (dimension == null || dimension.length() > 128 || !DIMENSION.matcher(dimension).matches()) {
            throw new IllegalArgumentException("Invalid resource ID for dimension");
        }
        return dimension;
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
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(airshipId, "airshipId");
        if (gateIndex < 0 || gateIndex >= route.gates().size()) throw new IllegalArgumentException("Unknown gate index");
        double bow = normalizeBowOffset(bowOffsetDegrees);
        if (localReferenceOffset != null) {
            double offsetLength = length(localReferenceOffset);
            requireRange(offsetLength, 0, MAX_REFERENCE_OFFSET, "Craft reference offset length");
            if (offsetLength == 0) localReferenceOffset = null;
        }

        Gate gate = route.gates().get(gateIndex);
        Double course = incomingCourse(route, gateIndex);
        if (snapshot == null || !snapshot.availability().equals("available")) {
            return unavailable("telemetry_unavailable", route, gateIndex, airshipId, snapshot, gate, course);
        }
        if (snapshot.sampledAt() < nowMillis - MAX_TELEMETRY_AGE_MILLIS
                || snapshot.sampledAt() > nowMillis + MAX_TELEMETRY_AGE_MILLIS) {
            return unavailable("stale", route, gateIndex, airshipId, snapshot, gate, course);
        }
        State ship = snapshot.airships().stream().filter(state -> state.id().equals(airshipId)).findFirst().orElse(null);
        if (ship == null) return unavailable("airship_unavailable", route, gateIndex, airshipId, snapshot, gate, course);
        if (!ship.dimension().equals(route.dimension())) {
            return unavailable("wrong_dimension", route, gateIndex, airshipId, snapshot, gate, course);
        }

        Vector pivot = ship.position();
        if (!chartPosition(pivot)) {
            return unavailable("telemetry_unavailable", route, gateIndex, airshipId, snapshot, gate, course);
        }
        Orientation rotation = normalized(ship.orientation());
        if (localReferenceOffset != null && rotation == null) {
            return unavailable("reference_unavailable", route, gateIndex, airshipId, snapshot, gate, course);
        }
        Vector rotatedOffset = localReferenceOffset == null ? null : rotate(rotation, localReferenceOffset);
        Vector position = rotatedOffset == null ? pivot : add(pivot, rotatedOffset);
        Vector velocity = referenceVelocity(ship, rotatedOffset);
        Double speed = velocity == null ? null : finiteOrNull(length(velocity));
        Double horizontalSpeed = velocity == null ? null : finiteOrNull(Math.hypot(velocity.x(), velocity.z()));
        Double groundTrack = horizontalSpeed == null || horizontalSpeed < MIN_TRACK_SPEED
                ? null : compass(velocity.x(), velocity.z());
        Double nose = noseHeading(rotation, ship.headingDegrees(), bow);
        Double headingError = nose == null ? null : signedHeadingError(gate.headingDegrees(), nose);
        double dx = position.x() - gate.x();
        double dy = position.y() - gate.y();
        double dz = position.z() - gate.z();
        double horizontalDistance = Math.hypot(dx, dz);
        Double crossTrack = course == null ? null : rightOfCourse(course, dx, dz);
        double pathAltitude = pathAltitude(route, gateIndex, position);
        boolean within = horizontalDistance <= gate.horizontalTolerance() && Math.abs(dy) <= gate.verticalTolerance()
                && headingError != null && Math.abs(headingError) <= gate.headingToleranceDegrees()
                && (gate.maxSpeed() == null || speed != null && speed <= gate.maxSpeed());
        return new Guidance(SCHEMA_VERSION, "ready", route.id(), route.revision(), route.dimension(), airshipId,
                gateIndex, route.gates().size(), snapshot.sampledAt(), snapshot.sequence(), position, pivot, gate,
                Math.hypot(horizontalDistance, dy), horizontalDistance, crossTrack, dy, pathAltitude,
                position.y() - pathAltitude, course, nose, groundTrack, headingError, speed, horizontalSpeed, within);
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

    private static Double incomingCourse(Route route, int gateIndex) {
        Gate gate = route.gates().get(gateIndex);
        if (gateIndex == 0) return gate.headingDegrees();
        return courseBetween(route.gates().get(gateIndex - 1).position(), gate.position());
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
            Snapshot snapshot, Gate gate, Double course) {
        return new Guidance(SCHEMA_VERSION, status, route.id(), route.revision(), route.dimension(), airshipId,
                gateIndex, route.gates().size(), snapshot == null ? null : snapshot.sampledAt(),
                snapshot == null ? null : snapshot.sequence(),
                null, null, gate, null, null, null, null, null, null, course, null, null, null, null, null, false);
    }

    private static Double noseHeading(Orientation rotation, Double minecraftYaw, double bowOffset) {
        if (rotation == null) return minecraftYaw == null ? null : normalizeHeading(minecraftYaw + 180 + bowOffset);
        double radians = Math.toRadians(bowOffset);
        Vector worldBow = rotate(rotation, new Vector(-Math.sin(radians), 0, Math.cos(radians)));
        return Math.hypot(worldBow.x(), worldBow.z()) < MIN_HEADING_LENGTH ? null : compass(worldBow.x(), worldBow.z());
    }

    private static double compass(double x, double z) {
        return normalizeHeading(Math.toDegrees(Math.atan2(x, -z)));
    }

    private static double signedHeadingError(double desired, double observed) {
        return normalizeHeading(desired - observed + 180) - 180;
    }

    private static double rightOfCourse(double course, double dx, double dz) {
        double radians = Math.toRadians(course);
        return dx * Math.cos(radians) + dz * Math.sin(radians);
    }

    private static double normalizeHeading(double degrees) {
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

    private static double length(Vector value) { return Math.hypot(Math.hypot(value.x(), value.z()), value.y()); }

    private static boolean chartPosition(Vector value) {
        return Math.abs(value.x()) <= WORLD_COORDINATE_LIMIT && Math.abs(value.y()) <= WORLD_COORDINATE_LIMIT
                && Math.abs(value.z()) <= WORLD_COORDINATE_LIMIT;
    }

    private static Double finiteOrNull(double value) { return Double.isFinite(value) ? value : null; }

    private static String requireLabel(String label, int limit) {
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

    private static void requireRange(double value, double minimum, double maximum, String field) {
        if (!Double.isFinite(value) || value < minimum || value > maximum) {
            throw new IllegalArgumentException(field + " must be between " + minimum + " and " + maximum);
        }
    }
}
