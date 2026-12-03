package dev.observatory.control;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.MapMarkers;
import dev.observatory.api.ObservatoryNavigation;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Where the relay checks the navigation references in flight commands. Lookups read published telemetry and saved
 * navigation only.
 */
public interface NavigationReferences {
    /** The craft's parent dimension in the latest telemetry, or empty when the craft is not currently published. */
    Optional<String> dimension(UUID airshipId);

    /** False when the save's navigation data could not be opened. */
    boolean available();

    /** A shared waypoint, which the map's editor saves under the {@code manual} source, exists in the dimension. */
    boolean waypoint(String dimension, String id);

    /** The gate count of an approach saved in the dimension. */
    OptionalInt approachGates(String dimension, String id);

    boolean zone(String dimension, String id);

    /** Reads the active save's navigation and the latest airship telemetry on each call. */
    static NavigationReferences of(Supplier<Optional<ObservatoryNavigation>> navigation,
            Supplier<Optional<AirshipTelemetry.Snapshot>> telemetry) {
        Objects.requireNonNull(navigation, "navigation");
        Objects.requireNonNull(telemetry, "telemetry");
        return new NavigationReferences() {
            @Override
            public Optional<String> dimension(UUID airshipId) {
                return telemetry.get().stream().flatMap(snapshot -> snapshot.airships().stream())
                        .filter(state -> state.id().equals(airshipId)).map(AirshipTelemetry.State::dimension).findFirst();
            }

            @Override
            public boolean available() { return navigation.get().isPresent(); }

            @Override
            public boolean waypoint(String dimension, String id) {
                return navigation.get().map(saved -> saved.markerSnapshot(dimension).markers().stream()
                        .anyMatch(marker -> MapMarkers.MANUAL_SOURCE.equals(marker.source()) && marker.id().equals(id)))
                        .orElse(false);
            }

            @Override
            public OptionalInt approachGates(String dimension, String id) {
                return navigation.get().flatMap(saved -> saved.approach(id))
                        .filter(route -> route.dimension().equals(dimension))
                        .map(route -> OptionalInt.of(route.gates().size())).orElse(OptionalInt.empty());
            }

            @Override
            public boolean zone(String dimension, String id) {
                return navigation.get().flatMap(saved -> saved.zone(id))
                        .filter(zone -> zone.dimension().equals(dimension)).isPresent();
            }
        };
    }
}
