package dev.observatory.control.survey;

import static dev.observatory.api.AreaSurveys.CANCELLED;
import static dev.observatory.api.AreaSurveys.COMPLETE;
import static dev.observatory.api.AreaSurveys.PAUSED;
import static dev.observatory.api.AreaSurveys.RUNNING;

import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Area;
import dev.observatory.api.AreaSurveys.Pause;
import dev.observatory.api.AreaSurveys.Survey;
import dev.observatory.api.ShipControls;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One survey's progress, advanced by {@link #step} from an immutable {@link Observation} of the craft, its controller
 * and the saved terrain. It reads no game state and sends nothing: each step returns at most one {@link Action} for
 * the caller to queue through the ship control relay. Not thread-safe; the caller serializes access.
 */
public final class SurveyRun {
    /** How many times an unacknowledged Go to is sent again before the survey pauses. */
    static final int MAX_RESENDS = 2;
    /** Getting this much closer to the target, in blocks, counts as progress. */
    private static final double PROGRESS = 1;

    /** Where telemetry last placed the craft. */
    public record Craft(String dimension, double x, double y, double z) {}

    /** What the craft's controller can do. {@code connected} is false while no controller holds the craft. */
    public record Control(boolean connected, boolean gotoSupported, boolean holdSupported) {
        public static final Control NONE = new Control(false, false, false);
    }

    /**
     * Everything a step depends on. {@code craft} is null while telemetry doesn't report the craft. {@code lastGoto}
     * is the latest status of the survey's own latest Go to, null before the first. {@code takeover} describes a
     * flight command someone else sent since the survey last sent one, or is null. {@code coverage} is null while the
     * browser map isn't capturing terrain.
     */
    public record Observation(long now, Craft craft, boolean playerNear, Control control, String lastGotoStatus,
            String lastGotoMessage, String takeover, SurveyPlanner.Coverage coverage) {}

    /** A command for the caller to send. */
    public record Action(String control, ShipControls.Point point) {
        static Action go(double x, double y, double z) {
            return new Action(ShipControls.FLIGHT_GOTO, new ShipControls.Point(x, y, z));
        }

        static final Action HOLD = new Action(ShipControls.FLIGHT_HOLD, null);
    }

    private final UUID airship;
    private final String dimension;
    private final Area area;
    private final double altitude;
    private final int laneSpacing;
    private final double arrival;
    private final long startedAt;
    private String state = RUNNING;
    private Pause pause;
    private String message;
    private int pass;
    private int legIndex;
    private List<SurveyPlanner.Planned> legs;
    private boolean send = true;
    private int resends;
    private int mapped;
    private double best = Double.MAX_VALUE;
    private long bestAt;
    private long updatedAt;
    private Long finishedAt;

    public SurveyRun(UUID airship, String dimension, AreaSurveys.Request request, int laneSpacing, double startX,
            double startZ, long now) {
        this.airship = Objects.requireNonNull(airship, "airship");
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.area = request.area();
        this.altitude = request.altitude();
        this.laneSpacing = laneSpacing;
        this.arrival = SurveyPlanner.arrivalRadius(laneSpacing);
        this.legs = SurveyPlanner.lanes(area, laneSpacing, startX, startZ);
        this.startedAt = now;
        this.updatedAt = now;
        this.bestAt = now;
    }

    public UUID airship() { return airship; }

    public boolean active() { return RUNNING.equals(state) || PAUSED.equals(state); }

