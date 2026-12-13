package dev.observatory.control.survey;

import static dev.observatory.control.survey.SurveyPlannerTest.key;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Area;
import dev.observatory.api.ShipControls;
import dev.observatory.control.survey.SurveyRun.Action;
import dev.observatory.control.survey.SurveyRun.Control;
import dev.observatory.control.survey.SurveyRun.Craft;
import dev.observatory.control.survey.SurveyRun.Observation;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SurveyRunTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final Control FULL = new Control(true, true, true);
    private static final Area AREA = Area.of(0, 0, 511, 383);

    @Test
    void aFlightThatLoadsAroundTheCraftCompletesOnTheLanesAlone() {
        int reach = 8;
        var flight = new Flight(run(SurveyPlanner.laneSpacing(reach)), reach, 24);
        flight.fly(2_000);
        var survey = flight.run.snapshot();
        assertEquals(AreaSurveys.COMPLETE, survey.state(), survey.message());
        assertEquals(0, survey.pass(), "no revisits were needed");
        assertEquals(survey.totalChunks(), survey.mappedChunks());
        assertEquals(ShipControls.FLIGHT_HOLD, flight.last.control(), "it holds position at the end");
    }

    @Test
    void chunksTheLanesMissAreRevisited() {
        // Terrain loads only two chunks around the craft, but the lanes assume eight.
        var flight = new Flight(run(SurveyPlanner.laneSpacing(8)), 2, 24);
        flight.fly(5_000);
        var survey = flight.run.snapshot();
        assertEquals(AreaSurveys.COMPLETE, survey.state(), survey.message());
        assertTrue(survey.pass() >= 1, "fill passes ran");
        assertEquals(survey.totalChunks(), survey.mappedChunks());
    }

    @Test
    void noPlayerNearPausesWithAHoldAndResumesBySendingTheLegAgain() {
        var run = run(64);
        Action first = run.step(seen(0, 0, 0, true, FULL, null, null));
        assertEquals(ShipControls.FLIGHT_GOTO, first.control());
        assertEquals(100.0, first.point().y(), "legs fly at the requested altitude");
        assertEquals(Action.HOLD, run.step(seen(1_000, 0, 0, false, FULL, ShipControls.ACCEPTED, null)));
        assertEquals(AreaSurveys.Pause.NO_PLAYER.code(), run.snapshot().reason());
        assertNull(run.step(seen(2_000, 0, 0, false, FULL, ShipControls.ACCEPTED, null)), "nothing more while waiting");
        Action again = run.step(seen(3_000, 0, 0, true, FULL, ShipControls.COMPLETED, null));
        assertEquals(first, again);
        assertEquals(AreaSurveys.RUNNING, run.snapshot().state());
    }

    @Test
    void aManualFlightCommandPausesUntilResumed() {
        var run = run(64);
        run.step(seen(0, 0, 0, true, FULL, null, null));
        assertNull(run.step(seen(1_000, 0, 0, true, FULL, ShipControls.ACCEPTED, "All stop")), "the person's command stands");
        var survey = run.snapshot();
        assertEquals(AreaSurveys.PAUSED, survey.state());
        assertEquals("taken_over", survey.reason());
        assertNull(run.step(seen(2_000, 0, 0, true, FULL, ShipControls.ACCEPTED, null)), "it does not resume by itself");
        run.resume(3_000);
        assertEquals(ShipControls.FLIGHT_GOTO, run.step(seen(3_000, 0, 0, true, FULL, ShipControls.ACCEPTED, null)).control());
    }

    @Test
    void aRefusedGoToPausesWithTheControllersReason() {
        var run = run(64);
        run.step(seen(0, 0, 0, true, FULL, null, null));
        var seen = new Observation(1_000, new Craft(OVERWORLD, 0, 100, 0), true, FULL, ShipControls.REJECTED,
                "Target outside the flight envelope", null, (x, z) -> false);
        assertNull(run.step(seen));
        assertEquals("refused", run.snapshot().reason());
        assertEquals("The controller refused Go to: Target outside the flight envelope", run.snapshot().message());
    }

    @Test
    void anUnansweredGoToIsSentAgainThenPauses() {
        var run = run(64);
        run.step(seen(0, 0, 0, true, FULL, null, null));
        for (int attempt = 1; attempt <= SurveyRun.MAX_RESENDS; attempt++) {
            assertNotNull(run.step(seen(attempt * 11_000L, 0, 0, true, FULL, ShipControls.EXPIRED, null)), "resend " + attempt);
        }
        assertNull(run.step(seen(40_000, 0, 0, true, FULL, ShipControls.EXPIRED, null)));
        assertEquals("no_answer", run.snapshot().reason());
    }

    @Test
    void aCraftThatGetsNoCloserStalls() {
        var run = run(64);
        run.step(seen(0, 0, 0, true, FULL, null, null));
        assertNull(run.step(seen(30_000, 0, 0, true, FULL, ShipControls.ACCEPTED, null)));
        assertEquals(Action.HOLD, run.step(seen(AreaSurveys.STALL_MILLIS, 0, 0, true, FULL, ShipControls.ACCEPTED, null)));
        assertEquals("stalled", run.snapshot().reason());
    }

    @Test
    void missingPiecesPauseWithoutAHold() {
        var run = run(64);
        assertNull(run.step(new Observation(0, new Craft(OVERWORLD, 0, 100, 0), true, FULL, null, null, null, null)));
        assertEquals("map_unavailable", run.snapshot().reason());
        assertNull(run.step(new Observation(1, null, true, FULL, null, null, null, (x, z) -> false)));
        assertEquals("no_telemetry", run.snapshot().reason());
        assertNull(run.step(seen(2, 0, 0, true, new Control(true, false, true), null, null)));
        assertEquals("no_goto", run.snapshot().reason());
        assertNull(run.step(new Observation(3, new Craft("minecraft:the_nether", 0, 100, 0), true, FULL, null, null, null,
                (x, z) -> false)));
        assertEquals("wrong_dimension", run.snapshot().reason());
        assertEquals(ShipControls.FLIGHT_GOTO, run.step(seen(4, 0, 0, true, FULL, null, null)).control());
    }

    @Test
    void anAreaAlreadyMappedCompletesAtOnceAndCancelEndsARun() {
        var mapped = run(64);
        var seen = new Observation(0, new Craft(OVERWORLD, 0, 100, 0), true, FULL, null, null, null, (x, z) -> true);
        assertEquals(Action.HOLD, mapped.step(seen));
        assertEquals(AreaSurveys.COMPLETE, mapped.snapshot().state());
        assertThrows(AreaSurveys.Refused.class, () -> mapped.resume(1));

        var cancelled = run(64);
        cancelled.step(seen(0, 0, 0, true, FULL, null, null));
        assertEquals(Action.HOLD, cancelled.cancel(1, true));
        assertEquals(AreaSurveys.CANCELLED, cancelled.snapshot().state());
        assertNull(cancelled.step(seen(2, 0, 0, true, FULL, null, null)));
    }

    private static SurveyRun run(int laneSpacing) {
        return new SurveyRun(UUID.randomUUID(), OVERWORLD, new AreaSurveys.Request(AREA, 100, laneSpacing), laneSpacing,
                -50, -50, 0);
    }

    private static Observation seen(long now, double x, double z, boolean near, Control control, String status, String takeover) {
        return new Observation(now, new Craft(OVERWORLD, x, 100, z), near, control, status, null, takeover, (cx, cz) -> false);
    }

    /** A craft that flies straight at its latest Go to target and captures every chunk within {@code reach} of it. */
    private static final class Flight {
        final SurveyRun run;
        final int reach;
        final double speed;
        final Set<Long> mapped = new HashSet<>();
        double x = -50, z = -50;
        Action last;
        ShipControls.Point target;

        Flight(SurveyRun run, int reach, double speed) {
            this.run = run;
            this.reach = reach;
            this.speed = speed;
        }

        void fly(int steps) {
            for (int step = 0; step < steps && run.active(); step++) {
                capture();
                var action = run.step(new Observation(step * 500L, new Craft(OVERWORLD, x, 100, z), true, FULL,
                        ShipControls.ACCEPTED, null, null, (cx, cz) -> mapped.contains(key(cx, cz))));
                if (action != null) {
                    last = action;
                    if (action.point() != null) target = action.point();
                }
                if (target != null) {
                    double dx = target.x() - x, dz = target.z() - z, distance = Math.hypot(dx, dz);
                    double move = Math.min(speed, distance);
                    if (distance > 0) {
                        x += dx / distance * move;
                        z += dz / distance * move;
                    }
                }
            }
        }

        private void capture() {
            int cx = Math.floorDiv((int) Math.floor(x), 16), cz = Math.floorDiv((int) Math.floor(z), 16);
            for (int dx = -reach; dx <= reach; dx++) {
                for (int dz = -reach; dz <= reach; dz++) mapped.add(key(cx + dx, cz + dz));
            }
        }
    }
}
