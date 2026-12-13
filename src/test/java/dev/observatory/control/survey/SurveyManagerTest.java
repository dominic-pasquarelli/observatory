package dev.observatory.control.survey;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Area;
import dev.observatory.api.AreaSurveys.Reason;
import dev.observatory.api.AreaSurveys.Refused;
import dev.observatory.api.ShipControls;
import dev.observatory.api.ShipControls.Manifest;
import dev.observatory.control.NavigationReferences;
import dev.observatory.control.ShipControlRelay;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SurveyManagerTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final UUID SHIP = UUID.fromString("8ff26128-4042-4a65-af17-7ab6b69f7b7c");
    private static final Manifest AUTOPILOT = new Manifest("Autopilot", 30,
            List.of(ShipControls.FLIGHT_GOTO, ShipControls.FLIGHT_HOLD, ShipControls.FLIGHT_STOP), List.of());
    private static final AreaSurveys.Request REQUEST = new AreaSurveys.Request(Area.of(0, 0, 255, 255), 150, 64);
    private static final List<SurveyManager.PlayerView> ABOARD =
            List.of(new SurveyManager.PlayerView(OVERWORLD, 0, 120, 0, 10));

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final AtomicReference<AirshipTelemetry.Snapshot> telemetry = new AtomicReference<>();
    private final AtomicReference<SurveyManager.ChunkCoverage> coverage = new AtomicReference<>(coverage(Set.of()));
    private final ShipControlRelay relay = new ShipControlRelay(
            NavigationReferences.of(Optional::empty, () -> Optional.ofNullable(telemetry.get())), clock::get);
    private final SurveyManager manager = new SurveyManager(relay, new SurveyManager.Sources() {
        @Override public Optional<AirshipTelemetry.Snapshot> telemetry() { return Optional.ofNullable(telemetry.get()); }

        @Override public SurveyManager.ChunkCoverage coverage() { return coverage.get(); }
    }, clock::get);

    @Test
    void startNeedsTelemetryTheMapAndAControllerThatTakesGoTo() {
        assertEquals(Reason.NO_TELEMETRY, refusal(() -> manager.start(SHIP, REQUEST)));
        at(0, 120, 0);
        assertEquals(Reason.NO_CONTROLLER, refusal(() -> manager.start(SHIP, REQUEST)));
        relay.publish("autopilot", SHIP, new Manifest("Bridge", 30, List.of(ShipControls.FLIGHT_VERTICAL), List.of()));
        assertEquals(Reason.NO_GOTO, refusal(() -> manager.start(SHIP, REQUEST)));
        relay.publish("autopilot", SHIP, AUTOPILOT);
        coverage.set(null);
        assertEquals(Reason.MAP_UNAVAILABLE, refusal(() -> manager.start(SHIP, REQUEST)));
        coverage.set(new SurveyManager.ChunkCoverage() {
            @Override public boolean mapped(String dimension, int x, int z) { return false; }

            @Override public int capacity() { return 100; }
        });
        assertEquals(Reason.CACHE_TOO_SMALL, refusal(() -> manager.start(SHIP, REQUEST)));
        assertEquals(Reason.NO_SURVEY, refusal(() -> manager.pause(SHIP)));
    }

    @Test
    void theControllerReceivesGoToCommandsAtTheSurveyAltitude() {
        ready();
        var survey = manager.start(SHIP, REQUEST);
        assertEquals(AreaSurveys.RUNNING, survey.state());
        assertEquals(64, survey.laneSpacing());
        manager.tick(ABOARD);
        var delivered = relay.fetch("autopilot", SHIP, 0).commands();
        assertEquals(1, delivered.size());
        var command = delivered.getFirst();
        assertEquals(ShipControls.FLIGHT_GOTO, command.control());
        var point = (ShipControls.Point) command.value();
        assertEquals(150, point.y());
        // The craft is at the area's minimum corner, so the first lane starts there.
        assertEquals(0.5, point.x());
        assertEquals(32.0, point.z());
    }

    @Test
    void aPersonsFlightCommandPausesTheSurveyButItsOwnHoldDoesNot() {
        ready();
        manager.start(SHIP, REQUEST);
        manager.tick(ABOARD);
        manager.pause(SHIP);
        manager.resume(SHIP);
        clock.addAndGet(500);
        manager.tick(ABOARD);
        assertEquals(AreaSurveys.RUNNING, manager.survey(SHIP).orElseThrow().state(), "its own hold is not a takeover");

        relay.send(SHIP, new ShipControls.CommandRequest(UUID.randomUUID(), ShipControls.FLIGHT_STOP, ShipControls.PRESS, null));
        clock.addAndGet(500);
        manager.tick(ABOARD);
        var survey = manager.survey(SHIP).orElseThrow();
        assertEquals("taken_over", survey.reason());
        assertEquals("Another flight command was sent: All stop.", survey.message());
    }

    @Test
    void aRejectedGoToAndALonelyCraftPauseTheSurvey() {
        ready();
        manager.start(SHIP, REQUEST);
        manager.tick(List.of(new SurveyManager.PlayerView(OVERWORLD, 500, 120, 500, 10)));
        assertEquals("no_player", manager.survey(SHIP).orElseThrow().reason());
        var held = relay.fetch("autopilot", SHIP, 0).commands();
        assertEquals(List.of(ShipControls.FLIGHT_HOLD), held.stream().map(ShipControls.Command::control).toList());

        manager.tick(ABOARD);
        var go = relay.fetch("autopilot", SHIP, 0).commands().getLast();
        assertEquals(ShipControls.FLIGHT_GOTO, go.control());
        relay.acknowledge("autopilot", SHIP, go.commandId(), new ShipControls.Acknowledgement(ShipControls.REJECTED, "Too high"));
        clock.addAndGet(500);
        manager.tick(ABOARD);
        var survey = manager.survey(SHIP).orElseThrow();
        assertEquals("refused", survey.reason());
        assertEquals("The controller refused Go to: Too high", survey.message());
    }

    @Test
    void suggestionsFollowTheNearestPlayersCaptureDistance() {
        at(0, 120, 0);
        manager.tick(List.of(new SurveyManager.PlayerView(OVERWORLD, 10, 120, 10, 6),
                new SurveyManager.PlayerView(OVERWORLD, 900, 120, 900, 16)));
        var suggestion = manager.suggest(SHIP);
        assertEquals(SurveyPlanner.laneSpacing(6), suggestion.laneSpacing());
        assertEquals(120.0, suggestion.altitude());
        manager.tick(List.of());
        assertTrue(manager.suggest(SHIP).basis().startsWith("No player"));
    }

    @Test
    void cancellingAFlyingSurveyAsksForAHold() {
        ready();
        manager.start(SHIP, REQUEST);
        manager.tick(ABOARD);
        var cancelled = manager.cancel(SHIP);
        assertEquals(AreaSurveys.CANCELLED, cancelled.state());
        assertEquals(ShipControls.FLIGHT_HOLD, relay.fetch("autopilot", SHIP, 0).commands().getLast().control());
        assertThrows(Refused.class, () -> manager.resume(SHIP));
    }

    private void ready() {
        at(0, 120, 0);
        relay.publish("autopilot", SHIP, AUTOPILOT);
    }

    private void at(double x, double y, double z) {
        var state = new AirshipTelemetry.State(SHIP, OVERWORLD, "Survey ship", new AirshipTelemetry.Vector(x, y, z),
                null, null, null, null);
        telemetry.set(new AirshipTelemetry.Snapshot(AirshipTelemetry.SCHEMA_VERSION, clock.get(), 1,
                AirshipTelemetry.INTERVAL_TICKS, "available", false, List.of(state)));
    }

    private static SurveyManager.ChunkCoverage coverage(Set<Long> mapped) {
        return new SurveyManager.ChunkCoverage() {
            @Override public boolean mapped(String dimension, int x, int z) { return mapped.contains(SurveyPlannerTest.key(x, z)); }

            @Override public int capacity() { return 16_384; }
        };
    }

    private static Reason refusal(Runnable action) {
        return assertThrows(Refused.class, action::run).reason();
    }
}
