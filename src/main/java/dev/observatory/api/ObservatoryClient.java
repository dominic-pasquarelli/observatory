package dev.observatory.api;

import dev.observatory.client.ClientState;
import java.util.Optional;

/** Read-only entry point for NeoForge mods on the physical client. */
public final class ObservatoryClient {
    private ObservatoryClient() {}

    /**
     * Returns the active inspection's latest fresh observation on the client thread.
     * The result is empty when inspection is paused, the world is unavailable,
     * or the current connection has yet to provide a usable observation.
     *
     * @throws IllegalStateException when called off the client thread
     */
    public static Optional<Observation> latest() {
        return ClientState.latestObservation();
    }
}
