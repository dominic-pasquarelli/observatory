package dev.observatory.map;

import dev.observatory.ObservatoryConfig;
import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.ObservatoryAirships;
import dev.observatory.integration.SableMapGeometry;
import dev.observatory.map.MapPublication.Center;
import dev.observatory.map.MapPublication.Dimension;
import dev.observatory.map.MapPublication.Frame;
import dev.observatory.map.MapPublication.Integration;
import dev.observatory.map.MapPublication.Marker;
import dev.observatory.model.InspectionLimits;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/** Collects live data on one server's tick thread and publishes immutable browser frames. */
final class MapSnapshots implements AutoCloseable {
    private static final int FRAME_TICKS = 20;
    private static final int MAX_SAMPLE_RADIUS = 8;
    private static final int MAX_TILES = 384;
    private static final int MAX_ANCHORS = 12;
    private static final int MAX_PLAYERS = 128;
    private static final int MAX_MODELS = 8;
    private static final int MAX_ATTEMPTS_PER_TICK = 12;
    private static final int MAX_SAMPLES_PER_TICK = 2;
    private static final List<List<ChunkPos>> OFFSETS = offsets();
    private final MapMaterials materials = new MapMaterials();
    private final MapAtlas atlas;
    private final MapCoverage coverage;
    private final MapCoverage detailCoverage;
    private final MapDetailStore detailStore;
    private final MapDetail details;
    // A successful capture renews a tile. Looking up scheduled candidates leaves their age alone.
    private final LinkedHashMap<TileKey, CachedTile> tiles = new LinkedHashMap<>(64);
    private final ArrayDeque<Sample> pending = new ArrayDeque<>();
    private final LinkedHashMap<ModelTarget, SableMapGeometry.Model> models = new LinkedHashMap<>();
    private final HullCapturePlan<ModelTarget> hulls = new HullCapturePlan<>();
    // Room for every live tile plus those replaced since the last encoding.
    private final MapPublication.TileJson tileJson = new MapPublication.TileJson(MAX_TILES + 128);
    private List<Anchor> activeAnchors = List.of();
    private List<WorldView> worlds = List.of();
    private Integration aeronautics = new Integration("aeronautics", "missing");
    private int liveDistance;
    private int liveRefreshTicks;
    private int detailChunksPerTick;
    private int overviewChunksPerTick;
    private long captureNanos;
    private long tick;
    private int modelCursor;
    private volatile MapPublication published;

    MapSnapshots(MapAtlas atlas, MapDetailStore detailStore) {
        this.atlas = atlas;
        this.coverage = new MapCoverage(atlas);
        this.detailStore = detailStore;
        this.detailCoverage = new MapCoverage(atlas, detailStore);
        this.details = new MapDetail(detailStore);
    }

    void tick(MinecraftServer server) {
        boolean publish = tick++ % FRAME_TICKS == 0;
        if (publish) {
            refresh(server);
        } else if (server.getTickCount() % AirshipTelemetry.INTERVAL_TICKS == 0) {
            retargetSamples(server);
        }
        long deadline = System.nanoTime() + captureNanos;
        sample(slice(deadline, captureNanos / 3));
        detailCoverage.sample(tick, slice(deadline, overviewChunksPerTick == 0 ? captureNanos : captureNanos / 2),
                detailChunksPerTick);
        coverage.sample(tick, deadline, overviewChunksPerTick);
        if (publish) {
            published = new MapPublication(buildFrame(), published, tileJson);
        }
    }

    private static long slice(long deadline, long duration) {
        return Math.min(deadline, System.nanoTime() + duration);
    }

    HttpPayload frame() {
        hulls.requested(System.nanoTime());
        var publication = published;
        return publication == null ? null : publication.payload();
    }

    MapHttp.PublishedPart part(MapHttp.PartQuery query) {
        if (query.part() == MapHttp.FramePart.MODELS) hulls.requested(System.nanoTime());
        var publication = published;
        if (publication == null) return null;
        return new MapHttp.PublishedPart(publication.sampledAt(), publication.part(query.part(), query.dimension()));
    }

    HttpPayload materials() {
        var publication = published;
        return publication == null ? null : materials.json(publication.materialKeys());
    }

    /** Releases resources held for material banks after the listener stops. */
    @Override
    public void close() { materials.close(); }

