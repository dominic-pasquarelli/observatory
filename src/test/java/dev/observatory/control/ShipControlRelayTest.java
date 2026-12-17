package dev.observatory.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.ShipControls;
import dev.observatory.api.ShipControls.Acknowledgement;
import dev.observatory.api.ShipControls.ApproachStart;
import dev.observatory.api.ShipControls.CommandRequest;
import dev.observatory.api.ShipControls.Conflict;
import dev.observatory.api.ShipControls.Manifest;
import dev.observatory.api.ShipControls.Point;
import dev.observatory.api.ShipControls.Reason;
import dev.observatory.api.ShipControls.Value;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ShipControlRelayTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final UUID SHIP = UUID.fromString("8ff26128-4042-4a65-af17-7ab6b69f7b7c");
    private static final Manifest BRIDGE = new Manifest("Bridge computer", 10,
            List.of(ShipControls.FLIGHT_VERTICAL, ShipControls.FLIGHT_GOTO, ShipControls.FLIGHT_APPROACH,
                    ShipControls.FLIGHT_LAND, ShipControls.FLIGHT_STOP),
            List.of(new ShipControls.Toggle("generator", "Generator", false),
                    new ShipControls.Button("horn", "Horn"),
                    new ShipControls.Range("lift", "Lift", 0, 15, 1.0, null, 0),
                    new ShipControls.Winch("cargo", "Cargo winch", 0, 32, "blocks", 4, ShipControls.STOPPED)));

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final Map<UUID, String> dimensions = new ConcurrentHashMap<>(Map.of(SHIP, OVERWORLD));
    private final FakeNavigation navigation = new FakeNavigation();
    private final ShipControlRelay relay = new ShipControlRelay(navigation, clock::get);

    @Test
    void oneControllerHoldsACraftUntilItsManifestExpiresOrIsReleased() {
        var first = relay.publish("bridge", SHIP, BRIDGE);
        assertTrue(first.acquired());
        assertEquals(clock.get() + 10_000, first.expiresAt());
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.publish("autopilot", SHIP, BRIDGE)));
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.release("autopilot", SHIP)));

        var started = relay.send(SHIP, set("cargo", Value.of(30)));
        relay.acknowledge("bridge", SHIP, started.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));
        clock.addAndGet(9_999);
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.publish("autopilot", SHIP, BRIDGE)));
        var queued = relay.send(SHIP, press("horn"));
        clock.addAndGet(1);
        // The manifest lapsed: its controller lost the craft and will neither act on nor report its commands.
        var status = relay.status(SHIP);
        assertEquals(ShipControls.DISCONNECTED, status.state());
        assertTrue(status.controls().isEmpty());
        assertFalse(status.intents().stream().anyMatch(ShipControls.Intent::enabled));
        assertEquals(0, status.pendingCount());
        assertEquals(ShipControls.EXPIRED, only(status.history(), queued.commandId()).status());
        assertEquals(ShipControls.EXPIRED, only(status.history(), started.commandId()).status());
        assertEquals(Reason.NO_CONTROLLER, reason(() -> relay.send(SHIP, press("horn"))));

        var takeover = relay.publish("autopilot", SHIP, BRIDGE);
        assertTrue(takeover.acquired());
        assertEquals("autopilot", relay.status(SHIP).controller().id());
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.fetch("bridge", SHIP, 0)));
        assertTrue(relay.release("autopilot", SHIP));
        assertFalse(relay.release("autopilot", SHIP));
        assertTrue(relay.publish("bridge", SHIP, BRIDGE).acquired());
    }

    @Test
    void heartbeatRenewsTheHoldAndReportedValues() {
        relay.publish("bridge", SHIP, BRIDGE);
        for (int beat = 0; beat < 5; beat++) {
            clock.addAndGet(8_000);
            var renewed = relay.publish("bridge", SHIP, withGenerator(beat % 2 == 0));
            assertFalse(renewed.acquired());
        }
        var status = relay.status(SHIP);
        assertEquals(ShipControls.CONNECTED, status.state());
        assertEquals(new ShipControls.Toggle("generator", "Generator", true), status.controls().getFirst());
        assertEquals(1_000_000, status.controller().acquiredAt());
    }

    @Test
    void controllersOnlyFetchAndAcknowledgeTheirOwnQueue() {
        assertEquals(Reason.NO_CONTROLLER, reason(() -> relay.fetch("bridge", SHIP, 0)));
        relay.publish("bridge", SHIP, BRIDGE);
        var command = relay.send(SHIP, set("generator", Value.of(true)));
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.fetch("intruder", SHIP, 0)));
        assertEquals(Reason.HELD_BY_ANOTHER, reason(() -> relay.acknowledge("intruder", SHIP, command.commandId(),
                new Acknowledgement(ShipControls.COMPLETED, null))));
        assertEquals(Reason.UNKNOWN_COMMAND, reason(() -> relay.acknowledge("bridge", SHIP, UUID.randomUUID(),
                new Acknowledgement(ShipControls.COMPLETED, null))));

        var delivery = relay.fetch("bridge", SHIP, 0);
        assertEquals(List.of(command.commandId()), ids(delivery.commands()));
        assertEquals(command.sequence(), delivery.cursor());
        assertTrue(relay.fetch("bridge", SHIP, delivery.cursor()).commands().isEmpty());
        // Unacknowledged commands are fetched again from the start of the queue.
        assertEquals(1, relay.fetch("bridge", SHIP, 0).commands().size());
    }

    @Test
    void newerSetReplacesOnlyUnfetchedCommandsForTheSameControl() {
        relay.publish("bridge", SHIP, BRIDGE);
        var low = relay.send(SHIP, set("lift", Value.of(3)));
        var horn = relay.send(SHIP, press("horn"));
        var high = relay.send(SHIP, set("lift", Value.of(9)));
        assertEquals(ShipControls.SUPERSEDED, find(low.commandId()).status());
        assertEquals(Reason.COMMAND_SUPERSEDED, reason(() -> relay.acknowledge("bridge", SHIP, low.commandId(),
                new Acknowledgement(ShipControls.ACCEPTED, null))));
        assertEquals(List.of(horn.commandId(), high.commandId()), ids(relay.fetch("bridge", SHIP, 0).commands()));

        // Once fetched, the controller may already be acting on it.
        var higher = relay.send(SHIP, set("lift", Value.of(12)));
        assertEquals(ShipControls.QUEUED, find(high.commandId()).status());
        // Winch motions are replaced by a later length target, and other controls are untouched.
        var extend = relay.send(SHIP, new CommandRequest(UUID.randomUUID(), "cargo", ShipControls.EXTEND, null));
        relay.send(SHIP, set("cargo", Value.of(10)));
        assertEquals(ShipControls.SUPERSEDED, find(extend.commandId()).status());
        assertEquals(ShipControls.QUEUED, find(higher.commandId()).status());
        // A press never replaces anything.
        relay.send(SHIP, press("horn"));
        assertEquals(ShipControls.QUEUED, find(horn.commandId()).status());
    }

    @Test
    void requestIdMakesSendingIdempotent() {
        relay.publish("bridge", SHIP, BRIDGE);
        var request = set("lift", Value.of(4));
        var original = relay.send(SHIP, request);
        var repeated = relay.send(SHIP, request);
        assertEquals(original, repeated);
        assertEquals(1, relay.status(SHIP).pendingCount());
        assertEquals(Reason.REQUEST_REUSED, reason(() -> relay.send(SHIP,
                new CommandRequest(request.requestId(), "lift", ShipControls.SET, Value.of(5)))));

        // A repeat reports the current status, even after the controller has gone.
        relay.acknowledge("bridge", SHIP, original.commandId(), new Acknowledgement(ShipControls.COMPLETED, "Lift 4"));
        relay.release("bridge", SHIP);
        var later = relay.send(SHIP, request);
        assertEquals(original.commandId(), later.commandId());
        assertEquals(ShipControls.COMPLETED, later.status());
        assertEquals("Lift 4", later.message());
    }

    @Test
    void pendingCommandsAreCappedAndExpireAfterTenSeconds() {
        relay.publish("bridge", SHIP, new Manifest("Bridge", 120, BRIDGE.flight(), BRIDGE.controls()));
        var first = relay.send(SHIP, press("horn"));
        for (int index = 1; index < ShipControls.MAX_PENDING; index++) relay.send(SHIP, press("horn"));
        assertEquals(Reason.QUEUE_FULL, reason(() -> relay.send(SHIP, press("horn"))));
        assertEquals(Reason.QUEUE_FULL, reason(() -> relay.send(SHIP, set("lift", Value.of(1)))));
        // Accepted work is still unfinished and keeps its slot until the outcome is reported.
        relay.acknowledge("bridge", SHIP, first.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));
        assertEquals(Reason.QUEUE_FULL, reason(() -> relay.send(SHIP, press("horn"))));
        relay.acknowledge("bridge", SHIP, first.commandId(), new Acknowledgement(ShipControls.COMPLETED, null));
        relay.send(SHIP, set("lift", Value.of(1)));
        // Replacing an unfetched set frees its own slot, so a slider never fills the queue by itself.
        relay.send(SHIP, set("lift", Value.of(2)));
        assertEquals(ShipControls.MAX_PENDING, relay.status(SHIP).pendingCount());

        clock.addAndGet(ShipControls.COMMAND_TIMEOUT_MILLIS - 1);
        var second = relay.fetch("bridge", SHIP, 0).commands().getFirst();
        clock.addAndGet(1);
        assertTrue(relay.fetch("bridge", SHIP, 0).commands().isEmpty());
        assertEquals(0, relay.status(SHIP).pendingCount());
        assertEquals(Reason.COMMAND_EXPIRED, reason(() -> relay.acknowledge("bridge", SHIP, second.commandId(),
                new Acknowledgement(ShipControls.COMPLETED, null))));

        // Once accepted, a command no longer has the ten-second deadline.
        var slow = relay.send(SHIP, set("cargo", Value.of(32)));
        relay.acknowledge("bridge", SHIP, slow.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));
        clock.addAndGet(60_000);
        assertEquals(ShipControls.COMPLETED, relay.acknowledge("bridge", SHIP, slow.commandId(),
                new Acknowledgement(ShipControls.COMPLETED, null)).status());
    }

    @Test
    void historyKeepsThe32MostRecentCommands() {
        relay.publish("bridge", SHIP, BRIDGE);
        var sent = new ArrayList<ShipControls.Command>();
        for (int index = 0; index < 40; index++) {
            var command = relay.send(SHIP, press("horn"));
            relay.acknowledge("bridge", SHIP, command.commandId(), new Acknowledgement(ShipControls.COMPLETED, null));
            sent.add(command);
        }
        var history = relay.status(SHIP).history();
        assertEquals(ShipControls.MAX_HISTORY, history.size());
        assertEquals(ids(sent.subList(8, 40)), ids(history));
        assertTrue(history.stream().allMatch(command -> ShipControls.COMPLETED.equals(command.status())));
        // A command that left the history can no longer be acknowledged or replayed.
        assertEquals(Reason.UNKNOWN_COMMAND, reason(() -> relay.acknowledge("bridge", SHIP, sent.getFirst().commandId(),
                new Acknowledgement(ShipControls.COMPLETED, null))));
    }

    @Test
    void acknowledgementsMoveForwardOnly() {
        relay.publish("bridge", SHIP, BRIDGE);
        var command = relay.send(SHIP, set("cargo", Value.of(20)));
        var accepted = relay.acknowledge("bridge", SHIP, command.commandId(),
                new Acknowledgement(ShipControls.ACCEPTED, "Extending"));
        assertEquals(clock.get(), accepted.acknowledgedAt());
        // Past the ten-second deadline, while heartbeats keep the hold.
        for (int beat = 0; beat < 2; beat++) {
            clock.addAndGet(8_000);
            relay.publish("bridge", SHIP, BRIDGE);
        }
        assertEquals("At 12 blocks", relay.acknowledge("bridge", SHIP, command.commandId(),
                new Acknowledgement(ShipControls.ACCEPTED, "At 12 blocks")).message());
        assertEquals(Reason.COMMAND_FINISHED, reason(() -> relay.acknowledge("bridge", SHIP, command.commandId(),
                new Acknowledgement(ShipControls.REJECTED, null))));
        var done = new Acknowledgement(ShipControls.COMPLETED, "At 20 blocks");
        var completed = relay.acknowledge("bridge", SHIP, command.commandId(), done);
        assertEquals(completed, relay.acknowledge("bridge", SHIP, command.commandId(), done));
        assertEquals(Reason.COMMAND_FINISHED, reason(() -> relay.acknowledge("bridge", SHIP, command.commandId(),
                new Acknowledgement(ShipControls.FAILED, null))));
    }

    @Test
    void navigationReferencesMustExistInTheCraftsDimension() {
        relay.publish("bridge", SHIP, BRIDGE);
        navigation.waypoints.add(OVERWORLD + "/dock");
        navigation.waypoints.add("minecraft:the_nether/portal");
        navigation.approaches.put(OVERWORLD + "/harbor", 3);
        navigation.zones.add(OVERWORLD + "/pad");

        relay.send(SHIP, set(ShipControls.FLIGHT_GOTO, Value.of("dock")));
        relay.send(SHIP, set(ShipControls.FLIGHT_APPROACH, new ApproachStart("harbor", 2)));
        relay.send(SHIP, set(ShipControls.FLIGHT_LAND, Value.of("pad")));
        assertEquals(Reason.UNKNOWN_WAYPOINT, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_GOTO, Value.of("portal")))));
        assertEquals(Reason.UNKNOWN_APPROACH, reason(() -> relay.send(SHIP,
                set(ShipControls.FLIGHT_APPROACH, new ApproachStart("canal", 0)))));
        assertEquals(Reason.UNKNOWN_GATE, reason(() -> relay.send(SHIP,
                set(ShipControls.FLIGHT_APPROACH, new ApproachStart("harbor", 3)))));
        assertEquals(Reason.UNKNOWN_ZONE, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_LAND, Value.of("roof")))));

        // The craft left telemetry: only coordinate targets can still be checked.
        dimensions.remove(SHIP);
        assertEquals(Reason.UNKNOWN_DIMENSION, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_GOTO, Value.of("dock")))));
        relay.send(SHIP, set(ShipControls.FLIGHT_GOTO, new Point(10, 80, -20)));
        relay.send(SHIP, set(ShipControls.FLIGHT_VERTICAL, Value.of(-2.5)));
        assertNull(relay.status(SHIP).dimension());

        dimensions.put(SHIP, "minecraft:the_nether");
        relay.send(SHIP, set(ShipControls.FLIGHT_GOTO, Value.of("portal")));
        assertEquals(Reason.UNKNOWN_ZONE, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_LAND, Value.of("pad")))));
        navigation.available = false;
        assertEquals(Reason.NAVIGATION_UNAVAILABLE, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_LAND, Value.of("pad")))));
        // Without a controller, that is the reason, before any navigation lookup.
        relay.release("bridge", SHIP);
        assertEquals(Reason.NO_CONTROLLER, reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_LAND, Value.of("pad")))));
    }

    @Test
    void trackedCraftsAreBoundedAndIdleHistoryIsDropped() {
        var ships = new ArrayList<UUID>();
        for (int index = 0; index < ShipControlRelay.MAX_AIRSHIPS; index++) {
            var ship = UUID.randomUUID();
            relay.publish("fleet", ship, BRIDGE);
            ships.add(ship);
        }
        var latecomer = UUID.randomUUID();
        assertEquals(Reason.TOO_MANY_AIRSHIPS, reason(() -> relay.publish("fleet", latecomer, BRIDGE)));
        relay.release("fleet", ships.get(5));
        relay.publish("fleet", latecomer, BRIDGE);
        assertEquals(ShipControls.NONE, relay.status(ships.get(5)).state());

        relay.release("fleet", ships.get(6));
        clock.addAndGet(ShipControlRelay.IDLE_RETENTION_MILLIS - 1);
        assertEquals(ShipControls.DISCONNECTED, relay.status(ships.get(6)).state());
        clock.addAndGet(1_001);
        assertEquals(ShipControls.NONE, relay.status(ships.get(6)).state());
        // A lapsed hold keeps its history for the same time after it expired.
        assertEquals(ShipControls.DISCONNECTED, relay.status(ships.get(7)).state());
        clock.addAndGet(10_000);
        assertEquals(ShipControls.NONE, relay.status(ships.get(7)).state());
    }

    @Test
    void fetchCursorStaysValidAcrossClearAndResetsWhenAhead() {
        relay.publish("bridge", SHIP, BRIDGE);
        var before = relay.send(SHIP, press("horn"));
        relay.clear();
        assertEquals(ShipControls.NONE, relay.status(SHIP).state());
        relay.publish("bridge", SHIP, BRIDGE);
        var after = relay.send(SHIP, press("horn"));
        assertTrue(after.sequence() > before.sequence());
        assertEquals(List.of(after.commandId()), ids(relay.fetch("bridge", SHIP, before.sequence()).commands()));

        // A cursor from an earlier server session is ahead of every sequence here and reads as zero.
        var restarted = new ShipControlRelay(navigation, clock::get);
        restarted.publish("bridge", SHIP, BRIDGE);
        var fresh = restarted.send(SHIP, press("horn"));
        var delivery = restarted.fetch("bridge", SHIP, after.sequence() + 1_000);
        assertEquals(0, delivery.after());
        assertEquals(List.of(fresh.commandId()), ids(delivery.commands()));
        assertEquals(fresh.sequence(), delivery.cursor());
    }

    @Test
    void parallelSendsAndAcknowledgementsStayConsistent() throws Exception {
        relay.publish("bridge", SHIP, new Manifest("Bridge", 120, List.of(), List.of(new ShipControls.Button("horn", "Horn"))));
        int senders = 4;
        int perSender = ShipControls.MAX_PENDING / senders;
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(senders + 2);
        try {
            var sends = new ArrayList<Future<List<ShipControls.Command>>>();
            for (int sender = 0; sender < senders; sender++) {
                sends.add(pool.submit(() -> {
                    start.await();
                    var mine = new ArrayList<ShipControls.Command>();
                    for (int index = 0; index < perSender; index++) mine.add(relay.send(SHIP, press("horn")));
                    return mine;
                }));
            }
            var acknowledged = ConcurrentHashMap.<UUID>newKeySet();
            var controller = pool.submit(() -> {
                start.await();
                long cursor = 0;
                while (acknowledged.size() < senders * perSender && !Thread.currentThread().isInterrupted()) {
                    var delivery = relay.fetch("bridge", SHIP, cursor);
                    cursor = delivery.cursor();
                    for (var command : delivery.commands()) {
                        relay.acknowledge("bridge", SHIP, command.commandId(),
                                new Acknowledgement(ShipControls.COMPLETED, null));
                        acknowledged.add(command.commandId());
                    }
                }
                return cursor;
            });
            var reader = pool.submit(() -> {
                start.await();
                for (int read = 0; read < 200; read++) {
                    var status = relay.status(SHIP, false);
                    assertTrue(status.pendingCount() <= ShipControls.MAX_PENDING);
                    assertTrue(status.history().size() <= ShipControls.MAX_HISTORY);
                }
                return null;
            });
            start.countDown();
            var sequences = new HashSet<Long>();
            for (var future : sends) {
                for (var command : future.get(10, TimeUnit.SECONDS)) assertTrue(sequences.add(command.sequence()));
            }
            assertEquals(senders * perSender, sequences.size());
            controller.get(10, TimeUnit.SECONDS);
            reader.get(10, TimeUnit.SECONDS);
            var status = relay.status(SHIP);
            assertEquals(0, status.pendingCount());
            assertEquals(ShipControls.MAX_HISTORY, status.history().size());
            assertTrue(status.history().stream().allMatch(command -> ShipControls.COMPLETED.equals(command.status())));
        } finally {
            pool.shutdownNow();
        }
    }

    private static final ShipControls.Pad DRIVE = new ShipControls.Pad("drive", "Drive", null, false, null,
            List.of("forward", "reverse", "left", "right"), ShipControls.NEUTRAL, 1_500, true);

    private static Manifest pilot(Map<String, String> unavailable) {
        return new Manifest("Pilot", 30, List.of(ShipControls.FLIGHT_ALTITUDE), List.of(DRIVE), "Ready",
                List.of(new ShipControls.Readout("fuel", "Fuel", null, Value.of(62), "%", ShipControls.TONE_GOOD)),
                unavailable);
    }

    private static CommandRequest pad(String action, String direction) {
        return new CommandRequest(UUID.randomUUID(), "drive", action, direction == null ? null : Value.of(direction));
    }

    @Test
    void aPadHoldLastsOnlyWhileItIsRenewed() {
        relay.publish("bridge", SHIP, pilot(Map.of()));
        var request = pad(ShipControls.HOLD, "forward");
        var hold = relay.send(SHIP, request);
        var delivery = relay.fetch("bridge", SHIP, 0);
        assertEquals(List.of(hold.commandId()), ids(delivery.commands()));
        assertEquals(1, delivery.holds().size());
        assertEquals("forward", delivery.holds().get(0).value());
        assertEquals(1_500, delivery.holds().get(0).remainingMillis());
        relay.acknowledge("bridge", SHIP, hold.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));

        // Each repeat of the same request keeps the hold in force without queuing anything new.
        for (int i = 0; i < 5; i++) {
            clock.addAndGet(1_000);
            assertEquals(hold.commandId(), relay.send(SHIP, request).commandId());
            var listed = relay.fetch("bridge", SHIP, delivery.cursor());
            assertTrue(listed.commands().isEmpty());
            assertEquals(1_500, listed.holds().get(0).remainingMillis());
        }
        assertEquals(1, relay.status(SHIP).history().size());

        // Without a renewal the relay ends it, and the controller no longer sees it.
        clock.addAndGet(1_500);
        assertTrue(relay.fetch("bridge", SHIP, delivery.cursor()).holds().isEmpty());
        var ended = find(hold.commandId());
        assertEquals(ShipControls.COMPLETED, ended.status());
        assertEquals("Hold ended.", ended.message());
        // A late renewal does not revive it.
        assertEquals(ShipControls.COMPLETED, relay.send(SHIP, request).status());
        assertTrue(relay.fetch("bridge", SHIP, delivery.cursor()).holds().isEmpty());
    }

    @Test
    void aReleaseOrANewerPadCommandEndsTheHoldAtOnce() {
        relay.publish("bridge", SHIP, pilot(Map.of()));
        var forward = relay.send(SHIP, pad(ShipControls.HOLD, "forward"));
        relay.fetch("bridge", SHIP, 0);
        relay.acknowledge("bridge", SHIP, forward.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));
        var left = relay.send(SHIP, pad(ShipControls.HOLD, "left"));
        assertEquals(ShipControls.COMPLETED, find(forward.commandId()).status());
        // The second hold was never fetched, so the release replaces it and is the only thing delivered.
        var release = relay.send(SHIP, pad(ShipControls.RELEASE, null));
        assertEquals(ShipControls.SUPERSEDED, find(left.commandId()).status());
        var delivery = relay.fetch("bridge", SHIP, 0);
        assertEquals(List.of(release.commandId()), ids(delivery.commands()));
        assertTrue(delivery.holds().isEmpty());

        // A latch stays until changed and is no hold.
        relay.send(SHIP, new CommandRequest(UUID.randomUUID(), "drive", ShipControls.SET, Value.of("reverse")));
        assertTrue(relay.fetch("bridge", SHIP, 0).holds().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> relay.send(SHIP, pad(ShipControls.HOLD, "up")));
        assertThrows(IllegalArgumentException.class, () -> relay.send(SHIP, pad(ShipControls.HOLD, "neutral")));
    }

    @Test
    void aControllerThatFailsAHoldEndsIt() {
        relay.publish("bridge", SHIP, pilot(Map.of()));
        var request = pad(ShipControls.HOLD, "forward");
        var hold = relay.send(SHIP, request);
        relay.fetch("bridge", SHIP, 0);
        relay.acknowledge("bridge", SHIP, hold.commandId(), new Acknowledgement(ShipControls.ACCEPTED, null));
        relay.acknowledge("bridge", SHIP, hold.commandId(), new Acknowledgement(ShipControls.FAILED, "The pilot took over."));
        assertEquals(ShipControls.FAILED, relay.send(SHIP, request).status());
        assertTrue(relay.fetch("bridge", SHIP, 0).holds().isEmpty());
    }

    @Test
    void unavailableControlsRefuseCommandsButNeverARelease() {
        relay.publish("bridge", SHIP, pilot(Map.of("drive", "The pilot has the helm.",
                ShipControls.FLIGHT_ALTITUDE, "On the ground.")));
        assertEquals(Reason.CONTROL_UNAVAILABLE, reason(() -> relay.send(SHIP, pad(ShipControls.HOLD, "forward"))));
        assertEquals(Reason.CONTROL_UNAVAILABLE,
                reason(() -> relay.send(SHIP, set(ShipControls.FLIGHT_ALTITUDE, Value.of(90)))));
        relay.send(SHIP, pad(ShipControls.RELEASE, null));
        var status = relay.status(SHIP);
        assertEquals("Ready", status.status());
        assertEquals("fuel", status.readouts().get(0).id());
        assertEquals("The pilot has the helm.", status.unavailable().get("drive"));
        var altitude = status.intents().stream().filter(intent -> intent.id().equals(ShipControls.FLIGHT_ALTITUDE))
                .findFirst().orElseThrow();
        assertFalse(altitude.enabled());
        assertEquals("On the ground.", altitude.reason());
        assertThrows(IllegalArgumentException.class, () -> pilot(Map.of("horn", "Not declared.")));
    }

    private Manifest withGenerator(boolean on) {
        var controls = new ArrayList<>(BRIDGE.controls());
        controls.set(0, new ShipControls.Toggle("generator", "Generator", on));
        return new Manifest(BRIDGE.label(), BRIDGE.ttlSeconds(), BRIDGE.flight(), controls);
    }

    private ShipControls.Command find(UUID commandId) { return only(relay.status(SHIP).history(), commandId); }

    private static ShipControls.Command only(List<ShipControls.Command> commands, UUID commandId) {
        return commands.stream().filter(command -> command.commandId().equals(commandId)).findFirst().orElseThrow();
    }

    private static List<UUID> ids(List<ShipControls.Command> commands) {
        return commands.stream().map(ShipControls.Command::commandId).toList();
    }

    private static CommandRequest set(String control, Value value) {
        return new CommandRequest(UUID.randomUUID(), control, ShipControls.SET, value);
    }

    private static CommandRequest press(String control) {
        return new CommandRequest(UUID.randomUUID(), control, ShipControls.PRESS, null);
    }

    private static Reason reason(Runnable action) {
        return assertThrows(Conflict.class, action::run).reason();
    }

    /** Saved navigation keyed by "dimension/id". */
    private final class FakeNavigation implements NavigationReferences {
        final Set<String> waypoints = ConcurrentHashMap.newKeySet();
        final Map<String, Integer> approaches = new ConcurrentHashMap<>();
        final Set<String> zones = ConcurrentHashMap.newKeySet();
        volatile boolean available = true;

        @Override public Optional<String> dimension(UUID airshipId) { return Optional.ofNullable(dimensions.get(airshipId)); }
        @Override public boolean available() { return available; }
        @Override public boolean waypoint(String dimension, String id) { return waypoints.contains(dimension + "/" + id); }

        @Override
        public OptionalInt approachGates(String dimension, String id) {
            Integer gates = approaches.get(dimension + "/" + id);
            return gates == null ? OptionalInt.empty() : OptionalInt.of(gates);
        }

        @Override public boolean zone(String dimension, String id) { return zones.contains(dimension + "/" + id); }
    }
}
