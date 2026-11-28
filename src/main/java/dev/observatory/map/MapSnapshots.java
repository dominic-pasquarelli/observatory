package dev.observatory.map;

import com.google.gson.Gson;
import dev.observatory.integration.SableMapMarkers;
import dev.observatory.model.InspectionLimits;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/** Collects live data on one server's tick thread and publishes immutable browser frames. */
final class MapSnapshots {
    private static final int FRAME_TICKS = 20;
    private static final int TILE_REFRESH_TICKS = 100;
    private static final int SAMPLE_RADIUS_CHUNKS = 4;
    private static final int MAX_TILES = 384;
    private static final int MAX_ANCHORS = 12;
    private static final int MAX_PLAYERS = 128;
    private static final int MAX_SHIPS = 96;
    private static final int MAX_ATTEMPTS_PER_TICK = 12;
    private static final int MAX_SAMPLES_PER_TICK = 2;
    private static final long SAMPLE_NANOS = 1_000_000;
    private static final List<ChunkPos> OFFSETS = offsets();
    private static final Gson JSON = new Gson();

    private final LinkedHashMap<TileKey, CachedTile> tiles = new LinkedHashMap<>(64, 0.75f, true);
    private final ArrayDeque<Sample> pending = new ArrayDeque<>();
    private List<WorldView> worlds = List.of();
    private Integration aeronautics = new Integration("aeronautics", "missing");
    private long tick;
    private volatile Publication published;

    void tick(MinecraftServer server) {
        boolean publish = tick++ % FRAME_TICKS == 0;
        if (publish) {
            refresh(server);
        }
        sample();
        if (publish) {
            published = new Publication(frame());
        }
    }

    byte[] json() {
        Publication publication = published;
        return publication == null ? null : publication.json();
    }

    private void refresh(MinecraftServer server) {
        var currentWorlds = new ArrayList<WorldView>();
        var anchors = new ArrayList<Anchor>();
        var shipAnchors = new ArrayList<Anchor>();
        var activeDimensions = new HashSet<ResourceKey<Level>>();
        String integrationStatus = "missing";
        int playerCount = 0;
        int shipCount = 0;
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
                if (surface) anchors.add(new Anchor(level, new ChunkPos(player.blockPosition())));
                playerCount++;
            }
            if (shipCount < MAX_SHIPS) {
                var ships = SableMapMarkers.read(level, MAX_SHIPS - shipCount);
                if (integrationStatus.equals("missing") || ships.status().equals("available")) {
                    integrationStatus = ships.status();
                }
                for (var ship : ships.markers()) {
                    if (!worldPosition(ship.x(), ship.y(), ship.z())) continue;
                    markers.add(new Marker("sable:" + ship.id(), "aeronautics", InspectionLimits.text(ship.label()),
                            ship.x(), ship.y(), ship.z(), ship.yaw()));
                    if (surface) {
                        shipAnchors.add(new Anchor(level,
                                new ChunkPos(BlockPos.containing(ship.x(), ship.y(), ship.z()))));
                    }
                    shipCount++;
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
            anchors.add(new Anchor(overworld, new ChunkPos(overworld.getSharedSpawnPos())));
        }
        anchors.addAll(shipAnchors);
        tiles.keySet().removeIf(key -> !activeDimensions.contains(key.dimension()));
        worlds = List.copyOf(currentWorlds);
        aeronautics = new Integration("aeronautics", integrationStatus);
        schedule(anchors);
    }

    private void schedule(List<Anchor> anchors) {
        pending.clear();
        var queued = new HashSet<TileKey>();
        int count = Math.min(anchors.size(), MAX_ANCHORS);
        int first = Math.floorMod((tick / FRAME_TICKS) * MAX_ANCHORS, anchors.size());
        for (ChunkPos offset : OFFSETS) {
            for (int index = 0; index < count; index++) {
                Anchor anchor = anchors.get((first + index) % anchors.size());
                int x = anchor.chunk().x + offset.x;
                int z = anchor.chunk().z + offset.z;
                var key = new TileKey(anchor.level().dimension(), ChunkPos.asLong(x, z));
                CachedTile old = tiles.get(key);
                if (old != null && tick - old.sampled() < TILE_REFRESH_TICKS) continue;
                if (queued.add(key)) pending.addLast(new Sample(anchor.level(), key, x, z));
            }
        }
    }

    private void sample() {
        long deadline = System.nanoTime() + SAMPLE_NANOS;
        int sampled = 0;
        for (int attempt = 0; attempt < MAX_ATTEMPTS_PER_TICK && sampled < MAX_SAMPLES_PER_TICK; attempt++) {
            if (attempt > 0 && System.nanoTime() >= deadline) break;
            Sample sample = pending.pollFirst();
            if (sample == null) break;
            var tile = MapTerrain.sample(sample.level(), sample.x(), sample.z());
            if (tile.isEmpty()) continue;
            tiles.put(sample.key(), new CachedTile(tick, tile.get()));
            if (tiles.size() > MAX_TILES) tiles.pollFirstEntry();
            sampled++;
        }
    }

    private Frame frame() {
        var byDimension = new LinkedHashMap<ResourceKey<Level>, List<MapTerrain.Tile>>();
        for (var entry : tiles.entrySet()) {
            byDimension.computeIfAbsent(entry.getKey().dimension(), key -> new ArrayList<>())
                    .add(entry.getValue().tile());
        }
        var dimensions = new ArrayList<Dimension>(worlds.size());
        for (WorldView world : worlds) {
            var worldTiles = byDimension.getOrDefault(world.dimension(), List.of());
            dimensions.add(new Dimension(world.dimension().location().toString(), world.center(),
                    List.copyOf(worldTiles), world.markers()));
        }
        return new Frame(1, System.currentTimeMillis(), List.copyOf(dimensions), List.of(aeronautics));
    }

    private static boolean worldPosition(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000;
    }

    private static List<ChunkPos> offsets() {
        var result = new ArrayList<ChunkPos>();
        for (int z = -SAMPLE_RADIUS_CHUNKS; z <= SAMPLE_RADIUS_CHUNKS; z++) {
            for (int x = -SAMPLE_RADIUS_CHUNKS; x <= SAMPLE_RADIUS_CHUNKS; x++) result.add(new ChunkPos(x, z));
        }
        result.sort(Comparator.comparingInt(offset -> offset.x * offset.x + offset.z * offset.z));
        return List.copyOf(result);
    }

    private record Anchor(ServerLevel level, ChunkPos chunk) {}
    private record TileKey(ResourceKey<Level> dimension, long chunk) {}
    private record Sample(ServerLevel level, TileKey key, int x, int z) {}
    private record CachedTile(long sampled, MapTerrain.Tile tile) {}
    private record WorldView(ResourceKey<Level> dimension, Center center, List<Marker> markers) {}
    private record Center(double x, double z) {}
    private record Marker(String id, String kind, String label, double x, double y, double z, Double yaw) {}
    private record Dimension(String id, Center center, List<MapTerrain.Tile> tiles, List<Marker> markers) {}
    private record Integration(String id, String status) {}
    private record Frame(int schemaVersion, long sampledAt, List<Dimension> dimensions, List<Integration> integrations) {}

    /** Browser workers share one encoding per published frame and never touch live objects. */
    private static final class Publication {
        private final Frame frame;
        private byte[] encoded;

        private Publication(Frame frame) { this.frame = frame; }

        synchronized byte[] json() {
            if (encoded == null) encoded = JSON.toJson(frame).getBytes(StandardCharsets.UTF_8);
            return encoded;
        }
    }
}