    MapDetail.View savedDetail(MapDetail.Query scope) { return details.view(scope); }
    MapAtlas.Snapshot savedDetailIndex(String dimension) { return details.indexSnapshot(dimension); }

    HttpPayload materials(List<MapDetail.View> views) {
        var publication = published;
        return publication == null ? null : materials.json(publication.materialKeys(views));
    }

    private void refresh(MinecraftServer server) {
        var currentWorlds = new ArrayList<WorldView>();
        var anchors = new ArrayList<Anchor>();
        var coverageAnchors = new ArrayList<MapCoverage.Anchor>();
        var detailAnchors = new ArrayList<MapCoverage.Anchor>();
        var shipAnchors = new ArrayList<Anchor>();
        var modelTargets = new ArrayList<ModelTarget>(MAX_MODELS);
        var activeDimensions = new HashSet<ResourceKey<Level>>();
        var shipsByDimension = new HashMap<String, List<State>>();
        var telemetry = ObservatoryAirships.latest(server);
        telemetry.ifPresent(frame -> {
            for (State ship : frame.airships()) {
                shipsByDimension.computeIfAbsent(ship.dimension(), key -> new ArrayList<>()).add(ship);
            }
        });
        int overviewDistance = ObservatoryConfig.mapOverviewDistance.get();
        int detailDistance = ObservatoryConfig.mapDetailDistance.get();
        liveDistance = ObservatoryConfig.liveDetailDistance.get();
        liveRefreshTicks = ObservatoryConfig.liveRefreshTicks.get();
        detailChunksPerTick = ObservatoryConfig.detailChunksPerTick.get();
        overviewChunksPerTick = ObservatoryConfig.overviewChunksPerTick.get();
        captureNanos = ObservatoryConfig.captureBudgetMicros.get() * 1_000L;
        int serverDistance = Math.clamp(server.getPlayerList().getViewDistance(), 2, MapCoverage.MAX_DISTANCE);
        int playerCount = 0;
        for (ServerLevel level : server.getAllLevels()) {
            activeDimensions.add(level.dimension());
            boolean surface = !level.dimensionType().hasCeiling();
            var markers = new ArrayList<Marker>();
            for (var player : level.players()) {
                if (playerCount >= MAX_PLAYERS) break;
                double x = player.getX();
                double y = player.getY();
                double z = player.getZ();
                if (!worldPosition(x, y, z)) continue;
                double yaw = player.getYRot();
                markers.add(new Marker("player:" + player.getUUID(), "player",
                        InspectionLimits.text(player.getGameProfile().getName()), x, y, z,
                        Double.isFinite(yaw) ? yaw : null));
                if (surface) {
                    var chunk = new ChunkPos(player.blockPosition());
                    anchors.add(new Anchor(level, chunk, player, null));
                    int distance = viewDistance(player, serverDistance);
                    if (player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracked) chunk = tracked.center();
                    coverageAnchors.add(new MapCoverage.Anchor(level, player.getUUID(), chunk,
                            overviewDistance == 0 ? distance : overviewDistance));
                    detailAnchors.add(new MapCoverage.Anchor(level, player.getUUID(), chunk,
                            detailDistance == 0 ? distance : detailDistance));
                }
                playerCount++;
            }
            var ships = shipsByDimension.getOrDefault(level.dimension().location().toString(), List.of());
            for (State ship : ships) {
                var pos = ship.position();
                markers.add(new Marker("sable:" + ship.id(), "aeronautics", ship.name(),
                        pos.x(), pos.y(), pos.z(), ship.headingDegrees()));
                if (modelTargets.size() < MAX_MODELS) modelTargets.add(new ModelTarget(level, ship.id()));
                if (surface) {
                    shipAnchors.add(new Anchor(level, airshipChunk(ship), null, ship.id()));
                }
            }

            Center center = level == server.overworld()
                    ? new Center(level.getSharedSpawnPos().getX() + 0.5, level.getSharedSpawnPos().getZ() + 0.5)
                    : new Center(0, 0);
            if (!markers.isEmpty()) center = new Center(markers.getFirst().x(), markers.getFirst().z());
            currentWorlds.add(new WorldView(level.dimension(), center, List.copyOf(markers)));
        }
        if (anchors.isEmpty()) {
            ServerLevel overworld = server.overworld();
            var spawn = new ChunkPos(overworld.getSharedSpawnPos());
            anchors.add(new Anchor(overworld, spawn, null, null));
            if (!overworld.dimensionType().hasCeiling()) {
                coverageAnchors.add(new MapCoverage.Anchor(overworld, null, spawn,
                        overviewDistance == 0 ? serverDistance : overviewDistance));
                detailAnchors.add(new MapCoverage.Anchor(overworld, null, spawn,
                        detailDistance == 0 ? serverDistance : detailDistance));
            }
        }
        anchors.addAll(shipAnchors);
        tiles.keySet().removeIf(key -> !activeDimensions.contains(key.dimension()));
        worlds = List.copyOf(currentWorlds);
        aeronautics = new Integration("aeronautics", telemetry.map(frame -> frame.availability()).orElse("unavailable"));
        refreshOneModel(modelTargets);
        int count = Math.min(anchors.size(), MAX_ANCHORS);
        int first = Math.floorMod((tick / FRAME_TICKS) * MAX_ANCHORS, anchors.size());
        var selected = new ArrayList<Anchor>(count);
        for (int index = 0; index < count; index++) selected.add(anchors.get((first + index) % anchors.size()));
        activeAnchors = selected;
        schedule(activeAnchors);
        coverage.refresh(coverageAnchors, tick / FRAME_TICKS);
        detailCoverage.refresh(detailAnchors, tick / FRAME_TICKS);
    }

