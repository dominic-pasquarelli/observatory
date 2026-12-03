package dev.observatory.client;

import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.LegGeometry;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import java.util.ArrayList;
import java.util.List;

/** Horizontal outlines for drawing a chart on a map. Shared by the Radar and the JourneyMap overlays. */
final class ChartShapes {
    /** The largest turn between two drawn points of an arc. */
    static final double ARC_STEP_DEGREES = 3;
    static final int CIRCLE_SEGMENTS = 40;

    private ChartShapes() {}

    /** The route's legs. A leg the client cannot reconstruct as an arc is drawn straight. */
    static List<LegGeometry> legs(Route route) {
        var gates = route.gates();
        var legs = new ArrayList<LegGeometry>(gates.size() - 1);
        for (int index = 1; index < gates.size(); index++) {
            Vector start = vector(gates.get(index - 1).point()), end = vector(gates.get(index).point());
            LegGeometry leg;
            try {
                leg = ApproachNavigation.leg(index, start, end, gates.get(index).leg());
            } catch (IllegalArgumentException invalid) {
                leg = ApproachNavigation.leg(index, start, end, null);
            }
            legs.add(leg);
        }
        return List.copyOf(legs);
    }

    /** Points along the part of a leg from {@code from} to its end, as fractions of its length. */
    static List<Vector> trace(LegGeometry leg, double from) {
        double start = Math.clamp(from, 0, 1);
        int steps = leg.isArc()
                ? (int) Math.clamp(Math.ceil(leg.sweepDegrees() * (1 - start) / ARC_STEP_DEGREES), 1, 120) : 1;
        var points = new ArrayList<Vector>(steps + 1);
        for (int step = 0; step <= steps; step++) points.add(leg.pointAt(start + (1 - start) * step / steps));
        return points;
    }

    /** Whether any part of an arc's ring passes within {@code range} of a point. Straight legs always may. */
    static boolean mayReach(LegGeometry leg, double x, double z, double range) {
        return !leg.isArc() || Math.abs(Math.hypot(leg.centerX() - x, leg.centerZ() - z) - leg.radius()) <= range;
    }

    /** A closed circle as {@link #CIRCLE_SEGMENTS} + 1 points in X and Z, the first repeated last. */
    static double[][] circle(double x, double z, double radius) {
        var points = new double[CIRCLE_SEGMENTS + 1][];
        for (int index = 0; index <= CIRCLE_SEGMENTS; index++) {
            double angle = 2 * Math.PI * index / CIRCLE_SEGMENTS;
            points[index] = new double[]{x + radius * Math.sin(angle), z - radius * Math.cos(angle)};
        }
        return points;
    }

    /**
     * A ribbon of the given half-width along the last {@code maximumLength} blocks of a leg, as X and Z points: the
     * right edge forward, then the left edge back. Empty for a vertical-only leg.
     */
    static List<double[]> ribbon(LegGeometry leg, double maximumLength, double halfWidth) {
        if (leg.length() < 1) return List.of();
        var centre = trace(leg, 1 - Math.min(1, maximumLength / leg.length()));
        var right = new ArrayList<double[]>(centre.size());
        var left = new ArrayList<double[]>(centre.size());
        for (Vector point : centre) {
            Double course = leg.isArc() ? tangent(leg, point) : leg.startCourseDegrees();
            if (course == null) return List.of();
            // Right of a compass course is (cos, sin) in X and Z.
            double radians = Math.toRadians(course);
            double rx = halfWidth * Math.cos(radians), rz = halfWidth * Math.sin(radians);
            right.add(new double[]{point.x() + rx, point.z() + rz});
            left.add(new double[]{point.x() - rx, point.z() - rz});
        }
        var outline = new ArrayList<double[]>(right);
        for (int index = left.size() - 1; index >= 0; index--) outline.add(left.get(index));
        return outline;
    }

    /** The arc's direction of travel at a point on it, from the point's bearing from the centre. */
    private static double tangent(LegGeometry leg, Vector point) {
        double bearing = Math.toDegrees(Math.atan2(point.x() - leg.centerX(), -(point.z() - leg.centerZ())));
        return bearing + (leg.turnsRight() ? 90 : -90);
    }

    static Vector vector(Point point) { return new Vector(point.x(), point.y(), point.z()); }
}
