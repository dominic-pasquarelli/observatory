package dev.observatory.api;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Shared map waypoints and temporary contacts, in parent-world block coordinates. */
public final class MapMarkers {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_PERSISTENT = 512;
    public static final int MAX_TEMPORARY = 256;
    public static final int MAX_TEMPORARY_PER_SOURCE = 128;
    public static final int MAX_TTL_SECONDS = 86_400;
    public static final String MANUAL_SOURCE = "manual";
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern CATEGORY = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final int MAX_LABEL_LENGTH = 64;
    private static final int MAX_DIMENSION_LENGTH = 128;
    private static final double MAX_COORDINATE = 30_000_000;
    private static final double MAX_OFFSET = 4096;

    private MapMarkers() {}

    /** An absolute position, or a temporary marker at a craft-local offset from the physics pivot. */
    public record Draft(String label, String category, String dimension, Double x, Double y, Double z,
            Integer ttlSeconds, UUID airshipId, Double offsetX, Double offsetY, Double offsetZ) {
        public Draft {
            label = validateLabel(label);
            requireCategory(category);
            requireDimension(dimension);
            if (ttlSeconds != null && (ttlSeconds < 1 || ttlSeconds > MAX_TTL_SECONDS)) {
                throw new IllegalArgumentException("Marker TTL must be between 1 and 86400 seconds");
            }
            if (airshipId == null) {
                requireCoordinate(x, MAX_COORDINATE, "Marker x");
                requireCoordinate(y, MAX_COORDINATE, "Marker y");
                requireCoordinate(z, MAX_COORDINATE, "Marker z");
                if (offsetX != null || offsetY != null || offsetZ != null) {
                    throw new IllegalArgumentException("Local offsets require an attached airship");
                }
            } else {
                if (ttlSeconds == null || x != null || y != null || z != null) {
                    throw new IllegalArgumentException("Airship attachments require a TTL and local offsets only");
                }
                offsetX = offsetX == null ? 0.0 : offsetX;
                offsetY = offsetY == null ? 0.0 : offsetY;
                offsetZ = offsetZ == null ? 0.0 : offsetZ;
                requireCoordinate(offsetX, MAX_OFFSET, "Marker offsetX");
                requireCoordinate(offsetY, MAX_OFFSET, "Marker offsetY");
                requireCoordinate(offsetZ, MAX_OFFSET, "Marker offsetZ");
            }
        }
    }

    /** An authored definition. {@code expiresAt} is Unix epoch milliseconds, null for saved waypoints. */
    public record Stored(String id, String source, String label, String category, String dimension,
            Double x, Double y, Double z, Long expiresAt, UUID airshipId, Double offsetX, Double offsetY, Double offsetZ) {}

    /** A resolved marker. The tuple {@code (source, id)} is stable within the save. */
    public record Marker(String id, String source, String label, String category, String dimension,
            double x, double y, double z, Long expiresAt, UUID airshipId, Double offsetX, Double offsetY, Double offsetZ) {}

    public record Snapshot(int schemaVersion, String dimension, List<Marker> markers) {
        public Snapshot { markers = List.copyOf(markers); }
    }

    public static String requireIdentifier(String text) {
        if (text == null || !IDENTIFIER.matcher(text).matches()) {
            throw new IllegalArgumentException("Marker IDs and sources must be lowercase identifiers of at most 64 characters");
        }
        return text;
    }

    /** Categories are lowercase identifiers of at most 32 characters, shared by markers and landing zones. */
    public static String requireCategory(String text) {
        if (text == null || !CATEGORY.matcher(text).matches()) {
            throw new IllegalArgumentException("Marker category must be a lowercase identifier of at most 32 characters");
        }
        return text;
    }

    public static String requireDimension(String text) {
        if (text == null || text.length() > MAX_DIMENSION_LENGTH || !DIMENSION.matcher(text).matches()) {
            throw new IllegalArgumentException("Dimension must be a namespaced resource location");
        }
        return text;
    }

    private static void requireCoordinate(Double value, double limit, String label) {
        if (value == null || !Double.isFinite(value) || Math.abs(value) > limit) {
            throw new IllegalArgumentException(label + " must be a finite coordinate within ±" + (int) limit + " blocks");
        }
    }

    private static String validateLabel(String label) {
        if (label == null || label.codePoints().anyMatch(value -> Character.isISOControl(value)
                || value == 0x2028 || value == 0x2029 || (value >= 0x202a && value <= 0x202e)
                || (value >= 0x2066 && value <= 0x2069)
                || (value >= Character.MIN_SURROGATE && value <= Character.MAX_SURROGATE))) {
            throw new IllegalArgumentException("Marker label must be a single line without control characters");
        }
        String trimmed = label.strip();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > MAX_LABEL_LENGTH) {
            throw new IllegalArgumentException("Marker label must contain between 1 and 64 characters");
        }
        return trimmed;
    }
}
