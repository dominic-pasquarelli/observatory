package dev.observatory.server;

import dev.observatory.ObservatoryConfig;
import dev.observatory.api.Observation;
import dev.observatory.api.ScanJob;
import dev.observatory.api.ScanRequest;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import dev.observatory.api.ObservatoryServer.InspectResult;
import dev.observatory.api.ObservatoryServer.InspectStatus;
import dev.observatory.api.ObservatoryServer.StartResult;
import dev.observatory.api.ObservatoryServer.StartStatus;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionLimits;
import dev.observatory.network.OverlayDelta;
import dev.observatory.network.SnapshotPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Server-thread subscription leases, request limits and bounded work scheduling. */
public final class SubscriptionService {
    private static final Map<UUID, Subscription> SUBSCRIPTIONS = new HashMap<>();
    private static final Map<UUID, InspectionRateState> RATES = new HashMap<>();
    private static final Map<UUID, Long> LAST_DENIAL = new HashMap<>();
    private static final SubscriptionWorkQueue WORK = new SubscriptionWorkQueue();
    private static final ScanJobs API_SCANS = new ScanJobs();
    /** Guards against a burst of viewers; time slices, not this count, normally bound the work. */
    private static final int WORK_ITEMS_PER_TICK = 16;
    private static final long INITIAL_SNAPSHOT_COST_NANOS = 300_000L;
    /** A due snapshot may wait this many ticks for budget before it is sent regardless. */
    private static final int MAX_SNAPSHOT_DEFERRAL_TICKS = 5;
    private static final int WORLD_SAMPLE_LIFETIME = 1200;
    private static final int ENCLOSURE_SAMPLE_LIFETIME = 2400;
    /** A bee check is a model of one moment; after this long it asks for a rescan. */
    private static final int APIARY_SAMPLE_LIFETIME = 6000;
    /** A village check reads one moment; villagers move on, so after this long it asks for a rescan. */
    private static final int VILLAGE_SAMPLE_LIFETIME = 6000;
    /** A wander check reads where the mob stood; after this long it asks for a rescan. */
    private static final int WANDER_SAMPLE_LIFETIME = 6000;
    /** An enderman teleport check reads where it stood; after this long it asks for a rescan. */
    private static final int TELEPORT_SAMPLE_LIFETIME = 6000;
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
                || world.plan.sampledAt() != worldSample.sampledAt()
                || world.plan.radius() > ObservatoryConfig.maxRadius.get()
                || clock - world.started >= WORLD_SAMPLE_LIFETIME
                || !mayInspectWorld(viewer, worldSample.layer()))) {
            snapshot = snapshot.withWorld(null);
        }
        var enclosure = subscription.enclosure;
        var enclosureSample = snapshot.enclosure();
        if (enclosureSample != null && (enclosure == null
                || enclosure.requestId() != enclosureSample.requestId()
                || enclosure.plan().sampledAt() != enclosureSample.sampledAt()
                || enclosure.inspectionRadius() > subscription.radius
                || clock - enclosure.started() >= ENCLOSURE_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withEnclosure(null);
        }
        var apiary = subscription.apiary;
        var apiarySample = snapshot.apiary();
        if (apiarySample != null && (apiary == null || apiary.requestId() != apiarySample.requestId()
                || apiary.sampledAt() != apiarySample.sampledAt()
                || clock - apiary.started() >= APIARY_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withApiary(null);
        }
        var village = subscription.village;
        var villageSample = snapshot.village();
        if (villageSample != null && (village == null || village.requestId() != villageSample.requestId()
                || village.sampledAt() != villageSample.sampledAt()
                || clock - village.started() >= VILLAGE_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withVillage(null);
        }
        var wander = subscription.wander;
        var wanderSample = snapshot.wander();
        if (wanderSample != null && (wander == null || wander.requestId() != wanderSample.requestId()
                || wander.sampledAt() != wanderSample.sampledAt()
                || clock - wander.started() >= WANDER_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withWander(null);
        }
        var teleport = subscription.teleport;
        var teleportSample = snapshot.teleport();
        if (teleportSample != null && (teleport == null || teleport.requestId() != teleportSample.requestId()
                || teleport.sampledAt() != teleportSample.sampledAt()
                || clock - teleport.started() >= TELEPORT_SAMPLE_LIFETIME)) {
            snapshot = snapshot.withTeleport(null);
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
            ScanFailures.report("SDK inspection", "viewer " + viewer.getUUID(), exception);
            return new InspectResult(InspectStatus.UNAVAILABLE, Optional.empty());
        }
    }

    public static StartResult startScan(ServerPlayer viewer, ScanRequest request) {
        Objects.requireNonNull(request, "request");
        if (!connectedViewer(viewer)) return rejected(StartStatus.UNAVAILABLE);
        if (!allowed(viewer)) return rejected(StartStatus.DENIED);
        if (request instanceof ScanRequest.World world) {
            if (world.layer() == WorldLayer.NONE
                    || world.yOffset() < -InspectionLimits.MAX_WORLD_OFFSET
                    || world.yOffset() > InspectionLimits.MAX_WORLD_OFFSET
                    || world.layer() == WorldLayer.GOLEM_SPAWN && world.selectedMob() == null) {
                return rejected(StartStatus.INVALID_REQUEST);
            }
            if (!mayInspectWorld(viewer, world.layer())) return rejected(StartStatus.DENIED);
        }
        if (!API_SCANS.canQueue(viewer)) return rejected(StartStatus.BUSY);
        var rates = RATES.computeIfAbsent(viewer.getUUID(), id -> new InspectionRateState());
        if (!rates.apiScanDue(clock)) return rejected(StartStatus.RATE_LIMITED);
        int radius = SubscriptionPolicy.boundedRadius(request.radius(), ObservatoryConfig.maxRadius.get());
        UUID id = API_SCANS.queue(viewer, request, radius, clock);
        rates.apiScanQueued(clock);
        return new StartResult(StartStatus.QUEUED, Optional.of(id));
    }

    public static Optional<ScanJob> scanStatus(ServerPlayer viewer, UUID id) {
        Objects.requireNonNull(id, "id");
        return connectedViewer(viewer) ? API_SCANS.status(viewer, id, clock) : Optional.empty();
    }

    public static boolean cancelScan(ServerPlayer viewer, UUID id) {
        Objects.requireNonNull(id, "id");
        return connectedViewer(viewer) && API_SCANS.cancel(viewer, id, clock);
    }

    private static StartResult rejected(StartStatus status) {
        return new StartResult(status, Optional.empty());
    }

    public static boolean canInspect(ServerPlayer viewer) {
        return connectedViewer(viewer) && allowed(viewer);
    }

    static boolean canReadJob(ServerPlayer viewer, ScanRequest request) {
        return connectedViewer(viewer) && allowed(viewer)
                && (!(request instanceof ScanRequest.World world) || mayInspectWorld(viewer, world.layer()));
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
            UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure, ApiaryData.Request apiary,
            VillageData.Request village, WanderData.Request wander, boolean resync) {
        handle(player, enabled, radius, selected, scan, world, enclosure, apiary, village, wander, null, resync);
    }

    public static void handle(ServerPlayer player, boolean enabled, int radius,
            UUID selected, ScanMode scan, WorldRequest world, EnclosureRequest enclosure, ApiaryData.Request apiary,
            VillageData.Request village, WanderData.Request wander, TeleportData.Request teleport, boolean resync) {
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
        // The viewer couldn't restore an overlay it was told it held; send everything in full.
        if (resync) subscription.sent.reset();
        // Never discard the newest request because a client/server clock differs.
        // Applying state and starting scans happen later under the work budget.
        subscription.rates.offer(clock, bounded, selected, scan, world, enclosure, apiary, village, wander, teleport);
    }

    public static void tick(MinecraftServer server) {
        clock++;
        long start = System.nanoTime();
        long budget = ObservatoryConfig.inspectionBudgetMicros.get() * 1_000L;
        long deadline = start + budget;
        if (clock % 20 == 0) API_SCANS.maintain(clock);
        // Share the budget in proportion to queued work, so one SDK job can't take half of
        // every tick from all panel viewers. Alternate which queue goes first; the second
        // also receives whatever time the first leaves unused.
        int viewers = WORK.size();
        int jobs = API_SCANS.pending();
        boolean jobsFirst = clock % 2 != 0;
        long firstDeadline = viewers + jobs == 0 ? deadline
                : start + budget * (jobsFirst ? jobs : viewers) / (viewers + jobs);
        if (jobsFirst) {
            int used = API_SCANS.drain(WORK_ITEMS_PER_TICK, firstDeadline, clock);
            WORK.drain(WORK_ITEMS_PER_TICK - used, deadline, (id, slice) -> process(server, id, slice));
        } else {
            int used = WORK.drain(WORK_ITEMS_PER_TICK, firstDeadline, (id, slice) -> process(server, id, slice));
            API_SCANS.drain(WORK_ITEMS_PER_TICK - used, deadline, clock);
        }
        LAST_DENIAL.entrySet().removeIf(entry -> SubscriptionPolicy.expired(clock, entry.getValue()));
        RATES.entrySet().removeIf(entry -> !SUBSCRIPTIONS.containsKey(entry.getKey())
                && entry.getValue().expired(clock));
    }

    private static SubscriptionWorkQueue.Result process(MinecraftServer server, UUID id, long deadline) {
        Subscription subscription = SUBSCRIPTIONS.get(id);
        if (subscription == null) return SubscriptionWorkQueue.Result.REMOVE;
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player == null || SubscriptionPolicy.expired(clock, subscription.renewedAt)) {
            setApiary(subscription, null);
            setVillage(subscription, null);
            setWander(subscription, null);
            setTeleport(subscription, null);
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
            if (subscription.scan != null) {
                notice(subscription, "Terrain estimate cleared because the server lowered the inspection radius.");
            }
            subscription.scan = null;
        }
        var enclosure = subscription.enclosure;
        if (enclosure != null) {
            String reason = null;
            if (clock - enclosure.started() >= ENCLOSURE_SAMPLE_LIFETIME) {
                reason = "Enclosure result expired. Use Rescan to refresh it.";
            } else if (enclosure.inspectionRadius() > subscription.radius) {
                reason = "Enclosure cleared because the inspection radius shrank.";
            } else if (enclosure.plan().scan() != null
                    && !ScanFactory.withinRadius(player, enclosure.anchor(), subscription.radius)) {
                reason = "Enclosure cleared because its boundary is now outside the inspection radius.";
            }
            if (reason != null) {
                subscription.enclosure = null;
                notice(subscription, reason);
            }
        }
        var apiary = subscription.apiary;
        if (apiary != null) {
            String reason = null;
            if (clock - apiary.started() >= APIARY_SAMPLE_LIFETIME) {
                reason = "Bee check expired. Use Rescan to refresh it.";
            } else if (!ScanFactory.withinRadius(player, apiary.scan().anchor(), subscription.radius)) {
                reason = "Bee check cleared because its hive is now outside the inspection radius.";
            }
            if (reason != null) {
                setApiary(subscription, null);
                notice(subscription, reason);
            }
        }
        var village = subscription.village;
        if (village != null) {
            String reason = null;
            if (clock - village.started() >= VILLAGE_SAMPLE_LIFETIME) {
                reason = "Village check expired. Use Rescan to refresh it.";
            } else if (!ScanFactory.withinRadius(player, village.scan().anchor(), subscription.radius)) {
                reason = "Village check cleared because its bell or villager is now outside the inspection radius.";
            }
            if (reason != null) {
                setVillage(subscription, null);
                notice(subscription, reason);
            }
        }
        var wander = subscription.wander;
        if (wander != null) {
            String reason = null;
            if (clock - wander.started() >= WANDER_SAMPLE_LIFETIME) {
                reason = "Wander odds expired. Check the mob again to refresh them.";
            } else if (!ScanFactory.withinRadius(player, wander.scan().anchor(), subscription.radius)) {
                reason = "Wander odds cleared because the mob is now outside the inspection radius.";
            }
            if (reason != null) {
                setWander(subscription, null);
                notice(subscription, reason);
            }
        }
        var teleport = subscription.teleport;
        if (teleport != null) {
            String reason = null;
            if (clock - teleport.started() >= TELEPORT_SAMPLE_LIFETIME) {
                reason = "Teleport odds expired. Check the enderman again to refresh them.";
            } else if (!ScanFactory.withinRadius(player, teleport.scan().anchor(), subscription.radius)) {
                reason = "Teleport odds cleared because the enderman is now outside the inspection radius.";
            }
            if (reason != null) {
                setTeleport(subscription, null);
                notice(subscription, reason);
            }
        }
        if (subscription.world != null) {
            var world = subscription.world;
            if (clock - world.started >= WORLD_SAMPLE_LIFETIME) {
                subscription.world = null;
                notice(subscription, "World layer expired. Use Refresh to sample it again.");
            } else if (world.plan.radius() > ObservatoryConfig.maxRadius.get()) {
                subscription.world = null;
                notice(subscription, "World layer cleared because the server lowered the inspection radius.");
            } else if (world.request.layer() == WorldLayer.SLIME_CHUNKS && !mayInspectWorld(player, world.request.layer())) {
                // Drop the buffered result before a new snapshot if access was revoked mid-scan.
                subscription.world = new WorldInspection(world.request, world.plan.withoutScan(ScanFactory.SLIME_DENIED),
                        world.started);
            }
        }
        boolean scanRunning = subscription.scan != null && !subscription.scan.complete();
        boolean worldRunning = subscription.world != null && subscription.world.running();
        boolean enclosureRunning = subscription.enclosure != null && subscription.enclosure.running();
        boolean apiaryRunning = subscription.apiary != null && subscription.apiary.scan().running();
        boolean villageRunning = subscription.village != null && subscription.village.scan().running();
        boolean wanderRunning = subscription.wander != null && subscription.wander.scan().running();
        boolean teleportRunning = subscription.teleport != null && subscription.teleport.scan().running();
        if (!subscription.rates.snapshotDue(clock) && !scanRunning && !worldRunning && !enclosureRunning && !apiaryRunning
                && !villageRunning && !wanderRunning && !teleportRunning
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
                if (query.apiary() != null) applyApiaryRequest(subscription, player, query.apiary());
                if (query.village() != null) applyVillageRequest(subscription, player, query.village());
                if (query.wander() != null) applyWanderRequest(subscription, player, query.wander());
                if (query.teleport() != null) applyTeleportRequest(subscription, player, query.teleport());
            }
            if (!subscription.initialized) return SubscriptionWorkQueue.Result.IDLE;
            Mob selected = MobInspector.selected(player, subscription.selected, subscription.radius);
            long gameTime = player.serverLevel().getGameTime();
            if (query != null && query.scan() != ScanMode.NONE) {
                String unavailable = ScanFactory.terrainTargetReason(player, selected);
                if (unavailable == null) {
                    subscription.scan = ScanFactory.terrain(player, subscription.radius, selected,
                            query.scan() == ScanMode.OPEN_GATES);
                } else {
                    notice(subscription, unavailable);
                }
            }
            if (subscription.scan != null) {
                String reason = ScanFactory.terrainInvalidReason(player, subscription.scan, selected, gameTime);
                if (reason != null) {
                    subscription.scan = null;
                    notice(subscription, reason);
                }
            }
            // Hold back the usual snapshot cost so building it stays inside the budget.
            boolean snapshotDue = subscription.rates.snapshotDue(clock);
            long reserve = snapshotDue ? Math.min(subscription.snapshotCostNanos,
                    Math.max(0, (deadline - System.nanoTime()) / 2)) : 0;
            advanceScans(subscription, player, deadline - reserve);
            if (snapshotDue && (System.nanoTime() < deadline
                    || subscription.rates.snapshotOverdue(clock, MAX_SNAPSHOT_DEFERRAL_TICKS))) {
                long began = System.nanoTime();
                Snapshot snapshot = MobInspector.snapshot(player, subscription.radius,
                        ObservatoryConfig.maxMobs.get(), subscription.selected, terrainSnapshot(subscription, selected))
                        .withWorld(subscription.world == null ? null : subscription.world.snapshot())
                        .withEnclosure(subscription.enclosure == null ? null : subscription.enclosure.snapshot())
                        .withApiary(subscription.apiary == null ? null : subscription.apiary.snapshot())
                        .withVillage(subscription.village == null ? null : subscription.village.snapshot())
                        .withWander(subscription.wander == null ? null : subscription.wander.snapshot())
                        .withTeleport(subscription.teleport == null ? null : subscription.teleport.snapshot());
                snapshot = InspectionNotices.withNotice(snapshot, subscription.notice);
                subscription.notice = null;
                // Finished overlays are referenced, not re-encoded, once the viewer holds them.
                PacketDistributor.sendToPlayer(player, new SnapshotPayload(snapshot,
                        subscription.sent.next(snapshot), subscription.radius));
                subscription.latest = new CachedObservation(player, subscription.selected, subscription.radius,
                        System.nanoTime(), snapshot);
                subscription.rates.snapshotSent(clock, ObservatoryConfig.refreshTicks.get());
                subscription.snapshotCostNanos = (subscription.snapshotCostNanos * 3 + System.nanoTime() - began) / 4;
            }
            return SubscriptionWorkQueue.Result.WORKED;
        } catch (RuntimeException exception) {
            // Custom entity/block implementations must not bring down the tick loop. Scanners
            // and mobs are isolated individually, so this is a failure outside both.
            ScanFailures.report("inspection snapshot", "viewer " + id, exception);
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
        var anchor = new BlockPos(request.x(), request.y(), request.z());
        Direction face = request.face() < 0 ? null : Direction.from3DDataValue(request.face());
        var plan = ScanFactory.enclosure(player, subscription.radius, anchor, face, subscription.selected);
        subscription.enclosure = new EnclosureInspection(anchor, subscription.radius, clock, request.requestId(), plan);
    }

    private static void applyApiaryRequest(Subscription subscription, ServerPlayer player, ApiaryData.Request request) {
        if (request.clear()) {
            setApiary(subscription, null);
            return;
        }
        var anchor = new BlockPos(request.x(), request.y(), request.z());
        var level = player.serverLevel();
        ApiaryScan scan;
        if (!ScanFactory.withinRadius(player, anchor, subscription.radius)) {
            scan = ApiaryScan.unavailable(anchor, "Move closer to check this hive.");
        } else {
            int area = Math.min(InspectionLimits.MAX_APIARY_RADIUS, ObservatoryConfig.maxRadius.get());
            scan = new ApiaryScan(level, anchor, area, request.fillHives());
        }
        setApiary(subscription, new ApiaryInspection(scan, clock, request.requestId(), level.getGameTime()));
    }

    /** Replaces the viewer's bee check, stopping any background work of the old one. */
    private static void setApiary(Subscription subscription, ApiaryInspection next) {
        if (subscription.apiary != null && subscription.apiary != next) subscription.apiary.scan().cancel();
        subscription.apiary = next;
    }

    private static void applyWanderRequest(Subscription subscription, ServerPlayer player, WanderData.Request request) {
        if (request.clear()) {
            setWander(subscription, null);
            return;
        }
        var level = player.serverLevel();
        var entity = request.mob() == null ? null : level.getEntity(request.mob());
        WanderScan scan;
        if (!(entity instanceof net.minecraft.world.entity.Mob mob) || !mob.isAlive()) {
            BlockPos at = entity == null ? player.blockPosition() : entity.blockPosition();
            scan = WanderScan.unavailable(request.mob(), "", at, WanderData.Status.UNKNOWN, "Select a loaded mob to check it.");
        } else if (!ScanFactory.withinRadius(player, mob.blockPosition(), subscription.radius)) {
            scan = WanderScan.unavailable(mob.getUUID(), "", mob.blockPosition(), WanderData.Status.UNKNOWN,
                    "Move closer to check this mob.");
        } else {
            scan = WanderScan.of(level, mob, Math.min(InspectionLimits.MAX_WANDER_RADIUS, ObservatoryConfig.maxRadius.get()));
        }
        setWander(subscription, new WanderInspection(scan, clock, request.requestId(), level.getGameTime()));
    }

    private static void applyTeleportRequest(Subscription subscription, ServerPlayer player, TeleportData.Request request) {
        if (request.clear()) {
            setTeleport(subscription, null);
            return;
        }
        var level = player.serverLevel();
        var entity = request.mob() == null ? null : level.getEntity(request.mob());
        TeleportScan scan;
        if (!(entity instanceof Mob mob) || !mob.isAlive()) {
            BlockPos at = entity == null ? player.blockPosition() : entity.blockPosition();
            scan = TeleportScan.unavailable(request.mob(), "", at, TeleportData.Status.UNKNOWN, "Select a loaded enderman to check it.");
        } else if (!(mob instanceof net.minecraft.world.entity.monster.EnderMan enderman)) {
            scan = TeleportScan.unavailable(mob.getUUID(), "", mob.blockPosition(), TeleportData.Status.UNSUPPORTED,
                    "Only endermen teleport this way.");
        } else if (!ScanFactory.withinRadius(player, mob.blockPosition(), subscription.radius)) {
            scan = TeleportScan.unavailable(mob.getUUID(), "", mob.blockPosition(), TeleportData.Status.UNKNOWN,
                    "Move closer to check this enderman.");
        } else {
            scan = TeleportScan.of(level, enderman, player);
        }
        setTeleport(subscription, new TeleportInspection(scan, clock, request.requestId(), level.getGameTime()));
    }

    /** Replaces the viewer's teleport check, stopping the old one. */
    private static void setTeleport(Subscription subscription, TeleportInspection next) {
        if (subscription.teleport != null && subscription.teleport != next) subscription.teleport.scan().cancel();
        subscription.teleport = next;
    }

    /** Replaces the viewer's wander check, releasing the old one's chunk references. */
    private static void setWander(Subscription subscription, WanderInspection next) {
        if (subscription.wander != null && subscription.wander != next) subscription.wander.scan().cancel();
        subscription.wander = next;
    }

    private static void applyVillageRequest(Subscription subscription, ServerPlayer player, VillageData.Request request) {
        if (request.clear()) {
            setVillage(subscription, null);
            return;
        }
        var level = player.serverLevel();
        int area = Math.min(InspectionLimits.MAX_VILLAGE_RADIUS, ObservatoryConfig.maxRadius.get());
        VillageScan scan;
        if (request.scope() == VillageData.Scope.VILLAGER) {
            var entity = request.villager() == null ? null : level.getEntity(request.villager());
            if (!(entity instanceof net.minecraft.world.entity.npc.Villager villager) || !villager.isAlive()) {
                BlockPos at = entity == null ? player.blockPosition() : entity.blockPosition();
                scan = VillageScan.unavailable(VillageData.Scope.VILLAGER, at, "Select a loaded villager to check it.");
            } else if (!ScanFactory.withinRadius(player, villager.blockPosition(), subscription.radius)) {
                scan = VillageScan.unavailable(VillageData.Scope.VILLAGER, villager.blockPosition(),
                        "Move closer to check this villager.");
            } else {
                scan = VillageScan.villager(level, villager, area);
            }
        } else {
            var anchor = new BlockPos(request.x(), request.y(), request.z());
            scan = ScanFactory.withinRadius(player, anchor, subscription.radius) ? VillageScan.bell(level, anchor, area)
                    : VillageScan.unavailable(VillageData.Scope.VILLAGE, anchor, "Move closer to check this bell.");
        }
        setVillage(subscription, new VillageInspection(scan, clock, request.requestId(), level.getGameTime()));
    }

    /** Replaces the viewer's village check, releasing the old one's chunk references. */
    private static void setVillage(Subscription subscription, VillageInspection next) {
        if (subscription.village != null && subscription.village != next) subscription.village.scan().cancel();
        subscription.village = next;
    }

    private static void advanceScans(Subscription subscription, ServerPlayer player, long deadline) {
        // Give each scanner a turn at the front of the shared tick budget. A failure ends
        // only the scanner that raised it; the others and the live mob list continue.
        var level = player.serverLevel();
        for (int step = 0; step < 7 && System.nanoTime() < deadline; step++) {
            switch ((int) ((clock + step) % 7)) {
                case 0 -> {
                    var world = subscription.world;
                    if (world == null) break;
                    try {
                        world.plan.advance(level, deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("World layer scan", world.request.layer().name(), failure);
                        subscription.world = null;
                        notice(subscription, "World layer stopped: a block couldn't be read safely. See the server log.");
                    }
                }
                case 1 -> {
                    var scan = subscription.scan;
                    if (scan == null || scan.complete()) break;
                    try {
                        scan.advance(level, deadline, ScanFactory.stepsPerVisit);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("terrain scan", "mob " + scan.origin().toShortString(), failure);
                        subscription.scan = null;
                        notice(subscription, "Terrain scan stopped: the world couldn't be read safely. See the server log.");
                    }
                }
                case 2 -> {
                    var enclosure = subscription.enclosure;
                    if (enclosure == null) break;
                    try {
                        enclosure.plan().advance(level, deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("enclosure scan", enclosure.anchor().toShortString(), failure);
                        subscription.enclosure = null;
                        notice(subscription, "Enclosure scan stopped: a block or animal couldn't be read safely. "
                                + "See the server log.");
                    }
                }
                case 3 -> {
                    var apiary = subscription.apiary;
                    if (apiary == null || !apiary.scan().running()) break;
                    try {
                        apiary.scan().advance(deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("bee check", apiary.scan().anchor().toShortString(), failure);
                        setApiary(subscription, null);
                        notice(subscription, "Bee check stopped: a block couldn't be read safely. See the server log.");
                    }
                }
                case 4 -> {
                    var village = subscription.village;
                    if (village == null || !village.scan().running()) break;
                    try {
                        village.scan().advance(deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("village check", village.scan().anchor().toShortString(), failure);
                        setVillage(subscription, null);
                        notice(subscription, "Village check stopped: a block or villager couldn't be read safely. "
                                + "See the server log.");
                    }
                }
                case 5 -> {
                    var wander = subscription.wander;
                    if (wander == null || !wander.scan().running()) break;
                    try {
                        wander.scan().advance(deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("wander check", wander.scan().anchor().toShortString(), failure);
                        setWander(subscription, null);
                        notice(subscription, "Wander check stopped: a block or mob couldn't be read safely. See the server log.");
                    }
                }
                case 6 -> {
                    var teleport = subscription.teleport;
                    if (teleport == null || !teleport.scan().running()) break;
                    try {
                        teleport.scan().advance(deadline);
                    } catch (RuntimeException failure) {
                        ScanFailures.report("teleport check", teleport.scan().anchor().toShortString(), failure);
                        setTeleport(subscription, null);
                        notice(subscription, "Teleport check stopped: a block or entity couldn't be read safely. See the server log.");
                    }
                }
                default -> { }
            }
        }
    }

    private static AreaScan terrainSnapshot(Subscription subscription, Mob selected) {
        var scan = subscription.scan;
        if (scan == null) return null;
        var result = scan.snapshot();
        if (scan.complete() && ScanFactory.movedFrom(scan, selected)) {
            var origin = scan.origin();
            result = InspectionNotices.withNotePrefix(result, "From the mob's earlier position at "
                    + origin.getX() + " " + origin.getY() + " " + origin.getZ() + ".");
        }
        return result;
    }

    private static void notice(Subscription subscription, String notice) {
        subscription.notice = InspectionNotices.join(subscription.notice, notice);
    }

    private static void applyWorldRequest(Subscription subscription, ServerPlayer player, WorldRequest request) {
        if (request.layer() == WorldLayer.NONE) {
            subscription.world = null;
            return;
        }
        var plan = ScanFactory.world(player, subscription.radius, subscription.selected, request.layer(), request.yOffset(),
                request.target());
        subscription.world = new WorldInspection(request, plan, clock);
    }

    public static void remove(UUID player) {
        removeSubscription(player);
        removeScanJobs(player);
        RATES.remove(player);
        LAST_DENIAL.remove(player);
    }

    public static void removeScanJobs(UUID player) {
        API_SCANS.removeViewer(player);
    }

    public static void clear() {
        SUBSCRIPTIONS.values().forEach(subscription -> {
            setApiary(subscription, null);
            setVillage(subscription, null);
            setWander(subscription, null);
            setTeleport(subscription, null);
        });
        ModelWorker.shutdown();
        SUBSCRIPTIONS.clear();
        RATES.clear();
        LAST_DENIAL.clear();
        WORK.clear();
        API_SCANS.clear();
        clock = 0;
        lastApiSnapshotTick = Long.MIN_VALUE;
    }

    private static void removeSubscription(UUID player) {
        Subscription removed = SUBSCRIPTIONS.remove(player);
        if (removed != null) {
            setApiary(removed, null);
            setVillage(removed, null);
            setWander(removed, null);
            setTeleport(removed, null);
        }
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
        setApiary(subscription, null);
        setVillage(subscription, null);
        setWander(subscription, null);
        setTeleport(subscription, null);
        subscription.latest = null;
        subscription.selected = null;
        subscription.initialized = false;
        subscription.notice = null;
        subscription.sent.reset();
    }

    private static boolean allowed(ServerPlayer player) {
        return privileged(player) || ObservatoryConfig.allowNonOperators.get();
    }

    private static boolean privileged(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        return SubscriptionPolicy.mayInspect(player.hasPermissions(2),
                server != null && server.isSingleplayerOwner(player.getGameProfile()), false);
    }

    static boolean mayInspectWorld(ServerPlayer player, WorldLayer layer) {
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
        private ApiaryInspection apiary;
        private VillageInspection village;
        private WanderInspection wander;
        private TeleportInspection teleport;
        private CachedObservation latest;
        /** Explanation carried by the next snapshot, then cleared. */
        private String notice;
        /** Overlays this viewer already holds. */
        private final OverlayDelta sent = new OverlayDelta();
        /** Smoothed cost of building and sending one snapshot. */
        private long snapshotCostNanos = INITIAL_SNAPSHOT_COST_NANOS;

        private Subscription(InspectionRateState rates) { this.rates = rates; }
    }

    private record CachedObservation(ServerPlayer viewer, UUID selected, int radius, long capturedAt, Snapshot snapshot) {}

    private record EnclosureInspection(BlockPos anchor, int inspectionRadius, long started,
            int requestId, ScanFactory.EnclosurePlan plan) {
        boolean running() { return !plan.complete(); }
        EnclosureView snapshot() { return plan.snapshot(requestId); }
    }

    private record ApiaryInspection(ApiaryScan scan, long started, int requestId, long sampledAt) {
        ApiaryData.View snapshot() { return scan.snapshot().withRequest(requestId, sampledAt); }
    }

    private record VillageInspection(VillageScan scan, long started, int requestId, long sampledAt) {
        VillageData.View snapshot() { return scan.snapshot().withRequest(requestId, sampledAt); }
    }

    private record WanderInspection(WanderScan scan, long started, int requestId, long sampledAt) {
        WanderData.View snapshot() { return scan.snapshot().withRequest(requestId, sampledAt); }
    }

    private record TeleportInspection(TeleportScan scan, long started, int requestId, long sampledAt) {
        TeleportData.View snapshot() { return scan.snapshot().withRequest(requestId, sampledAt); }
    }

    private record WorldInspection(WorldRequest request, ScanFactory.WorldPlan plan, long started) {
        boolean running() { return !plan.complete(); }
        WorldOverlay snapshot() { return plan.snapshot(request.requestId()); }
    }
}