    /** Meshes at most one due hull per refresh, and only while a client recently read hull geometry. */
    private void refreshOneModel(List<ModelTarget> targets) {
        models.keySet().retainAll(targets);
        hulls.retain(targets);
        if (!hulls.wanted(System.nanoTime())) return;
        int interval = ObservatoryConfig.airshipModelRefreshTicks.get();
        // The hull keeps its local coordinates as the separate pose stream moves it.
        for (int attempt = 0; attempt < targets.size(); attempt++) {
            ModelTarget target = targets.get(Math.floorMod(modelCursor++, targets.size()));
            if (!hulls.due(target, tick)) continue;
            var capture = SableMapGeometry.capture(target.level(), target.id());
            hulls.record(target, tick, interval, capture.overLimit());
            var model = capture.model();
            var previous = models.get(target);
            if (model == null) models.remove(target);
            else models.put(target, model.equals(previous) ? previous : model);
            return;
        }
    }

    private void retargetSamples(MinecraftServer server) {
        var ships = new HashMap<UUID, State>();
        ObservatoryAirships.latest(server).ifPresent(snapshot -> {
            for (State ship : snapshot.airships()) ships.put(ship.id(), ship);
        });
        var updated = new ArrayList<Anchor>(activeAnchors.size());
        for (Anchor anchor : activeAnchors) {
            var chunk = anchor.chunk();
            if (anchor.player() != null && anchor.player().serverLevel() == anchor.level()) {
                chunk = new ChunkPos(anchor.player().blockPosition());
            } else if (anchor.ship() != null) {
                var ship = ships.get(anchor.ship());
                if (ship != null && anchor.level().dimension().location().toString().equals(ship.dimension())) {
                    chunk = airshipChunk(ship);
                }
            }
            updated.add(chunk.equals(anchor.chunk()) ? anchor : new Anchor(anchor.level(), chunk, anchor.player(), anchor.ship()));
        }
        if (!updated.equals(activeAnchors)) {
            activeAnchors = updated;
            schedule(activeAnchors);
        }
    }

    private void schedule(List<Anchor> anchors) {
        pending.clear();
        var queued = new HashSet<TileKey>();
        for (ChunkPos offset : OFFSETS.get(liveDistance)) {
            for (Anchor anchor : anchors) {
                int x = anchor.chunk().x + offset.x;
                int z = anchor.chunk().z + offset.z;
                var key = new TileKey(anchor.level().dimension(), ChunkPos.asLong(x, z));
                CachedTile old = tiles.get(key);
                if (old != null && tick - old.sampled() < liveRefreshTicks) continue;
                if (queued.add(key)) pending.addLast(new Sample(anchor.level(), key, x, z));
            }
        }
    }

