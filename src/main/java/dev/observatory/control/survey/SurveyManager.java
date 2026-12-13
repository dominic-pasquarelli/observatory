package dev.observatory.control.survey;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Reason;
import dev.observatory.api.AreaSurveys.Refused;
import dev.observatory.api.AreaSurveys.Suggestion;
import dev.observatory.api.AreaSurveys.Survey;
import dev.observatory.api.ObservatorySurveys;
import dev.observatory.api.ShipControls;
import dev.observatory.control.ShipControlRelay;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Runs the surveys of one server. {@link #tick} advances them on the server thread from the latest telemetry, the
 * relay's view of each craft's controller and the saved terrain, and queues their commands through the relay as any
 * other sender would. Requests from HTTP or Java callers take the same lock for short updates.
 */
public final class SurveyManager implements ObservatorySurveys {
    /** Telemetry older than this counts as missing. */
    static final long STALE_MILLIS = 5_000;
    /** Capture distance assumed when no player is in the craft's dimension. */
    static final int DEFAULT_CAPTURE_CHUNKS = 8;
    private static final int OWN_REQUESTS = 64;
    private static final Map<String, String> INTENT_NAMES = Map.of(
            ShipControls.FLIGHT_VERTICAL, "Climb rate", ShipControls.FLIGHT_ALTITUDE, "Altitude",
            ShipControls.FLIGHT_HEADING, "Heading", ShipControls.FLIGHT_SPEED, "Speed",
            ShipControls.FLIGHT_HOLD, "Hold", ShipControls.FLIGHT_STOP, "All stop",
            ShipControls.FLIGHT_GOTO, "Go to", ShipControls.FLIGHT_APPROACH, "Fly approach",
            ShipControls.FLIGHT_LAND, "Land");

    /** Saved terrain detail, by dimension and chunk. */
    public interface ChunkCoverage {
        boolean mapped(String dimension, int chunkX, int chunkZ);

        /** How many chunks the saved-detail cache holds. */
        int capacity();
    }

    /** Where Observatory reads the world from. {@code coverage} is null while the browser map isn't running. */
    public interface Sources {
        Optional<AirshipTelemetry.Snapshot> telemetry();

        ChunkCoverage coverage();
    }

    /** A player, and how many chunks around them terrain detail is captured. */
    public record PlayerView(String dimension, double x, double y, double z, int captureChunks) {}

    private static final class Entry {
        final SurveyRun run;
        final Set<UUID> own = new LinkedHashSet<>();
        UUID lastGoto;
        String refusal;
        long since;

        Entry(SurveyRun run, long since) {
            this.run = run;
            this.since = since;
        }

        void remember(UUID requestId) {
            own.add(requestId);
            if (own.size() > OWN_REQUESTS) own.remove(own.iterator().next());
        }
    }

    private final ShipControlRelay relay;
    private final Sources sources;
    private final LongSupplier clock;
    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private volatile List<PlayerView> players = List.of();

    public SurveyManager(ShipControlRelay relay, Sources sources, LongSupplier clock) {
        this.relay = Objects.requireNonNull(relay, "relay");
        this.sources = Objects.requireNonNull(sources, "sources");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Advances every active survey. {@code players} is read on the server thread and replaces the previous view. */
    public void tick(List<PlayerView> players) {
        this.players = List.copyOf(players);
        synchronized (this) {
            if (entries.isEmpty()) return;
            long now = clock.getAsLong();
            var telemetry = sources.telemetry().orElse(null);
            var coverage = sources.coverage();
            for (var entry : entries.values()) {
                if (!entry.run.active()) continue;
                send(entry, entry.run.step(observe(entry, telemetry, coverage, now)));
            }
        }
    }

    @Override
    public Survey start(UUID airshipId, AreaSurveys.Request request) {
        Objects.requireNonNull(airshipId, "airshipId");
        Objects.requireNonNull(request, "request");
        var craft = craft(sources.telemetry().orElse(null), airshipId, clock.getAsLong());
        if (craft == null) throw new Refused(Reason.NO_TELEMETRY);
        var coverage = sources.coverage();
        if (coverage == null) throw new Refused(Reason.MAP_UNAVAILABLE);
        if (request.area().chunks() > coverage.capacity() / 2) throw new Refused(Reason.CACHE_TOO_SMALL);
        var control = control(airshipId);
        if (!control.connected()) throw new Refused(Reason.NO_CONTROLLER);
        if (!control.gotoSupported()) throw new Refused(Reason.NO_GOTO);
        int spacing = request.laneSpacing() != null ? request.laneSpacing() : suggest(airshipId).laneSpacing();
        synchronized (this) {
            long now = clock.getAsLong();
            var existing = entries.remove(airshipId);
            if (existing == null && entries.size() >= AreaSurveys.MAX_SURVEYS && !evictFinished()) {
                throw new Refused(Reason.TOO_MANY_SURVEYS);
            }
            var run = new SurveyRun(airshipId, craft.dimension(), request, spacing, craft.x(), craft.z(), now);
            var entry = new Entry(run, now);
            // A replaced survey's own commands are not someone else's.
            if (existing != null) existing.own.forEach(entry::remember);
            entries.put(airshipId, entry);
            return run.snapshot();
        }
    }

    @Override
    public synchronized Optional<Survey> survey(UUID airshipId) {
        return Optional.ofNullable(entries.get(airshipId)).map(entry -> entry.run.snapshot());
    }

    @Override
    public synchronized List<Survey> surveys() {
        return entries.values().stream().map(entry -> entry.run.snapshot()).toList();
    }

    @Override
    public Suggestion suggest(UUID airshipId) {
        var craft = craft(sources.telemetry().orElse(null), airshipId, clock.getAsLong());
        PlayerView nearest = null;
        double best = Double.MAX_VALUE;
        if (craft != null) {
            for (var player : players) {
                if (!player.dimension().equals(craft.dimension())) continue;
                double distance = Math.hypot(player.x() - craft.x(), player.z() - craft.z());
                if (distance < best) {
                    best = distance;
                    nearest = player;
                }
            }
        }
        if (nearest == null) {
            return new Suggestion(SurveyPlanner.laneSpacing(DEFAULT_CAPTURE_CHUNKS),
                    "No player is in the airship's dimension, so it assumes terrain loads " + DEFAULT_CAPTURE_CHUNKS
                            + " chunks around the airship.", craft == null ? null : craft.y());
        }
        return new Suggestion(SurveyPlanner.laneSpacing(nearest.captureChunks()), "Terrain detail is captured "
                + nearest.captureChunks() + " chunks around the nearest player.", craft.y());
    }

    @Override
    public synchronized Survey pause(UUID airshipId) {
        var entry = entry(airshipId);
        send(entry, entry.run.pause(clock.getAsLong(), control(airshipId).holdSupported()));
        return entry.run.snapshot();
    }

    @Override
    public synchronized Survey resume(UUID airshipId) {
        var entry = entry(airshipId);
        long now = clock.getAsLong();
        entry.run.resume(now);
        // Flight commands sent while it was paused are history now.
        entry.since = now;
        entry.lastGoto = null;
        entry.refusal = null;
        return entry.run.snapshot();
    }

    @Override
    public synchronized Survey cancel(UUID airshipId) {
        var entry = entry(airshipId);
        send(entry, entry.run.cancel(clock.getAsLong(), control(airshipId).holdSupported()));
        return entry.run.snapshot();
    }

    /** Forgets every survey, when the server stops. */
    public synchronized void clear() { entries.clear(); }

    private Entry entry(UUID airshipId) {
        Objects.requireNonNull(airshipId, "airshipId");
        var entry = entries.get(airshipId);
        if (entry == null) throw new Refused(Reason.NO_SURVEY);
        return entry;
    }

    private SurveyRun.Observation observe(Entry entry, AirshipTelemetry.Snapshot telemetry, ChunkCoverage coverage,
            long now) {
        UUID airship = entry.run.airship();
        var craft = craft(telemetry, airship, now);
        var status = relay.status(airship);
        var control = control(status);
        String lastStatus = null, lastMessage = null, takeover = null;
        if (entry.refusal != null) {
            lastStatus = ShipControls.REJECTED;
            lastMessage = entry.refusal;
        }
        for (var command : status.history()) {
            if (command.commandId().equals(entry.lastGoto)) {
                lastStatus = command.status();
                lastMessage = command.message();
            } else if (takeover == null && command.control().startsWith("flight.") && !entry.own.contains(command.requestId())
                    && command.issuedAt() >= entry.since) {
                takeover = "Another flight command was sent: "
                        + INTENT_NAMES.getOrDefault(command.control(), command.control()) + ".";
            }
        }
        String dimension = craft == null ? null : craft.dimension();
        boolean near = craft != null && players.stream().anyMatch(player -> player.dimension().equals(dimension)
                && Math.hypot(player.x() - craft.x(), player.z() - craft.z()) <= AreaSurveys.NEAR_HORIZONTAL
                && Math.abs(player.y() - craft.y()) <= AreaSurveys.NEAR_VERTICAL);
        String surveyed = entry.run.snapshot().dimension();
        SurveyPlanner.Coverage chunks = coverage == null ? null : (x, z) -> coverage.mapped(surveyed, x, z);
        return new SurveyRun.Observation(now, craft, near, control, lastStatus, lastMessage, takeover, chunks);
    }

    /** Queues a survey command. A Go to the relay refuses reaches the run as a rejection on the next step. */
    private void send(Entry entry, SurveyRun.Action action) {
        if (action == null) return;
        var requestId = UUID.randomUUID();
        entry.remember(requestId);
        boolean go = ShipControls.FLIGHT_GOTO.equals(action.control());
        var request = new ShipControls.CommandRequest(requestId, action.control(),
                go ? ShipControls.SET : ShipControls.PRESS, action.point());
        try {
            var command = relay.send(entry.run.airship(), request);
            if (go) {
                entry.lastGoto = command.commandId();
                entry.refusal = null;
            }
        } catch (ShipControls.Conflict | IllegalArgumentException refused) {
            if (go) {
                entry.lastGoto = null;
                entry.refusal = refused.getMessage();
            }
        }
    }

    private SurveyRun.Control control(UUID airship) { return control(relay.status(airship)); }

    private static SurveyRun.Control control(ShipControls.Status status) {
        if (!ShipControls.CONNECTED.equals(status.state())) return SurveyRun.Control.NONE;
        return new SurveyRun.Control(true, status.flight().contains(ShipControls.FLIGHT_GOTO),
                status.flight().contains(ShipControls.FLIGHT_HOLD));
    }

    private static SurveyRun.Craft craft(AirshipTelemetry.Snapshot telemetry, UUID airship, long now) {
        if (telemetry == null || now - telemetry.sampledAt() > STALE_MILLIS) return null;
        for (var state : telemetry.airships()) {
            if (!state.id().equals(airship)) continue;
            var position = state.position();
            return new SurveyRun.Craft(state.dimension(), position.x(), position.y(), position.z());
        }
        return null;
    }

    private boolean evictFinished() {
        for (Iterator<Entry> iterator = entries.values().iterator(); iterator.hasNext(); ) {
            if (!iterator.next().run.active()) {
                iterator.remove();
                return true;
            }
        }
        return false;
    }

}
