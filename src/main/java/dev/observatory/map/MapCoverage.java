package dev.observatory.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/** Incrementally surveys resident chunks around each player's view. */
final class MapCoverage {
    static final int MAX_DISTANCE = 32;
    private static final int MAX_ACTIVE_VIEWS = 12;
    private static final int MAX_ATTEMPTS = 64;
    private static final int RESCAN_DELAY = 20;
    private static final int MAX_RESCAN_DELAY = 160;
    private static final List<ChunkPos> OFFSETS = offsets();

    private final MapAtlas atlas;
    private final MapDetailStore details;
    private Map<UUID, Sweep> sweeps = new HashMap<>();
    private List<Sweep> active = List.of();
    private int turn;

    MapCoverage(MapAtlas atlas) { this(atlas, null); }

    MapCoverage(MapAtlas atlas, MapDetailStore details) {
        this.atlas = atlas;
        this.details = details;
    }

    void refresh(List<Anchor> anchors, long frame) {
        if (anchors.isEmpty()) {
            sweeps.clear();
            active = List.of();
            return;
        }
        var updated = new HashMap<UUID, Sweep>();
        var selected = new ArrayList<Sweep>();
        int count = Math.min(anchors.size(), MAX_ACTIVE_VIEWS);
        int first = Math.floorMod(frame * MAX_ACTIVE_VIEWS, anchors.size());
        for (int index = 0; index < anchors.size(); index++) {
            var anchor = anchors.get((first + index) % anchors.size());
            var sweep = sweeps.get(anchor.player());
            if (sweep == null || sweep.level != anchor.level() || sweep.distance != anchor.distance()) {
                sweep = new Sweep(anchor);
            }
            if (!anchor.center().equals(sweep.center)) {
                sweep.center = anchor.center();
                sweep.nextCycle = 0;
                sweep.delay = RESCAN_DELAY;
            }
            updated.put(anchor.player(), sweep);
            if (index < count) selected.add(sweep);
        }
        sweeps = updated;
        active = selected;
    }

    void sample(long tick, long deadline, int limit) {
        if (limit == 0 || active.isEmpty() || details != null && !details.canQueueSurvey()
                || active.stream().noneMatch(sweep -> tick >= sweep.nextCycle)) return;
        int sampled = 0;
        for (int attempt = 0; attempt < MAX_ATTEMPTS && sampled < limit; attempt++) {
            if (System.nanoTime() >= deadline) break;
            var sweep = active.get(Math.floorMod(turn++, active.size()));
            if (tick < sweep.nextCycle) continue;
            var offset = OFFSETS.get(sweep.cursor++);
            int x = sweep.center.x + offset.x;
            int z = sweep.center.z + offset.z;
            if (ChunkTrackingView.isInViewDistance(sweep.center.x, sweep.center.z, sweep.distance, x, z)
                    && capture(sweep, x, z)) {
                sampled++;
                sweep.captured = true;
            }
            if (sweep.cursor == sweep.limit) {
                sweep.cursor = 0;
                sweep.nextCycle = tick + sweep.delay;
                sweep.delay = sweep.captured ? RESCAN_DELAY : Math.min(MAX_RESCAN_DELAY, sweep.delay * 2);
                sweep.captured = false;
            }
        }
    }

    private boolean capture(Sweep sweep, int x, int z) {
        if (details == null) {
            if (atlas.contains(sweep.dimension, x, z)) return false;
            var tile = MapTerrain.sampleOverview(sweep.level, x, z);
            if (tile.isEmpty()) return false;
            atlas.observeOverview(sweep.dimension, tile.get());
        } else {
            if (details.hasObservation(sweep.dimension, x, z)) return false;
            var tile = MapTerrain.sample(sweep.level, x, z);
            if (tile.isEmpty()) return false;
            details.observe(sweep.dimension, tile.get());
            atlas.observe(sweep.dimension, tile.get());
        }
        return true;
    }

    private static List<ChunkPos> offsets() {
        var offsets = new ArrayList<ChunkPos>();
        for (int z = -MAX_DISTANCE; z <= MAX_DISTANCE; z++) {
            for (int x = -MAX_DISTANCE; x <= MAX_DISTANCE; x++) offsets.add(new ChunkPos(x, z));
        }
        // Each radius is a prefix of this shared list. Stay near the player first without
        // rebuilding a wide queue every time the view moves or the snapshots refresh.
        offsets.sort(Comparator.<ChunkPos>comparingInt(pos -> Math.max(Math.abs(pos.x), Math.abs(pos.z)))
                .thenComparingInt(pos -> pos.x * pos.x + pos.z * pos.z));
        return List.copyOf(offsets);
    }

    record Anchor(ServerLevel level, UUID player, ChunkPos center, int distance) {}

    private static final class Sweep {
        final ServerLevel level;
        final String dimension;
        final int distance;
        final int limit;
        ChunkPos center;
        int cursor;
        long nextCycle;
        int delay = RESCAN_DELAY;
        boolean captured;

        Sweep(Anchor anchor) {
            level = anchor.level();
            dimension = level.dimension().location().toString();
            distance = anchor.distance();
            int span = 2 * distance + 1;
            limit = span * span;
        }
    }
}