    private void sample(long deadline) {
        int sampled = 0;
        for (int attempt = 0; attempt < MAX_ATTEMPTS_PER_TICK && sampled < MAX_SAMPLES_PER_TICK; attempt++) {
            if (attempt > 0 && System.nanoTime() >= deadline) break;
            Sample sample = pending.pollFirst();
            if (sample == null) break;
            var tile = MapTerrain.sample(sample.level(), sample.x(), sample.z());
            if (tile.isEmpty()) continue;
            var capture = tile.get();
            var old = tiles.remove(sample.key());
            boolean changed = old == null || !old.tile().equals(capture);
            if (!changed) capture = old.tile();
            tiles.put(sample.key(), new CachedTile(tick, capture));
            String dimension = sample.key().dimension().location().toString();
            if (changed || !atlas.contains(dimension, capture.x(), capture.z())) atlas.observe(dimension, capture);
            if (changed || !detailStore.hasObservation(dimension, capture.x(), capture.z())) detailStore.observe(dimension, capture);
            if (tiles.size() > MAX_TILES) tiles.pollFirstEntry();
            sampled++;
        }
    }

    private Frame buildFrame() {
        var byDimension = new LinkedHashMap<ResourceKey<Level>, List<MapTerrain.Tile>>();
        for (var entry : tiles.entrySet()) {
            byDimension.computeIfAbsent(entry.getKey().dimension(), key -> new ArrayList<>())
                    .add(entry.getValue().tile());
        }
        var modelsByDimension = new HashMap<ResourceKey<Level>, List<SableMapGeometry.Model>>();
        models.forEach((target, model) -> modelsByDimension.computeIfAbsent(target.level().dimension(),
                key -> new ArrayList<>()).add(model));
        var dimensions = new ArrayList<Dimension>(worlds.size());
        for (WorldView world : worlds) {
            var worldTiles = byDimension.getOrDefault(world.dimension(), List.of());
            var airshipModels = modelsByDimension.getOrDefault(world.dimension(), List.of());
            dimensions.add(new Dimension(world.dimension().location().toString(), world.center(),
                    List.copyOf(worldTiles), world.markers(), List.copyOf(airshipModels)));
        }
        return new Frame(1, System.currentTimeMillis(), List.copyOf(dimensions), List.of(aeronautics));
    }

    /** The chunks around a player that Minecraft keeps loaded for them, as the map's surveys use it. */
    static int viewDistance(ServerPlayer player, int serverDistance) {
        if (player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned tracked) {
            return Math.clamp(tracked.viewDistance(), 2, MapCoverage.MAX_DISTANCE);
        }
        return Math.clamp(player.requestedViewDistance(), 2, serverDistance);
    }

    /** How many chunks around a player the saved-detail survey captures. */
    static int detailDistance(ServerPlayer player, MinecraftServer server) {
        int configured = ObservatoryConfig.mapDetailDistance.get();
        if (configured != 0) return configured;
        return viewDistance(player, Math.clamp(server.getPlayerList().getViewDistance(), 2, MapCoverage.MAX_DISTANCE));
    }

    private static boolean worldPosition(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000;
    }

    private static List<List<ChunkPos>> offsets() {
        var radii = new ArrayList<List<ChunkPos>>();
        for (int radius = 0; radius <= MAX_SAMPLE_RADIUS; radius++) {
            var result = new ArrayList<ChunkPos>();
            for (int z = -radius; z <= radius; z++) {
                for (int x = -radius; x <= radius; x++) result.add(new ChunkPos(x, z));
            }
            result.sort(Comparator.comparingInt(offset -> offset.x * offset.x + offset.z * offset.z));
            radii.add(List.copyOf(result));
        }
        return List.copyOf(radii);
    }

    private static ChunkPos airshipChunk(State ship) {
        var position = ship.position();
        return new ChunkPos(BlockPos.containing(position.x(), position.y(), position.z()));
    }

    private record Anchor(ServerLevel level, ChunkPos chunk, ServerPlayer player, UUID ship) {}
    private record TileKey(ResourceKey<Level> dimension, long chunk) {}
    private record Sample(ServerLevel level, TileKey key, int x, int z) {}
    private record CachedTile(long sampled, MapTerrain.Tile tile) {}
    private record ModelTarget(ServerLevel level, UUID id) {}
    private record WorldView(ResourceKey<Level> dimension, Center center, List<Marker> markers) {}
}
