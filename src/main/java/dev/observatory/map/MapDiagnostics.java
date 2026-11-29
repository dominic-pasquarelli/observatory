package dev.observatory.map;

import com.google.gson.Gson;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.server.MapDiagnosticsProbe;
import dev.observatory.server.MapDiagnosticsProbe.MobPath;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** A bounded request mailbox. Only the server tick thread consults live data. */
final class MapDiagnostics {
    private static final int RADIUS = 64;
    private static final int MAX_VIEWS = 4;
    private static final int MOB_INTERVAL = 12;
    private static final int STRUCTURE_INTERVAL = 160;
    private static final int STRUCTURE_STEPS = 8;
    private static final long STRUCTURE_NANOS = 600_000;
    private static final long IDLE_NANOS = TimeUnit.SECONDS.toNanos(12);
    private static final Gson JSON = new Gson();

    private final LinkedHashMap<Query, View> views = new LinkedHashMap<>(8, .75f, true);
    private long tick;

    byte[] json(Query query) {
        View view;
        synchronized (views) {
            view = views.computeIfAbsent(query, View::new);
            view.lastAccess = System.nanoTime();
            if (views.size() > MAX_VIEWS) views.pollFirstEntry();
        }
        Publication publication = view.published;
        return publication == null ? null : publication.json();
    }

    void tick(MinecraftServer server) {
        tick++;
        View view = nextView();
        if (view == null) return;
        Query query = view.query;
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, query.dimension()));
        if (level == null) {
            if (view.level != null || view.published == null) {
                view.level = null;
                view.probe = null;
                publish(view, List.of(), false, List.of(), false, "This dimension is unavailable.");
            }
            return;
        }
        boolean changed = view.level != level || view.published == null;
        if (changed) {
            view.level = level;
            view.probe = probe(level, query);
            view.nextMobs = 0;
            view.nextStructures = 0;
            view.structures = null;
        }
        if (query.mobs() && tick >= view.nextMobs) {
            view.mobs = view.probe.mobs(level);
            view.mobsTruncated = view.probe.mobsTruncated();
            view.nextMobs = tick + MOB_INTERVAL;
            changed = true;
        }
        var structures = view.structures;
        if (query.structures()) {
            if (view.nextStructures != 0 && tick >= view.nextStructures) {
                view.probe = probe(level, query);
                view.nextStructures = 0;
            }
            if (view.nextStructures == 0) {
                view.probe.advanceStructures(level, System.nanoTime() + STRUCTURE_NANOS, STRUCTURE_STEPS);
                var sample = view.probe.structures();
                if (sample.complete() || structures == null || !structures.complete()) {
                    structures = sample;
                    view.structures = sample;
                    changed = true;
                }
                if (sample.complete()) view.nextStructures = tick + STRUCTURE_INTERVAL;
            }
        }
        if (changed) {
            publish(view, view.mobs, view.mobsTruncated, structures == null ? List.of() : structures.boxes(),
                    structures == null || structures.complete(), structures == null ? "" : structures.note());
        }
    }

    private View nextView() {
        synchronized (views) {
            long now = System.nanoTime();
            views.values().removeIf(view -> now - view.lastAccess >= IDLE_NANOS);
            View next = null;
            for (View candidate : views.values()) {
                if (next == null || candidate.lastSample < next.lastSample) next = candidate;
            }
            if (next != null) next.lastSample = tick;
            return next;
        }
    }

    private static MapDiagnosticsProbe probe(ServerLevel level, Query query) {
        return new MapDiagnosticsProbe(level, new BlockPos(query.x(), level.getSeaLevel(), query.z()), RADIUS,
                query.structures());
    }

    private static void publish(View view, List<MobPath> mobs, boolean mobsTruncated, List<StructureBox> boxes,
            boolean complete, String note) {
        Query query = view.query;
        view.published = new Publication(new Frame(1, System.currentTimeMillis(), query.dimension().toString(),
                query.x(), query.z(), RADIUS, List.copyOf(mobs), mobsTruncated, List.copyOf(boxes), complete, note));
    }

    record Query(ResourceLocation dimension, int x, int z, boolean mobs, boolean structures) {
        static Query parse(String raw) {
            if (raw == null || raw.length() > 512) return null;
            var terms = raw.split("&", -1);
            if (terms.length != 4) return null;
            var values = new HashMap<String, String>();
            try {
                for (String term : terms) {
                    int separator = term.indexOf('=');
                    if (separator < 1 || values.putIfAbsent(term.substring(0, separator),
                            URLDecoder.decode(term.substring(separator + 1), StandardCharsets.UTF_8)) != null) return null;
                }
                String dimension = values.getOrDefault("dimension", "");
                var id = ResourceLocation.tryParse(dimension);
                if (dimension.length() > 256 || id == null || !id.toString().equals(dimension)) return null;
                int x = Integer.parseInt(values.get("x"));
                int z = Integer.parseInt(values.get("z"));
                if (Math.abs((long) x) > 30_000_000 - RADIUS || Math.abs((long) z) > 30_000_000 - RADIUS) return null;
                return switch (values.getOrDefault("layers", "")) {
                    case "mobs" -> new Query(id, x, z, true, false);
                    case "structures" -> new Query(id, x, z, false, true);
                    case "mobs,structures" -> new Query(id, x, z, true, true);
                    default -> null;
                };
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
    }

    private static final class View {
        final Query query;
        long lastAccess;
        long lastSample;
        long nextMobs;
        long nextStructures;
        ServerLevel level;
        MapDiagnosticsProbe probe;
        List<MobPath> mobs = List.of();
        boolean mobsTruncated;
        MapDiagnosticsProbe.StructureResult structures;
        volatile Publication published;

        View(Query query) { this.query = query; }
    }

    private record Frame(int schemaVersion, long sampledAt, String dimension, int x, int z, int radius,
            List<MobPath> mobs, boolean mobsTruncated, List<StructureBox> structures, boolean structuresComplete,
            String structureNote) {}

    private static final class Publication {
        private final Frame frame;
        private byte[] encoded;

        Publication(Frame frame) { this.frame = frame; }

        synchronized byte[] json() {
            if (encoded == null) encoded = JSON.toJson(frame).getBytes(StandardCharsets.UTF_8);
            return encoded;
        }
    }
}
