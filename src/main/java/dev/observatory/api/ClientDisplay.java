package dev.observatory.api;

import java.util.Objects;
import java.util.Set;

/** Persistent client-side rendering, range and playback preferences. */
public record ClientDisplay(Set<Overlay> overlays, Scope scope, int radius, float opacity, RouteDisplay routeDisplay) {
    public ClientDisplay {
        overlays = Set.copyOf(overlays);
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(routeDisplay, "routeDisplay");
        validateRadius(radius);
        validateOpacity(opacity);
    }

    static void validateRadius(int radius) {
        if (radius != 16 && radius != 32 && radius != 48 && radius != 64) {
            throw new IllegalArgumentException("Radius must be 16, 32, 48, or 64 blocks");
        }
    }

    static void validateOpacity(float opacity) {
        if (!(opacity >= 0.1F && opacity <= 1F)) {
            throw new IllegalArgumentException("Opacity must be between 0.1 and 1.0");
        }
    }

    public enum Overlay {
        PATHS, MOVE_TARGETS, ATTACK_TARGETS, ASSIGNMENTS, POIS, TERRAIN, SCAN_EXTENT, BELL_RANGE
    }

    public enum Scope { ALL_NEARBY, SELECTED_AND_PINNED }

    public enum RouteDisplay { OFF, TRAIL, HEATMAP }
}
