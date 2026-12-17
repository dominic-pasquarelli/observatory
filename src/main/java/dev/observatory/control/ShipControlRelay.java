package dev.observatory.control;

import static dev.observatory.api.ShipControls.ACCEPTED;
import static dev.observatory.api.ShipControls.COMMAND_TIMEOUT_MILLIS;
import static dev.observatory.api.ShipControls.CONNECTED;
import static dev.observatory.api.ShipControls.DISCONNECTED;
import static dev.observatory.api.ShipControls.COMPLETED;
import static dev.observatory.api.ShipControls.EXPIRED;
import static dev.observatory.api.ShipControls.HOLD;
import static dev.observatory.api.ShipControls.MAX_HISTORY;
import static dev.observatory.api.ShipControls.MAX_PENDING;
import static dev.observatory.api.ShipControls.NONE;
import static dev.observatory.api.ShipControls.QUEUED;
import static dev.observatory.api.ShipControls.SET;
import static dev.observatory.api.ShipControls.SUPERSEDED;

import dev.observatory.api.ObservatoryShipControl;
import dev.observatory.api.ShipControls;
import dev.observatory.api.ShipControls.Acknowledgement;
import dev.observatory.api.ShipControls.ActiveHold;
import dev.observatory.api.ShipControls.ApproachStart;
import dev.observatory.api.ShipControls.Command;
import dev.observatory.api.ShipControls.CommandRequest;
import dev.observatory.api.ShipControls.Conflict;
import dev.observatory.api.ShipControls.Delivery;
import dev.observatory.api.ShipControls.Hold;
import dev.observatory.api.ShipControls.Intent;
import dev.observatory.api.ShipControls.Manifest;
import dev.observatory.api.ShipControls.Reason;
import dev.observatory.api.ShipControls.Status;
import dev.observatory.api.ShipControls.Text;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * The in-memory relay between command senders and the controllers that operate each craft. It holds the only control
 * state Observatory keeps. It changes no blocks, entities or flight.
 *
 * <p>Every method takes the relay's lock for a short, bounded update, so HTTP workers and the server thread can call
 * it concurrently. Navigation references are resolved outside the lock against immutable snapshots. Expiry is
 * evaluated lazily against the injected clock, and a periodic sweep drops crafts that no controller holds once their
 * history has been idle for {@link #IDLE_RETENTION_MILLIS}.
 */
public final class ShipControlRelay implements ObservatoryShipControl {
    /** Crafts with a controller or retained history. */
    public static final int MAX_AIRSHIPS = 96;
    /** How long a craft without a controller keeps its history after the last activity. */
    public static final long IDLE_RETENTION_MILLIS = 300_000;
    private static final long SWEEP_INTERVAL_MILLIS = 1_000;
    private static final List<Intent> UNAVAILABLE_INTENTS = intents(null);

    private final NavigationReferences references;
    private final LongSupplier clock;
    private final Map<UUID, Craft> crafts = new HashMap<>();
    // Command sequences rise across every craft and survive clear(), so a controller's cursor stays meaningful.
    private long sequence;
    private long nextSweep = Long.MIN_VALUE;

    public ShipControlRelay(NavigationReferences references) { this(references, System::currentTimeMillis); }

    public ShipControlRelay(NavigationReferences references, LongSupplier clock) {
        this.references = Objects.requireNonNull(references, "references");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Status status(UUID airshipId) { return status(airshipId, true); }

    /** The state as a caller with or without command authorization sees it. */
    public Status status(UUID airshipId, boolean canCommand) {
        Objects.requireNonNull(airshipId, "airshipId");
        String dimension = references.dimension(airshipId).orElse(null);
        synchronized (this) {
            long now = now();
            var craft = crafts.get(airshipId);
            if (craft == null) {
                return new Status(airshipId, dimension, NONE, null, List.of(), UNAVAILABLE_INTENTS, List.of(), 0, List.of(),
                        canCommand);
            }
            craft.refresh(now);
            return craft.status(dimension, canCommand);
        }
    }

    @Override
    public synchronized Hold publish(String controllerId, UUID airshipId, Manifest manifest) {
        ShipControls.requireControllerId(controllerId);
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(manifest, "manifest");
        long now = now();
        var craft = crafts.get(airshipId);
        if (craft == null) {
            if (crafts.size() >= MAX_AIRSHIPS && !evictOldestIdle()) throw new Conflict(Reason.TOO_MANY_AIRSHIPS);
            craft = new Craft(airshipId);
            crafts.put(airshipId, craft);
        } else {
            craft.refresh(now);
        }
        return craft.publish(controllerId, manifest, now);
    }

    @Override
    public synchronized boolean release(String controllerId, UUID airshipId) {
        ShipControls.requireControllerId(controllerId);
        Objects.requireNonNull(airshipId, "airshipId");
        long now = now();
        var craft = crafts.get(airshipId);
        if (craft == null) return false;
        craft.refresh(now);
        return craft.release(controllerId, now);
    }

    @Override
    public Command send(UUID airshipId, CommandRequest request) {
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(request, "request");
        synchronized (this) {
            var original = prepare(airshipId, request);
            if (original != null) return original;
        }
        checkReferences(airshipId, request);
        synchronized (this) {
            // The hold or manifest may have changed while the references were checked.
            var original = prepare(airshipId, request);
            if (original != null) return original;
            return crafts.get(airshipId).enqueue(request, clock.getAsLong());
        }
    }

    @Override
    public synchronized Delivery fetch(String controllerId, UUID airshipId, long afterSequence) {
        ShipControls.requireControllerId(controllerId);
        Objects.requireNonNull(airshipId, "airshipId");
        if (afterSequence < 0) throw new IllegalArgumentException("The fetch cursor must not be negative");
        long now = now();
        var craft = heldBy(airshipId, controllerId, now);
        return craft.deliver(afterSequence > sequence ? 0 : afterSequence, now);
    }

    @Override
    public synchronized Command acknowledge(String controllerId, UUID airshipId, UUID commandId,
            Acknowledgement acknowledgement) {
        ShipControls.requireControllerId(controllerId);
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(acknowledgement, "acknowledgement");
        long now = now();
        return heldBy(airshipId, controllerId, now).acknowledge(controllerId, commandId, acknowledgement, now);
    }

    /** Forgets every manifest, queue and history, as when the map listener stops. Sequences keep rising. */
    public synchronized void clear() { crafts.clear(); }

    /** Returns the original command for a repeated request, or checks that a new one can be queued now. */
    private Command prepare(UUID airshipId, CommandRequest request) {
        long now = now();
        var craft = crafts.get(airshipId);
        if (craft != null) {
            craft.refresh(now);
            var original = craft.requested(request.requestId());
            if (original != null) {
                if (!original.control().equals(request.control()) || !original.action().equals(request.action())
                        || !Objects.equals(original.value(), request.value())) {
                    throw new Conflict(Reason.REQUEST_REUSED);
                }
                // Repeating a hold's request keeps it in force.
                return craft.renew(original, now);
            }
        }
        if (craft == null || !craft.live) throw new Conflict(Reason.NO_CONTROLLER);
        ShipControls.validate(craft.manifest, request);
        return null;
    }

    /** Flight targets must exist in the craft's current dimension. Coordinates need no lookup. */
    private void checkReferences(UUID airshipId, CommandRequest request) {
        switch (request.control()) {
            case ShipControls.FLIGHT_GOTO -> {
                if (request.value() instanceof Text waypoint
                        && !references.waypoint(dimension(airshipId), waypoint.value())) {
                    throw new Conflict(Reason.UNKNOWN_WAYPOINT);
                }
            }
            case ShipControls.FLIGHT_APPROACH -> {
                var start = (ApproachStart) request.value();
                var gates = references.approachGates(dimension(airshipId), start.approach());
                if (gates.isEmpty()) throw new Conflict(Reason.UNKNOWN_APPROACH);
                if (start.gate() >= gates.getAsInt()) throw new Conflict(Reason.UNKNOWN_GATE);
            }
            case ShipControls.FLIGHT_LAND -> {
                if (!references.zone(dimension(airshipId), ((Text) request.value()).value())) {
                    throw new Conflict(Reason.UNKNOWN_ZONE);
                }
            }
            default -> { }
        }
    }

    private String dimension(UUID airshipId) {
        if (!references.available()) throw new Conflict(Reason.NAVIGATION_UNAVAILABLE);
        return references.dimension(airshipId).orElseThrow(() -> new Conflict(Reason.UNKNOWN_DIMENSION));
    }

    private Craft heldBy(UUID airshipId, String controllerId, long now) {
        var craft = crafts.get(airshipId);
        if (craft != null) craft.refresh(now);
        if (craft == null || !craft.live) throw new Conflict(Reason.NO_CONTROLLER);
        if (!craft.controller.equals(controllerId)) throw new Conflict(Reason.HELD_BY_ANOTHER);
        return craft;
    }

    /** Reads the clock and, at most once a second, expires and drops idle crafts. Call with the lock held. */
    private long now() {
        long now = clock.getAsLong();
        if (now >= nextSweep) {
            nextSweep = now + SWEEP_INTERVAL_MILLIS;
            var iterator = crafts.values().iterator();
            while (iterator.hasNext()) {
                var craft = iterator.next();
                craft.refresh(now);
                if (!craft.live && now - craft.touchedAt >= IDLE_RETENTION_MILLIS) iterator.remove();
            }
        }
        return now;
    }

    private boolean evictOldestIdle() {
        Craft oldest = null;
        for (var craft : crafts.values()) {
            if (!craft.live && (oldest == null || craft.touchedAt < oldest.touchedAt)) oldest = craft;
        }
        if (oldest == null) return false;
        crafts.remove(oldest.id);
        return true;
    }

    private static List<Intent> intents(Manifest manifest) {
        return ShipControls.FLIGHT_INTENTS.stream().map(intent -> {
            String reason = manifest == null ? Reason.NO_CONTROLLER.message()
                    : manifest.supports(intent) ? manifest.unavailableReason(intent)
                    : Reason.UNSUPPORTED_INTENT.message();
            return new Intent(intent, ShipControls.intentActions(intent), reason == null, reason);
        }).toList();
    }

    private static Command update(Command command, String status, String message, Long fetchedAt, Long acknowledgedAt) {
        return new Command(command.commandId(), command.airshipId(), command.sequence(), command.requestId(),
                command.controller(), command.control(), command.action(), command.value(), status, message,
                command.issuedAt(), command.expiresAt(), fetchedAt, acknowledgedAt);
    }

    private static Command withStatus(Command command, String status) {
        return update(command, status, command.message(), command.fetchedAt(), command.acknowledgedAt());
    }

    /** One craft's hold, queue and history. Guarded by the relay's lock. */
    private final class Craft {
        private final UUID id;
        // Commands in sequence order: every unfinished command plus the most recent others.
        private final LinkedHashMap<UUID, Command> commands = new LinkedHashMap<>();
        // Pad holds in force, by command, with the time each lapses unless renewed.
        private final Map<UUID, Long> held = new HashMap<>();
        private String controller;
        private Manifest manifest;
        private boolean live;
        private long acquiredAt;
        private long publishedAt;
        private long expiresAt;
        private long touchedAt;

        private Craft(UUID id) { this.id = id; }

        /** Ends an expired hold and expires overdue commands. */
        void refresh(long now) {
            if (live && now >= expiresAt) end(expiresAt);
            for (var entry : commands.entrySet()) {
                var command = entry.getValue();
                Long until = held.get(command.commandId());
                if (until != null && command.pending() && now >= until) {
                    // Nobody renewed the hold. A controller that started it sees it leave the delivery and stops.
                    entry.setValue(command.queued() ? withStatus(command, EXPIRED)
                            : update(command, COMPLETED, "Hold ended.", command.fetchedAt(), until));
                } else if (command.queued() && now >= command.expiresAt()) {
                    entry.setValue(withStatus(command, EXPIRED));
                }
            }
            held.keySet().removeIf(commandId -> {
                var command = commands.get(commandId);
                return command == null || !command.pending();
            });
        }

        /** Keeps a pending hold in force for another hold period. Any other repeated request is returned as it is. */
        Command renew(Command original, long now) {
            if (held.containsKey(original.commandId()) && original.pending() && live
                    && manifest.control(original.control()).orElse(null) instanceof ShipControls.Pad pad) {
                held.put(original.commandId(), now + pad.holdMillis());
                touchedAt = now;
            }
            return original;
        }

        /** Ends the pad's holds because a newer pad command takes their place. */
        private void endHolds(String control, long now) {
            for (var entry : commands.entrySet()) {
                var command = entry.getValue();
                if (!held.containsKey(command.commandId()) || !command.control().equals(control) || !command.pending()) {
                    continue;
                }
                entry.setValue(command.fetchedAt() == null ? withStatus(command, SUPERSEDED)
                        : update(command, COMPLETED, "Released.", command.fetchedAt(), now));
                held.remove(command.commandId());
            }
        }

        Hold publish(String controllerId, Manifest manifest, long now) {
            if (live && !controller.equals(controllerId)) throw new Conflict(Reason.HELD_BY_ANOTHER);
            boolean acquired = !live;
            if (acquired) {
                controller = controllerId;
                acquiredAt = now;
                live = true;
            }
            this.manifest = manifest;
            publishedAt = now;
            expiresAt = now + manifest.ttlSeconds() * 1000L;
            touchedAt = now;
            return new Hold(id, controller, manifest.label(), acquired, acquiredAt, publishedAt, expiresAt,
                    manifest.ttlSeconds());
        }

        boolean release(String controllerId, long now) {
            if (!live) return false;
            if (!controller.equals(controllerId)) throw new Conflict(Reason.HELD_BY_ANOTHER);
            end(now);
            return true;
        }

        /** The controller is gone, so its unfinished commands will not be carried out or reported. */
        private void end(long at) {
            live = false;
            expiresAt = at;
            touchedAt = at;
            commands.replaceAll((commandId, command) -> command.pending() ? withStatus(command, EXPIRED) : command);
            held.clear();
        }

        Command requested(UUID requestId) {
            for (var command : commands.values()) {
                if (command.requestId().equals(requestId)) return command;
            }
            return null;
        }

        /** A new set replaces the same control's queued commands that no controller has fetched. */
        Command enqueue(CommandRequest request, long now) {
            var pad = manifest.control(request.control()).orElse(null) instanceof ShipControls.Pad declared
                    ? declared : null;
            if (pad != null) endHolds(request.control(), now);
            boolean replaces = SET.equals(request.action()) || pad != null;
            int pending = 0;
            int replaced = 0;
            for (var command : commands.values()) {
                if (!command.pending()) continue;
                pending++;
                if (replaces && replaceable(command, request.control())) replaced++;
            }
            if (pending - replaced >= MAX_PENDING) throw new Conflict(Reason.QUEUE_FULL);
            if (replaces) {
                commands.replaceAll((commandId, command) -> replaceable(command, request.control())
                        ? withStatus(command, SUPERSEDED) : command);
            }
            var command = new Command(UUID.randomUUID(), id, ++sequence, request.requestId(), controller,
                    request.control(), request.action(), request.value(), QUEUED, null, now,
                    now + COMMAND_TIMEOUT_MILLIS, null, null);
            commands.put(command.commandId(), command);
            if (pad != null && HOLD.equals(request.action())) held.put(command.commandId(), now + pad.holdMillis());
            touchedAt = now;
            prune();
            return command;
        }

        private static boolean replaceable(Command command, String control) {
            return command.queued() && command.fetchedAt() == null && command.control().equals(control);
        }

        Delivery deliver(long after, long now) {
            var delivered = new ArrayList<Command>();
            long cursor = after;
            for (var entry : commands.entrySet()) {
                var command = entry.getValue();
                if (!command.queued() || command.sequence() <= after) continue;
                if (command.fetchedAt() == null) {
                    command = update(command, QUEUED, null, now, null);
                    entry.setValue(command);
                }
                delivered.add(command);
                cursor = Math.max(cursor, command.sequence());
            }
            var holds = new ArrayList<ActiveHold>();
            for (var command : commands.values()) {
                Long until = held.get(command.commandId());
                if (until != null && command.pending() && command.value() instanceof Text direction) {
                    holds.add(new ActiveHold(command.commandId(), command.control(), direction.value(), until - now));
                }
            }
            touchedAt = now;
            return new Delivery(id, after, cursor, delivered, holds);
        }

        Command acknowledge(String controllerId, UUID commandId, Acknowledgement acknowledgement, long now) {
            var command = commands.get(commandId);
            if (command == null || !command.controller().equals(controllerId)) throw new Conflict(Reason.UNKNOWN_COMMAND);
            String next = acknowledgement.status();
            switch (command.status()) {
                case EXPIRED -> throw new Conflict(Reason.COMMAND_EXPIRED);
                case SUPERSEDED -> throw new Conflict(Reason.COMMAND_SUPERSEDED);
                case QUEUED -> { }
                // An accepted command can report progress, then complete or fail.
                case ACCEPTED -> {
                    if (ShipControls.REJECTED.equals(next)) throw new Conflict(Reason.COMMAND_FINISHED);
                }
                default -> {
                    // A final status is kept. Repeating the same report is harmless.
                    if (next.equals(command.status()) && Objects.equals(acknowledgement.message(), command.message())) {
                        return command;
                    }
                    throw new Conflict(Reason.COMMAND_FINISHED);
                }
            }
            var updated = update(command, next, acknowledgement.message(), command.fetchedAt(), now);
            commands.put(commandId, updated);
            if (!updated.pending()) held.remove(commandId);
            touchedAt = now;
            prune();
            return updated;
        }

        /** Keeps every unfinished command and the most recent others. */
        private void prune() {
            int excess = commands.size() - MAX_HISTORY;
            var iterator = commands.values().iterator();
            while (excess > 0 && iterator.hasNext()) {
                if (!iterator.next().pending()) iterator.remove();
                excess--;
            }
        }

        Status status(String dimension, boolean canCommand) {
            var holder = new ShipControls.Controller(controller, manifest.label(), acquiredAt, publishedAt, expiresAt,
                    manifest.ttlSeconds());
            int pending = (int) commands.values().stream().filter(Command::pending).count();
            var history = new ArrayList<>(commands.values());
            var recent = history.subList(Math.max(0, history.size() - MAX_HISTORY), history.size());
            return new Status(id, dimension, live ? CONNECTED : DISCONNECTED, holder,
                    live ? manifest.flight() : List.of(), live ? intents(manifest) : UNAVAILABLE_INTENTS,
                    live ? manifest.controls() : List.of(), pending, recent, canCommand,
                    live ? manifest.status() : null, live ? manifest.readouts() : List.of(),
                    live ? manifest.unavailable() : Map.of());
        }
    }
}
