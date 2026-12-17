package dev.observatory.api;

import dev.observatory.control.ShipControlService;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * The ship control relay of a running Observatory server. Controllers declare a craft's controls, fetch the commands
 * queued for them, carry them out by their own means, and acknowledge each one. Observatory only validates and
 * relays. It never changes blocks, entities or flight.
 *
 * <p>Java callers are trusted server-side code. They name their own controller ID, which uses the control ID syntax
 * and shares the namespace of the HTTP controller IDs, and {@link #send} needs no management key. Any thread may call
 * these methods. Manifests, queues and history live in memory and are cleared when the browser map listener or the
 * server stops. Invalid records throw {@link IllegalArgumentException}. A request that conflicts with the relay's
 * state throws {@link ShipControls.Conflict}.
 */
public interface ObservatoryShipControl {
    static Optional<ObservatoryShipControl> forServer(MinecraftServer server) {
        return ShipControlService.relay(server).map(relay -> relay);
    }

    /** The declared controls, controller state and recent commands for a craft, as an authorized commander sees them. */
    ShipControls.Status status(UUID airshipId);

    /**
     * Publishes or renews {@code controllerId}'s manifest. Publishing again before it expires is the heartbeat. Fails
     * with {@link ShipControls.Reason#HELD_BY_ANOTHER} while another controller holds the craft.
     */
    ShipControls.Hold publish(String controllerId, UUID airshipId, ShipControls.Manifest manifest);

    /** Ends this controller's hold and expires its queued commands. Returns false when no controller holds the craft. */
    boolean release(String controllerId, UUID airshipId);

    /**
     * Queues a command for the controller that holds the craft, as the management link does. Sending a pad's
     * {@code hold} again with the same {@code requestId} keeps that hold in force.
     */
    ShipControls.Command send(UUID airshipId, ShipControls.CommandRequest request);

    /**
     * Commands still queued for this controller with a sequence after {@code afterSequence}, oldest first. A sequence
     * newer than any the relay issued, for example after a server restart, reads as zero.
     */
    ShipControls.Delivery fetch(String controllerId, UUID airshipId, long afterSequence);

    /** Records the controller's outcome for one of its commands and returns the updated command. */
    ShipControls.Command acknowledge(String controllerId, UUID airshipId, UUID commandId,
            ShipControls.Acknowledgement acknowledgement);
}
