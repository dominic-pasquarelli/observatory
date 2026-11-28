package dev.observatory.model;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One in-memory client recording of positions and activities observed in server snapshots. */
public final class RouteHistory {
    private static final int SAMPLE_INTERVAL = 20;
    private static final int MAX_CONTINUITY_TICKS = 200;
    private static final double MAX_CONTINUITY_DISTANCE_SQUARED = 16 * 16;
    public static final int MAX_TICKS = 5 * 60 * 20;
    public static final int MAX_SAMPLES = MAX_TICKS / SAMPLE_INTERVAL + 1;

    public enum Status { EMPTY, RECORDING, STOPPED, LIMIT_REACHED }

    /** Relative game tick. A disconnected sample starts a new observed segment. */
    public record Sample(int tick, Point position, String activity, boolean connectedToPrevious) {}

    private final List<Sample> observations = new ArrayList<>();
    private List<Sample> samples = List.of();
    private UUID target;
    private String dimension = "";
    private String name = "";
    private Status status = Status.EMPTY;
    private long startTick;
    private long lastSnapshotTick;
    private int elapsedTicks;
    private int gaps;
    private boolean gapBeforeNext;

    public UUID target() { return target; }
    public String dimension() { return dimension; }
    public String name() { return name; }
    public Status status() { return status; }
    public List<Sample> samples() { return samples; }
    public int elapsedTicks() { return elapsedTicks; }
    public int gaps() { return gaps + (gapBeforeNext ? 1 : 0); }

    /** Starts at the snapshot used to identify the mob. A new recording replaces the previous one. */
    public void start(String dimension, long gameTick, MobView mob) {
        clear();
        target = mob.id();
        name = mob.name();
        this.dimension = dimension;
        status = Status.RECORDING;
        startTick = gameTick;
        lastSnapshotTick = gameTick;
        append(mob, false);
    }

    public void accept(Snapshot snapshot) {
        if (status != Status.RECORDING) return;
        if (!"ok".equals(snapshot.status())) {
            gapBeforeNext = true;
            return;
        }
        long tick = snapshot.gameTick();
        if (!dimension.equals(snapshot.dimension()) || tick < lastSnapshotTick) {
            stop();
            return;
        }
        if (tick == lastSnapshotTick) return;
        lastSnapshotTick = tick;
        long elapsed = tick - startTick;
        // The subtraction can wrap on a sufficiently large forward jump.
        if (Long.compareUnsigned(elapsed, MAX_TICKS) > 0) {
            elapsedTicks = MAX_TICKS;
            status = Status.LIMIT_REACHED;
            return;
        }
        elapsedTicks = (int) elapsed;
        MobView mob = snapshot.mobs().stream().filter(view -> view.id().equals(target)).findFirst().orElse(null);
        if (mob == null) {
            gapBeforeNext = true;
        } else {
            Sample previous = observations.getLast();
            int interval = elapsedTicks - previous.tick();
            if (interval >= SAMPLE_INTERVAL) {
                boolean connected = !gapBeforeNext && interval <= MAX_CONTINUITY_TICKS
                        && distanceSquared(previous.position(), mob.position()) <= MAX_CONTINUITY_DISTANCE_SQUARED;
                if (!connected) gaps++;
                gapBeforeNext = false;
                append(mob, connected);
            }
        }
        if (elapsedTicks == MAX_TICKS) status = Status.LIMIT_REACHED;
    }

    public void stop() {
        if (status == Status.RECORDING) status = Status.STOPPED;
    }

    public void clear() {
        observations.clear();
        samples = List.of();
        target = null;
        dimension = "";
        name = "";
        status = Status.EMPTY;
        elapsedTicks = 0;
        gaps = 0;
        gapBeforeNext = false;
    }

    private void append(MobView mob, boolean connected) {
        observations.add(new Sample(elapsedTicks, mob.position(), mob.activity(), connected));
        samples = List.copyOf(observations);
    }

    private static double distanceSquared(Point a, Point b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
