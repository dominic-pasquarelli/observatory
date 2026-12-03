package dev.observatory.api;

import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Conflict;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Obstruction;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Linear extrapolation of one reference point against buffered obstruction volumes. */
final class ConflictPrediction {
    private static final Comparator<Conflict> ORDER = Comparator.comparingDouble(Conflict::secondsToEntry)
            .thenComparing(Conflict::obstructionId);

    private ConflictPrediction() {}

    static List<Conflict> predict(Vector position, Vector velocity, List<Obstruction> obstructions, double lookahead) {
        // A velocity that would cross the world several times within the lookahead is as unusable as an absent one.
        if (velocity != null && !(ApproachNavigation.length(velocity) * lookahead
                <= 4 * ApproachNavigation.WORLD_COORDINATE_LIMIT)) velocity = null;
        var conflicts = new ArrayList<Conflict>();
        for (Obstruction obstruction : obstructions) {
            double entry = entryTime(obstruction, position, velocity, lookahead);
            if (Double.isNaN(entry)) continue;
            Vector point = entry == 0 ? position : new Vector(position.x() + velocity.x() * entry,
                    position.y() + velocity.y() * entry, position.z() + velocity.z() * entry);
            conflicts.add(new Conflict(obstruction.id(), obstruction.name(), entry == 0, entry, point));
        }
        conflicts.sort(ORDER);
        return List.copyOf(conflicts);
    }

    /** Seconds until the point enters the buffered volume, zero when inside, or NaN for no entry in time. */
    private static double entryTime(Obstruction obstruction, Vector p, Vector v, double lookahead) {
        double buffer = obstruction.buffer();
        return switch (obstruction.shape()) {
            case Box box -> {
                double[] window = {0, lookahead};
                boolean reachable = slab(p.x(), v == null ? 0 : v.x(), box.minX() - buffer, box.maxX() + buffer, window)
                        && slab(p.y(), v == null ? 0 : v.y(), box.minY() - buffer, box.maxY() + buffer, window)
                        && slab(p.z(), v == null ? 0 : v.z(), box.minZ() - buffer, box.maxZ() + buffer, window);
                yield reachable && (window[0] == 0 || v != null) ? window[0] : Double.NaN;
            }
            case Cylinder cylinder -> {
                double[] window = {0, lookahead};
                if (!slab(p.y(), v == null ? 0 : v.y(), cylinder.minY() - buffer, cylinder.maxY() + buffer, window)
                        || !disc(p.x() - cylinder.x(), p.z() - cylinder.z(), v == null ? 0 : v.x(), v == null ? 0 : v.z(),
                                cylinder.radius() + buffer, window)) {
                    yield Double.NaN;
                }
                yield window[0] == 0 || v != null ? window[0] : Double.NaN;
            }
        };
    }

    /** Narrows {@code window} to the times the coordinate lies within the closed interval. */
    private static boolean slab(double position, double rate, double minimum, double maximum, double[] window) {
        if (rate == 0) return position >= minimum && position <= maximum;
        double first = (minimum - position) / rate;
        double second = (maximum - position) / rate;
        window[0] = Math.max(window[0], Math.min(first, second));
        window[1] = Math.min(window[1], Math.max(first, second));
        return window[0] <= window[1];
    }

    /** Narrows {@code window} to the times the horizontal offset lies within the closed disc. */
    private static boolean disc(double dx, double dz, double rateX, double rateZ, double radius, double[] window) {
        double a = rateX * rateX + rateZ * rateZ;
        double c = dx * dx + dz * dz - radius * radius;
        if (a == 0) return c <= 0;
        double b = 2 * (dx * rateX + dz * rateZ);
        double discriminant = b * b - 4 * a * c;
        if (discriminant < 0) return false;
        double root = Math.sqrt(discriminant);
        window[0] = Math.max(window[0], (-b - root) / (2 * a));
        window[1] = Math.min(window[1], (-b + root) / (2 * a));
        return window[0] <= window[1];
    }
}