    /** Advances the survey and returns a command to send, or null. */
    public Action step(Observation seen) {
        if (!active()) return null;
        long now = seen.now();
        if (seen.coverage() != null) mapped = SurveyPlanner.mapped(area, seen.coverage());
        // A person steering, or a controller that refuses, stops the survey until someone resumes it.
        if (seen.takeover() != null) return halt(Pause.TAKEN_OVER, seen.takeover(), now, null);
        if (RUNNING.equals(state) && !send && seen.lastGotoStatus() != null) {
            switch (seen.lastGotoStatus()) {
                case ShipControls.REJECTED, ShipControls.FAILED -> {
                    String detail = seen.lastGotoMessage() == null ? Pause.REFUSED.message()
                            : "The controller refused Go to: " + seen.lastGotoMessage();
                    return halt(Pause.REFUSED, detail, now, null);
                }
                case ShipControls.EXPIRED, ShipControls.SUPERSEDED -> {
                    if (resends >= MAX_RESENDS) return halt(Pause.NO_ANSWER, Pause.NO_ANSWER.message(), now, null);
                    resends++;
                    send = true;
                }
                default -> resends = ShipControls.QUEUED.equals(seen.lastGotoStatus()) ? resends : 0;
            }
        }
        if (PAUSED.equals(state) && !pause.automatic()) return null;

        Pause blocked = blocked(seen);
        if (blocked != null) {
            if (PAUSED.equals(state) && pause == blocked) return null;
            boolean hold = blocked == Pause.NO_PLAYER && seen.control().holdSupported();
            return halt(blocked, blocked.message(), now, hold ? Action.HOLD : null);
        }
        if (PAUSED.equals(state)) resumeRunning(now);

        if (mapped == area.chunks()) return finish("Every chunk in the area has saved terrain detail.", now, seen);
        var craft = seen.craft();
        while (true) {
            while (legIndex < legs.size() && SurveyPlanner.covered(legs.get(legIndex), area, seen.coverage())) nextLeg();
            if (legIndex < legs.size()) break;
            if (pass >= AreaSurveys.MAX_FILL_PASSES) {
                int missing = area.chunks() - mapped;
                return finish(missing + (missing == 1 ? " chunk is" : " chunks are") + " still without saved detail after "
                        + AreaSurveys.MAX_FILL_PASSES + " revisits.", now, seen);
            }
            pass++;
            legs = SurveyPlanner.fill(area, seen.coverage(), SurveyPlanner.fillReach(laneSpacing, pass), craft.x(), craft.z());
            legIndex = 0;
            send = true;
            if (legs.isEmpty()) return finish("Every chunk in the area has saved terrain detail.", now, seen);
        }
        var target = legs.get(legIndex).leg();
        double distance = Math.hypot(target.x() - craft.x(), target.z() - craft.z());
        if (distance <= arrival) {
            nextLeg();
            updatedAt = now;
            return step(seen);
        }
        if (send) {
            send = false;
            best = distance;
            bestAt = now;
            updatedAt = now;
            return Action.go(target.x(), altitude, target.z());
        }
        if (distance < best - PROGRESS) {
            best = distance;
            bestAt = now;
        } else if (now - bestAt >= AreaSurveys.STALL_MILLIS) {
            return halt(Pause.STALLED, Pause.STALLED.message(), now, seen.control().holdSupported() ? Action.HOLD : null);
        }
        return null;
    }

    /** Pauses at the caller's request. Returns a hold to send when the controller supports it. */
    public Action pause(long now, boolean holdSupported) {
        if (!active()) throw new AreaSurveys.Refused(AreaSurveys.Reason.FINISHED);
        if (PAUSED.equals(state) && pause == Pause.REQUESTED) return null;
        return halt(Pause.REQUESTED, Pause.REQUESTED.message(), now, holdSupported ? Action.HOLD : null);
    }

    /** Resumes a paused survey; the next step sends the current leg again. */
    public void resume(long now) {
        if (!active()) throw new AreaSurveys.Refused(AreaSurveys.Reason.FINISHED);
        if (PAUSED.equals(state)) resumeRunning(now);
    }

    /** Ends the survey. Returns a hold to send when it was running and the controller supports it. */
    public Action cancel(long now, boolean holdSupported) {
        if (!active()) return null;
        boolean running = RUNNING.equals(state);
        state = CANCELLED;
        pause = null;
        message = "Cancelled.";
        finishedAt = now;
        updatedAt = now;
        return running && holdSupported ? Action.HOLD : null;
    }

    public Survey snapshot() {
        return new Survey(airship, dimension, area, altitude, laneSpacing, state, pause == null ? null : pause.code(),
                message, pass, legIndex, legs.stream().map(SurveyPlanner.Planned::leg).toList(), mapped, area.chunks(),
                startedAt, updatedAt, finishedAt);
    }

    private Pause blocked(Observation seen) {
        if (seen.coverage() == null) return Pause.MAP_UNAVAILABLE;
        if (seen.craft() == null) return Pause.NO_TELEMETRY;
        if (!dimension.equals(seen.craft().dimension())) return Pause.WRONG_DIMENSION;
        if (!seen.control().connected()) return Pause.NO_CONTROLLER;
        if (!seen.control().gotoSupported()) return Pause.NO_GOTO;
        if (!seen.playerNear()) return Pause.NO_PLAYER;
        return null;
    }

    private Action halt(Pause reason, String detail, long now, Action action) {
        if (PAUSED.equals(state) && pause == reason) return null;
        state = PAUSED;
        pause = reason;
        message = detail;
        updatedAt = now;
        return action;
    }

    private void resumeRunning(long now) {
        state = RUNNING;
        pause = null;
        message = null;
        send = true;
        resends = 0;
        updatedAt = now;
    }

    private Action finish(String detail, long now, Observation seen) {
        state = COMPLETE;
        pause = null;
        message = detail;
        finishedAt = now;
        updatedAt = now;
        return seen.control().holdSupported() ? Action.HOLD : null;
    }

    private void nextLeg() {
        legIndex++;
        send = true;
        resends = 0;
    }
}
