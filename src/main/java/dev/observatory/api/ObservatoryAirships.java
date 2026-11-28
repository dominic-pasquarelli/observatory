package dev.observatory.api;

import dev.observatory.telemetry.AirshipTelemetryService;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/** Shared airship telemetry for trusted mods on the logical server, independently of the browser map. */
public final class ObservatoryAirships {
    private ObservatoryAirships() {}

    /** Reads the latest immutable frame. The call does not enter the server tick thread. */
    public static Optional<AirshipTelemetry.Snapshot> latest(MinecraftServer server) {
        return AirshipTelemetryService.snapshot(Objects.requireNonNull(server, "server"));
    }

    /** Reads the retained observations for a currently reported sub-level. */
    public static Optional<AirshipTelemetry.Trajectory> trajectory(MinecraftServer server, UUID id) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(id, "id");
        return AirshipTelemetryService.trajectory(server, id);
    }
}
