package dev.observatory.server;

import dev.observatory.ObservatoryConfig;
import dev.observatory.api.Observation;
import dev.observatory.api.ObservatoryServer.InspectResult;
import dev.observatory.api.ObservatoryServer.InspectStatus;
import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionLimits;
import dev.observatory.network.SnapshotPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Server-thread subscription leases, request limits and bounded work scheduling. */
public final class SubscriptionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionService.class);
    private static final Map<UUID, Subscription> SUBSCRIPTIONS = new HashMap<>();
    private static final Map<UUID, InspectionRateState> RATES = new HashMap<>();
    private static final Map<UUID, Long> LAST_DENIAL = new HashMap<>();
    private static final SubscriptionWorkQueue WORK = new SubscriptionWorkQueue();
    private static final int WORLD_SAMPLE_LIFETIME = 1200;
    private static final int ENCLOSURE_SAMPLE_LIFETIME = 2400;
    private static final long MAX_CACHED_AGE_NANOS = TimeUnit.SECONDS.toNanos(15);
    private static long clock;
    private static long lastApiSnapshotTick = Long.MIN_VALUE;

    private SubscriptionService() {}

    public static Optional<Observation> latestObservation(ServerPlayer viewer) {
        if (!connectedViewer(viewer) || !allowed(viewer)) return Optional.empty();
        Subscription subscription = SUBSCRIPTIONS.get(viewer.getUUID());
        if (subscription == null || subscription.dimension != viewer.level().dimension()
                || SubscriptionPolicy.expired(clock, subscription.renewedAt)) return Optional.empty();
        CachedObservation cached = subscription.latest;
        if (cached == null || cached.viewer() != viewer || cached.radius() > ObservatoryConfig.maxRadius.get()
                || cached.snapshot().mobs().size() > ObservatoryConfig.maxMobs.get()) return Optional.empty();
        long age = System.nanoTime() - cached.capturedAt();
        if (age >= MAX_CACHED_AGE_NANOS) return Optional.empty();

        Snapshot snapshot = cached.snapshot();
        var world = subscription.world;
        var worldSample = snapshot.world();
        if (worldSample != null && (world == null
                || world.request.requestId() != worldSample.requestId()
                || world.request.layer() != worldSample.layer()
                || world.sampledAt != worldSample.sampledAt()
                || world.radius > ObservatoryConfig.maxRadius.get()
                || clock - world.started >= WORLD_SAMPLE_LIFETIME
                || !mayInspectWorld(viewer, worldSample.layer()))) {
            snapshot = snapshot.withWorld(null);
        }
        var enclosure = subscription.enclosure;
        var enclosureSample = snapshot.enclosure();
        if (enclosureSample != null && (enclosure == null
                || enclosure.requestId() != enclosureSample.requestId()
                || enclosure.sampledAt() != enclosureSample.sampledAt()
                || enclosure.inspectionRadius() > subscription.radius
                || clock - enclosure.started() >= ENCLOSURE_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withEnclosure(null);
        }
        return Optional.of(new Observation(Observation.Source.AUTHORITATIVE, cached.selected(),
                TimeUnit.NANOSECONDS.toMillis(Math.max(0, age)), snapshot));
    }

    public static InspectResult inspectNearby(ServerPlayer viewer, int requestedRadius, UUID selectedMob) {
        if (!connectedViewer(viewer)) return new InspectResult(InspectStatus.UNAVAILABLE, Optional.empty());
        if (!allowed(viewer)) return new InspectResult(InspectStatus.DENIED, Optional.empty());
        if (lastApiSnapshotTick == clock) return new InspectResult(InspectStatus.RATE_LIMITED, Optional.empty());
        var rates = RATES.computeIfAbsent(viewer.getUUID(), id -> new InspectionRateState());
        if (!rates.apiSnapshotDue(clock)) return new InspectResult(InspectStatus.RATE_LIMITED, Optional.empty());

        // Reserve at most one extra snapshot per tick, including attempts that fail inside a custom mob.
        lastApiSnapshotTick = clock;
        rates.apiSnapshotTaken(clock, ObservatoryConfig.refreshTicks.get());
        int radius = SubscriptionPolicy.boundedRadius(requestedRadius, ObservatoryConfig.maxRadius.get());
        try {
            Snapshot snapshot = MobInspector.snapshot(viewer, radius, ObservatoryConfig.maxMobs.get(), selectedMob, null);
            return new InspectResult(InspectStatus.OK, Optional.of(
                    new Observation(Observation.Source.AUTHORITATIVE, selectedMob, 0, snapshot)));
        } catch (RuntimeException exception) {
            LOGGER.warn("Observatory API inspection failed for {}", viewer.getUUID(), exception);
            return new InspectResult(InspectStatus.UNAVAILABLE, Optional.empty());
        }
    }

    private static boolean connectedViewer(ServerPlayer viewer) {
        Objects.requireNonNull(viewer, "viewer");
        MinecraftServer server = viewer.getServer();
        if (server == null) return false;
        if (!server.isSameThread()) throw new IllegalStateException("Server inspection requires the owning server thread");
        return server.getPlayerList().getPlayer(viewer.getUUID()) == viewer
                && !viewer.isRemoved() && viewer.connection != null && !viewer.hasDisconnected();
    }

    public static void handle(ServerPlayer player, boolean enabled, int radius,
            UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure) {
        if (!enabled) {
            removeSubscription(player.getUUID());
            return;
        }
        if (!allowed(player)) {
            removeSubscription(player.getUUID());
            deny(player, "Observatory requires server permission or operator level 2.");
            return;
        }
        int bounded = SubscriptionPolicy.boundedRadius(radius, ObservatoryConfig.maxRadius.get());
        Subscription subscription = SUBSCRIPTIONS.get(player.getUUID());
        if (subscription == null) {
            subscription = new Subscription(RATES.computeIfAbsent(player.getUUID(), id -> new InspectionRateState()));
            subscription.radius = bounded;
            subscription.dimension = player.level().dimension();
            SUBSCRIPTIONS.put(player.getUUID(), subscription);
            WORK.add(player.getUUID());
        }
        if (subscription.dimension != player.level().dimension()) {
            resetDimension(subscription, player);
        }
        subscription.renewedAt = clock;
        // Never discard the newest request because a client/server clock differs.
        // Applying state and starting scans happen later under the work budget.
        subscription.rates.offer(clock, bounded, selected, scan, world, enclosure);
    }

    public static void tick(MinecraftServer server) {
        clock++;
        long deadline = System.nanoTime() + 2_000_000L;
        WORK.drain(4, deadline, id -> process(server, id, deadline));
        LAST_DENIAL.entrySet().removeIf(entry -> SubscriptionPolicy.expired(clock, entry.getValue()));
        RATES.entrySet().removeIf(entry -> !SUBSCRIPTIONS.containsKey(entry.getKey())
                && entry.getValue().expired(clock));
    }

    private static SubscriptionWorkQueue.Result process(MinecraftServer server, UUID id, long deadline) {
        Subscription subscription = SUBSCRIPTIONS.get(id);
        if (subscription == null) return SubscriptionWorkQueue.Result.REMOVE;
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player == null || SubscriptionPolicy.expired(clock, subscription.renewedAt)) {
            SUBSCRIPTIONS.remove(id);
            RATES.remove(id);
            LAST_DENIAL.remove(id);
            if (player != null) send(player, Snapshot.message("expired", "Inspection lease expired; reopen Observatory to refresh."));
            return SubscriptionWorkQueue.Result.REMOVE;
        }
        if (!allowed(player)) {
            removeSubscription(id);
            deny(player, "Observatory inspection permission was removed.");
            return SubscriptionWorkQueue.Result.REMOVE;
        }
        if (subscription.dimension != player.level().dimension()) {
            resetDimension(subscription, player);
        }
        int currentLimit = SubscriptionPolicy.boundedRadius(subscription.radius,
                ObservatoryConfig.maxRadius.get());
        if (currentLimit != subscription.radius) {
            subscription.radius = currentLimit;
            subscription.scan = null;
        }
        var enclosure = subscription.enclosure;
        if (enclosure != null && (clock - enclosure.started() >= ENCLOSURE_SAMPLE_LIFETIME
                || enclosure.inspectionRadius() > subscription.radius
                || enclosure.scan() != null && !withinRadius(player, enclosure.anchor(), subscription.radius))) {
            subscription.enclosure = null;
        }
        if (subscription.world != null) {
            var world = subscription.world;
            if (clock - world.started >= WORLD_SAMPLE_LIFETIME || world.radius > ObservatoryConfig.maxRadius.get()) {
                subscription.world = null;
            } else if (world.request.layer() == WorldLayer.SLIME_CHUNKS && !mayInspectWorld(player, world.request.layer())) {
                // Drop the buffered result before a new snapshot if access was revoked mid-scan.
                world.scan = null;
                world.unavailable = "Slime chunk classification is restricted by server settings.";
            }
        }
        boolean scanRunning = subscription.scan != null && !subscription.scan.complete();
        boolean worldRunning = subscription.world != null && subscription.world.running();
        boolean enclosureRunning = subscription.enclosure != null && subscription.enclosure.running();
        if (!subscription.rates.snapshotDue(clock) && !scanRunning && !worldRunning && !enclosureRunning
                && !subscription.rates.queryReady(clock)) return SubscriptionWorkQueue.Result.IDLE;
        try {
            InspectionRequestBuffer.Query query = subscription.rates.poll(clock);
            if (query != null) {
                int radius = SubscriptionPolicy.boundedRadius(query.radius(), ObservatoryConfig.maxRadius.get());
                if (!java.util.Objects.equals(subscription.selected, query.selected()) || subscription.radius != radius) {
                    subscription.scan = null;
                    if (subscription.world != null && subscription.world.request.layer() == WorldLayer.GOLEM_SPAWN) {
                        subscription.world = null;
                    }
                }
                subscription.radius = radius;
                subscription.selected = query.selected();
                subscription.initialized = true;
                if (query.world() != null) applyWorldRequest(subscription, player, query.world());
                if (query.enclosure() != null) applyEnclosureRequest(subscription, player, query.enclosure());
            }
            if (!subscription.initialized) return SubscriptionWorkQueue.Result.IDLE;
            Mob selected = MobInspector.selected(player, subscription.selected, subscription.radius);
            if (selected == null) subscription.scan = null;
            if (query != null && query.scan() != ScanMode.NONE && selected != null
                    && MobInspector.supportsGroundScan(selected)) {
                subscription.scan = new GeometryScan(player.serverLevel(), selected,
                        Math.min(subscription.radius, InspectionLimits.MAX_SCAN_RADIUS),
                        player.blockPosition(), subscription.radius, query.scan() == ScanMode.OPEN_GATES);
            }
            if (subscription.scan != null) {
                if (subscription.scan.origin().distSqr(selected.blockPosition()) > 16
                        || player.serverLevel().getGameTime() - subscription.scan.sampledAt() > 600) {
                    subscription.scan = null;
                }
            }
            advanceScans(subscription, player, deadline);
            if (subscription.rates.snapshotDue(clock)) {
                Snapshot snapshot = MobInspector.snapshot(player, subscription.radius,
                        ObservatoryConfig.maxMobs.get(), subscription.selected,
                        subscription.scan == null ? null : subscription.scan.snapshot())
                        .withWorld(subscription.world == null ? null : subscription.world.snapshot())
                        .withEnclosure(subscription.enclosure == null ? null : subscription.enclosure.snapshot());
                send(player, snapshot);
                subscription.latest = new CachedObservation(player, subscription.selected, subscription.radius,
                        System.nanoTime(), snapshot);
                subscription.rates.snapshotSent(clock, ObservatoryConfig.refreshTicks.get());
            }
            return SubscriptionWorkQueue.Result.WORKED;
        } catch (RuntimeException exception) {
            // Custom entity/block implementations must not bring down the tick loop.
            LOGGER.warn("Observatory inspection failed for {}", id, exception);
            removeSubscription(id);
            send(player, Snapshot.message("error", "Inspection stopped after an unsupported world query; see server log."));
            return SubscriptionWorkQueue.Result.REMOVE;
        }
    }

    private static void applyEnclosureRequest(Subscription subscription, ServerPlayer player, EnclosureRequest request) {
        if (request.clear()) {
            subscription.enclosure = null;
            return;
        }
        var level = player.serverLevel();
        BlockPos anchor = new BlockPos(request.x(), request.y(), request.z());
        boolean nearby = withinRadius(player, anchor, subscription.radius);
        boolean loaded = nearby && MobInspector.loaded(level, anchor);
        EnclosureScan scan = null;
        EnclosureView unavailable = null;
        if (loaded) {
            double distance = Math.sqrt(player.position().distanceToSqr(Vec3.atCenterOf(anchor)));
            // A diagonal inside the square must fit the viewer's remaining observation radius.
            int radius = Math.clamp((int) ((subscription.radius - distance) / Math.sqrt(2)), 0,
                    InspectionLimits.MAX_ENCLOSURE_RADIUS);
            if (radius >= 2) {
                Direction face = request.face() < 0 ? null : Direction.from3DDataValue(request.face());
                scan = new EnclosureScan(level, anchor, radius, face);
            }
        }
        if (scan == null) {
            var point = new Point(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
            unavailable = new EnclosureView(EnclosureStatus.UNKNOWN, point, List.of(), List.of(), 0,
                    nearby && !loaded ? "Boundary terrain is unavailable." : "Move closer to scan this enclosure.");
        }
        subscription.enclosure = new EnclosureInspection(anchor, subscription.radius, clock,
                level.getGameTime(), request.requestId(), scan, unavailable);
    }

    private static boolean withinRadius(ServerPlayer player, BlockPos anchor, int radius) {
        return player.position().distanceToSqr(Vec3.atCenterOf(anchor)) <= (double) radius * radius;
    }

    private static void advanceScans(Subscription subscription, ServerPlayer player, long deadline) {
        // Give each scanner a turn at the front of the shared tick budget.
        for (int step = 0; step < 3 && System.nanoTime() < deadline; step++) {
            switch ((int) ((clock + step) % 3)) {
                case 0 -> advanceWorld(subscription, player, deadline);
                case 1 -> {
                    if (subscription.scan != null && !subscription.scan.complete()) {
                        subscription.scan.advance(player.serverLevel(), deadline, 64);
                    }
                }
                case 2 -> {
                    if (subscription.enclosure != null && subscription.enclosure.running()) {
                        subscription.enclosure.scan().advance(player.serverLevel(), deadline, 96);
                    }
                }
                default -> { }
            }
        }
    }

    private static void applyWorldRequest(Subscription subscription, ServerPlayer player, WorldRequest request) {
        WorldLayer layer = request.layer();
        if (layer == WorldLayer.NONE) {
            subscription.world = null;
            return;
        }
        var level = player.serverLevel();
        BlockPos feet = player.blockPosition();
        int radius = Math.min(subscription.radius, InspectionLimits.MAX_WORLD_RADIUS);
        if (layer == WorldLayer.GOLEM_SPAWN) {
            subscription.world = golemInspection(subscription, player, request);
            return;
        }
        BlockPos origin = feet.atY(Math.clamp(feet.getY() + request.yOffset(), level.getMinBuildHeight(),
                level.getMaxBuildHeight() - 1));
        if (layer == WorldLayer.STRUCTURES) {
            int structureRadius = subscription.radius;
            subscription.world = new WorldInspection(request, feet, structureRadius, level.getGameTime(),
                    new StructureAreaScan(level, feet, structureRadius), null, "");
        } else if (layer == WorldLayer.SPAWNER) {
            int searchRadius = subscription.radius;
            subscription.world = new WorldInspection(request, feet, searchRadius, level.getGameTime(),
                    new SpawnerAreaScan(level, feet, searchRadius, request.yOffset()), null, "");
        } else if (layer.farmTiles()) {
            subscription.world = new WorldInspection(request, origin, radius, level.getGameTime(),
                    new FarmSpawnScan(level, origin, radius, layer), null, "");
        } else if (mayInspectWorld(player, layer)) {
            subscription.world = new WorldInspection(request, origin, radius, level.getGameTime(),
                    new WorldAreaScan(level, origin, radius, layer), null, "");
        } else {
            subscription.world = new WorldInspection(request, origin, radius, level.getGameTime(), null,
                    null, "Slime chunk classification is restricted by server settings.");
        }
    }

    private static WorldInspection golemInspection(Subscription subscription, ServerPlayer player, WorldRequest request) {
        var level = player.serverLevel();
        BlockPos viewer = player.blockPosition();
        int radius = InspectionLimits.GOLEM_RADIUS;
        int vertical = InspectionLimits.GOLEM_VERTICAL_RANGE;
        var selected = MobInspector.selected(player, subscription.selected, subscription.radius);
        if (!(selected instanceof Villager villager) || !MobInspector.loaded(level, selected.blockPosition())) {
            return new WorldInspection(request, viewer, radius, level.getGameTime(), null, null,
                    "Select a loaded nearby villager to sample its golem attempt area.");
        }
        BlockPos anchor = villager.blockPosition();
        int y = Math.clamp(anchor.getY() + Math.clamp(request.yOffset(), -vertical, vertical),
                level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
        BlockPos origin = anchor.atY(y);
        var bounds = new BlockBounds(anchor.getX() - radius, anchor.getY() - vertical, anchor.getZ() - radius,
                anchor.getX() + radius, anchor.getY() + vertical, anchor.getZ() + radius);
        var scan = new WorldAreaScan(level, origin, radius, request.layer(), anchor.getY(), viewer, subscription.radius);
        return new WorldInspection(request, origin, radius, level.getGameTime(), scan, bounds, "");
    }

    private static void advanceWorld(Subscription subscription, ServerPlayer player, long deadline) {
        if (subscription.world != null && subscription.world.running()) {
            subscription.world.scan.advance(player.serverLevel(), deadline, 96);
        }
    }

    public static void remove(UUID player) {
        removeSubscription(player);
        RATES.remove(player);
        LAST_DENIAL.remove(player);
    }

    public static void clear() {
        SUBSCRIPTIONS.clear();
        RATES.clear();
        LAST_DENIAL.clear();
        WORK.clear();
        clock = 0;
        lastApiSnapshotTick = Long.MIN_VALUE;
    }

    private static void removeSubscription(UUID player) {
        SUBSCRIPTIONS.remove(player);
        WORK.remove(player);
        InspectionRateState rates = RATES.get(player);
        if (rates != null) rates.pause(clock);
    }

    private static void resetDimension(Subscription subscription, ServerPlayer player) {
        subscription.dimension = player.level().dimension();
        subscription.rates.pause(clock);
        subscription.scan = null;
        subscription.world = null;
        subscription.enclosure = null;
        subscription.latest = null;
        subscription.selected = null;
        subscription.initialized = false;
    }

    private static boolean allowed(ServerPlayer player) {
        return privileged(player) || ObservatoryConfig.allowNonOperators.get();
    }

    private static boolean privileged(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        return SubscriptionPolicy.mayInspect(player.hasPermissions(2),
                server != null && server.isSingleplayerOwner(player.getGameProfile()), false);
    }

    private static boolean mayInspectWorld(ServerPlayer player, WorldLayer layer) {
        return SubscriptionPolicy.mayInspectWorld(layer, privileged(player),
                ObservatoryConfig.allowSlimeChunksForNonOperators.get());
    }

    private static void send(ServerPlayer player, Snapshot snapshot) {
        PacketDistributor.sendToPlayer(player, new SnapshotPayload(snapshot));
    }

    private static void deny(ServerPlayer player, String message) {
        long previous = LAST_DENIAL.getOrDefault(player.getUUID(), Long.MIN_VALUE);
        if (SubscriptionPolicy.mayRenew(clock, previous)) {
            LAST_DENIAL.put(player.getUUID(), clock);
            send(player, Snapshot.message("denied", message));
        }
    }

    private static final class Subscription {
        private int radius;
        private UUID selected;
        private ResourceKey<Level> dimension;
        private long renewedAt;
        private final InspectionRateState rates;
        private boolean initialized;
        private GeometryScan scan;
        private WorldInspection world;
        private EnclosureInspection enclosure;
        private CachedObservation latest;

        private Subscription(InspectionRateState rates) { this.rates = rates; }
    }

    private record CachedObservation(ServerPlayer viewer, UUID selected, int radius, long capturedAt, Snapshot snapshot) {}

    private record EnclosureInspection(BlockPos anchor, int inspectionRadius, long started,
            long sampledAt, int requestId, EnclosureScan scan, EnclosureView unavailable) {
        boolean running() { return scan != null && !scan.complete(); }

        EnclosureView snapshot() {
            return (scan == null ? unavailable : scan.snapshot()).withRequest(requestId, sampledAt);
        }
    }

    private static final class WorldInspection {
        private final WorldRequest request;
        private final BlockPos origin;
        private final int radius;
        private final long started = clock;
        private final long sampledAt;
        private final BlockBounds attemptBounds;
        private WorldScan scan;
        private String unavailable;

        private WorldInspection(WorldRequest request, BlockPos origin, int radius, long sampledAt, WorldScan scan,
                BlockBounds attemptBounds, String unavailable) {
            this.request = request;
            this.origin = origin;
            this.radius = radius;
            this.sampledAt = sampledAt;
            this.scan = scan;
            this.attemptBounds = attemptBounds;
            this.unavailable = unavailable;
        }

        private boolean running() { return scan != null && !scan.complete(); }

        private WorldOverlay snapshot() {
            if (scan != null) {
                WorldOverlay result = scan.snapshot().withRequest(request.requestId(), sampledAt);
                return attemptBounds == null ? result : result.withAttemptBounds(attemptBounds);
            }
            var point = new Point(origin.getX(), origin.getY(), origin.getZ());
            return new WorldOverlay(request.layer(), point, radius, List.of(), true,
                    unavailable, request.requestId(), sampledAt);
        }
    }
}
