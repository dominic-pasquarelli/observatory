package dev.observatory.seedmap;

import com.google.gson.Gson;
import dev.observatory.map.HttpPayload;
import dev.observatory.map.SeedExplorerRoutes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The seed explorer for one map session: predictions of biomes, structures and slime chunks from the running
 * worldgen, and a comparison with loaded chunks.
 *
 * <p>The server thread only captures {@link WorldgenView}s and reads loaded chunks for comparisons, within a small
 * budget each tick. Predictions run on {@link SeedWorker} threads. HTTP threads answer from caches and queue work;
 * a request whose answer is not ready receives {@code 202}. See ADR 0023.
 */
public final class SeedMapService implements SeedExplorerRoutes, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeedMapService.class);
    private static final Gson JSON = new Gson();
    private static final int SCHEMA = 1;
    private static final int VIEW_REFRESH_TICKS = 100;
    private static final long DRIFT_TICK_NANOS = TimeUnit.MICROSECONDS.toNanos(800);
    private static final long DRIFT_MAX_AGE = TimeUnit.SECONDS.toNanos(30);
    private static final long IDLE_NANOS = TimeUnit.SECONDS.toNanos(12);
    private static final long STRUCTURE_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(120);
    private static final int QUEUE = 256;

    private final SeedWorker worker;
    private final ConcurrentHashMap<String, Dimension> dimensions = new ConcurrentHashMap<>();
    private final Lru<SeedQuery.Drift, DriftState> drift = new Lru<>(48);
    private volatile Map<String, WorldgenView> views = Map.of();
    private long ticks;
    private DriftState reading;

    public SeedMapService(int threads) {
        worker = new SeedWorker("Observatory seed explorer ", threads, QUEUE);
    }

    /** Server thread: refreshes worldgen views and advances at most one loaded-chunk comparison. */
    public void tick(MinecraftServer server) {
        if (ticks++ % VIEW_REFRESH_TICKS == 0) refreshViews(server);
        advanceDrift(server);
    }

    private void refreshViews(MinecraftServer server) {
        var captured = new LinkedHashMap<String, WorldgenView>();
        for (ServerLevel level : server.getAllLevels()) {
            try {
                var view = WorldgenView.capture(level);
                captured.put(view.dimension(), view);
            } catch (RuntimeException failure) {
                LOGGER.debug("Observatory could not read worldgen for {}", level.dimension().location(), failure);
            }
        }
        views = Map.copyOf(captured);
        dimensions.keySet().removeIf(id -> !captured.containsKey(id));
    }

    @Override
    public Reply serve(Route route, String query, boolean manager) {
        return switch (route) {
            case SUMMARY -> summary(SeedQuery.summary(query), manager);
            case BIOMES -> biomes(SeedQuery.biomes(query));
            case STRUCTURES -> structures(SeedQuery.structures(query));
            case SLIME -> slime(SeedQuery.slime(query));
            case DRIFT -> drift(SeedQuery.drift(query));
        };
    }

    // ---- Summary ----

    private Reply summary(SeedQuery.Summary query, boolean manager) {
        if (query == null) return Reply.error(400, "Use dimension= with a dimension id.");
        var dimension = dimension(query.dimension());
        if (dimension == null) return unknownDimension();
        var catalog = catalog(dimension);
        if (catalog == null) return dimension.catalogError != null ? Reply.error(500, dimension.catalogError) : Reply.preparing();
        var view = views.getOrDefault(query.dimension(), dimension.view);
        return Reply.json(HttpPayload.of(json(summaryFrame(view, catalog, manager))));
    }

    private static Map<String, Object> summaryFrame(WorldgenView view, SeedCatalog catalog, boolean manager) {
        var frame = new LinkedHashMap<String, Object>();
        frame.put("schemaVersion", SCHEMA);
        frame.put("dimension", view.dimension());
        if (manager) frame.put("seed", Long.toString(view.seed()));
        frame.put("generator", view.generator().getClass().getSimpleName());
        frame.put("biomeSource", view.biomeSource().getClass().getSimpleName());
        frame.put("minY", view.minY());
        frame.put("maxY", view.maxY());
        frame.put("seaLevel", view.seaLevel());
        frame.put("structuresEnabled", view.structuresEnabled());
        frame.put("spawn", view.spawn() == null ? null
                : Map.of("x", view.spawn().getX(), "y", view.spawn().getY(), "z", view.spawn().getZ()));
        var biomes = new ArrayList<Map<String, Object>>(catalog.biomes.size());
        for (var biome : catalog.biomes) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", biome.id());
            entry.put("name", biome.name());
            entry.put("temperature", biome.temperature());
            entry.put("downfall", biome.downfall());
            entry.put("precipitation", biome.precipitation());
            entry.put("water", biome.water());
            if (biome.grass() != null) entry.put("grass", biome.grass());
            if (biome.foliage() != null) entry.put("foliage", biome.foliage());
            entry.put("categories", biome.categories());
            entry.put("possible", biome.possible());
            biomes.add(entry);
        }
        frame.put("biomes", biomes);
        var structures = new ArrayList<Map<String, Object>>(catalog.structures.size());
        for (var structure : catalog.structures) {
            structures.add(Map.of("id", structure.id(), "type", structure.type(), "step", structure.step()));
        }
        frame.put("structures", structures);
        var sets = new ArrayList<Map<String, Object>>(catalog.sets.size());
        for (var set : catalog.sets) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", set.id());
            entry.put("placement", set.placement());
            entry.put("kind", set.kind().name().toLowerCase(java.util.Locale.ROOT));
            if (set.spacing() > 0) {
                entry.put("spacing", set.spacing());
                entry.put("separation", set.separation());
            }
            entry.put("structures", set.structures());
            sets.add(entry);
        }
        frame.put("sets", sets);
        frame.put("slime", Map.of("available", catalog.slimeBiomes, "limits", SlimeChunks.limits(view, catalog)));
        frame.put("tiles", Map.of("biomeSamples", SeedTiles.BIOME_SAMPLES, "maxBiomeLevel", SeedTiles.MAX_BIOME_LEVEL,
                "structureChunks", SeedTiles.STRUCTURE_CHUNKS, "maxStructureLevel", SeedTiles.MAX_STRUCTURE_LEVEL,
                "slimeChunks", SeedTiles.SLIME_CHUNKS, "driftChunks", SeedTiles.DRIFT_CHUNKS,
                "cellLimit", StructurePredictor.CELL_LIMIT, "scanLimit", StructurePredictor.SCAN_LIMIT));
        return frame;
    }

    // ---- Biomes ----

    private Reply biomes(SeedQuery.Biomes query) {
        if (query == null) return Reply.error(400, "Use dimension, level (0–10), x, z and y (surface or a block Y).");
        var dimension = dimension(query.dimension());
        if (dimension == null) return unknownDimension();
        var catalog = catalog(dimension);
        if (catalog == null) return dimension.catalogError != null ? Reply.error(500, dimension.catalogError) : Reply.preparing();
        var ready = dimension.biomeTiles.get(query);
        if (ready != null) return Reply.json(ready);
        worker.request(query, () -> {
            if (dimension.biomeTiles.get(query) != null) return;
            char[] samples = BiomeSampler.sample(dimension.view, catalog, query);
            if (samples == null) return;
            var bytes = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (char sample : samples) bytes.putChar(sample);
            var frame = new LinkedHashMap<String, Object>();
            frame.put("schemaVersion", SCHEMA);
            frame.put("dimension", query.dimension());
            frame.put("level", query.level());
            frame.put("x", query.x());
            frame.put("z", query.z());
            frame.put("surface", query.surface());
            frame.put("y", BiomeSampler.quartY(dimension.view, query) * 4);
            frame.put("size", SeedTiles.BIOME_SAMPLES);
            frame.put("spacing", SeedTiles.biomeSpacing(query.level()));
            frame.put("biomes", Base64.getEncoder().encodeToString(bytes.array()));
            dimension.biomeTiles.put(query, HttpPayload.of(json(frame)));
        });
        return Reply.preparing();
    }

    // ---- Structures ----

    private Reply structures(SeedQuery.Structures query) {
        if (query == null) return Reply.error(400, "Use dimension, level (0–10), x and z.");
        var dimension = dimension(query.dimension());
        if (dimension == null) return unknownDimension();
        var catalog = catalog(dimension);
        if (catalog == null) return dimension.catalogError != null ? Reply.error(500, dimension.catalogError) : Reply.preparing();
        var tile = dimension.structureTiles.computeIfAbsent(query, StructureTile::new);
        tile.requestedAt = System.nanoTime();
        var enumeration = tile.enumeration;
        if (enumeration == null || tile.resolved < enumeration.candidates().size()) {
            worker.request(query, () -> advance(dimension, catalog, tile));
        }
        if (enumeration == null) return Reply.preparing();
        return Reply.json(HttpPayload.of(json(structureFrame(dimension.view, tile, enumeration))));
    }

    private void advance(Dimension dimension, SeedCatalog catalog, StructureTile tile) {
        if (System.nanoTime() - tile.requestedAt > IDLE_NANOS) return;
        if (tile.enumeration == null) {
            var enumeration = StructurePredictor.enumerate(dimension.view, catalog, tile.query);
            tile.outcomes = new StructurePredictor.Outcome[enumeration.candidates().size()];
            tile.enumeration = enumeration;
        }
        var candidates = tile.enumeration.candidates();
        long deadline = System.nanoTime() + STRUCTURE_SLICE_NANOS;
        int resolved = tile.resolved;
        while (resolved < candidates.size() && System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            var candidate = candidates.get(resolved);
            tile.outcomes[resolved] = outcome(dimension, catalog, candidate.set(), candidate.chunkX(), candidate.chunkZ());
            tile.resolved = ++resolved;
        }
        if (resolved < candidates.size()) worker.continueLater(tile.query, () -> advance(dimension, catalog, tile));
    }

    private StructurePredictor.Outcome outcome(Dimension dimension, SeedCatalog catalog, int set, int chunkX, int chunkZ) {
        var key = new OutcomeKey(set, chunkX, chunkZ);
        var known = dimension.outcomes.get(key);
        if (known != null) return known;
        var outcome = StructurePredictor.resolve(dimension.view, catalog, set, chunkX, chunkZ);
        if (outcome.error() != null) {
            LOGGER.debug("Observatory could not check {} at chunk {}, {}: {}", catalog.sets.get(set).id(), chunkX, chunkZ,
                    outcome.error());
        }
        dimension.outcomes.put(key, outcome);
        return outcome;
    }

    private static Map<String, Object> structureFrame(WorldgenView view, StructureTile tile,
            StructurePredictor.Enumeration enumeration) {
        int resolved = tile.resolved;
        var candidates = enumeration.candidates();
        var starts = new ArrayList<int[]>();
        var pending = new ArrayList<int[]>();
        var errors = new ArrayList<String>();
        for (int index = 0; index < candidates.size(); index++) {
            var candidate = candidates.get(index);
            if (index >= resolved) {
                pending.add(new int[]{candidate.set(), candidate.chunkX(), candidate.chunkZ()});
                continue;
            }
            var outcome = tile.outcomes[index];
            if (outcome.found()) {
                starts.add(new int[]{candidate.set(), outcome.structure(), candidate.chunkX(), candidate.chunkZ(),
                        outcome.x(), outcome.y(), outcome.z()});
            } else if (outcome.error() != null && errors.size() < 8) {
                errors.add(outcome.error());
            }
        }
        var frame = new LinkedHashMap<String, Object>();
        frame.put("schemaVersion", SCHEMA);
        frame.put("dimension", view.dimension());
        frame.put("level", tile.query.level());
        frame.put("x", tile.query.x());
        frame.put("z", tile.query.z());
        frame.put("chunks", SeedTiles.structureTileChunks(tile.query.level()));
        frame.put("complete", resolved >= candidates.size());
        frame.put("structuresEnabled", view.structuresEnabled());
        frame.put("candidates", candidates.size());
        frame.put("omitted", enumeration.omitted());
        frame.put("truncated", enumeration.truncated());
        frame.put("starts", starts);
        frame.put("pending", pending);
        frame.put("errors", errors);
        return frame;
    }

    // ---- Slime chunks ----

    private Reply slime(SeedQuery.Slime query) {
        if (query == null) return Reply.error(400, "Use dimension, x and z.");
        var dimension = dimension(query.dimension());
        if (dimension == null) return unknownDimension();
        var catalog = catalog(dimension);
        if (catalog == null) return dimension.catalogError != null ? Reply.error(500, dimension.catalogError) : Reply.preparing();
        var frame = new LinkedHashMap<String, Object>();
        frame.put("schemaVersion", SCHEMA);
        frame.put("dimension", query.dimension());
        frame.put("x", query.x());
        frame.put("z", query.z());
        frame.put("size", SeedTiles.SLIME_CHUNKS);
        frame.put("available", catalog.slimeBiomes);
        frame.put("chunks", Base64.getEncoder().encodeToString(SlimeChunks.tile(dimension.view.seed(), query)));
        return Reply.json(HttpPayload.of(json(frame)));
    }

    // ---- Drift ----

    private Reply drift(SeedQuery.Drift query) {
        if (query == null) return Reply.error(400, "Use dimension, x and z.");
        var dimension = dimension(query.dimension());
        if (dimension == null) return unknownDimension();
        if (catalog(dimension) == null) {
            return dimension.catalogError != null ? Reply.error(500, dimension.catalogError) : Reply.preparing();
        }
        var state = drift.computeIfAbsent(query, DriftState::new);
        state.requestedAt = System.nanoTime();
        var published = state.published;
        return published == null ? Reply.preparing() : Reply.json(published);
    }

    private void advanceDrift(MinecraftServer server) {
        if (reading == null) reading = nextDrift();
        if (reading == null) return;
        var state = reading;
        var dimension = dimensions.get(state.query.dimension());
        var catalog = dimension == null ? null : dimension.catalog;
        ServerLevel level = level(server, state.query.dimension());
        if (dimension == null || catalog == null || level == null) {
            reading = null;
            state.probe = null;
            return;
        }
        if (state.probe == null) state.probe = new DriftProbe(level, state.query);
        if (!state.probe.advance(System.nanoTime() + DRIFT_TICK_NANOS)) return;
        var probe = state.probe;
        state.probe = null;
        reading = null;
        state.comparing = true;
        long readAt = System.currentTimeMillis();
        var reads = probe.reads();
        int loaded = probe.loaded();
        boolean queued = worker.request(state, () -> {
            try {
                var result = DriftComparison.compare(dimension.view, catalog,
                        (set, x, z) -> outcome(dimension, catalog, set, x, z), reads);
                state.published = HttpPayload.of(json(driftFrame(state.query, readAt, loaded, result)));
                state.readAt = System.nanoTime();
            } finally {
                state.comparing = false;
            }
        });
        if (!queued) state.comparing = false;
    }

    private DriftState nextDrift() {
        long now = System.nanoTime();
        DriftState best = null;
        for (var state : drift.values()) {
            if (state.comparing || now - state.requestedAt > IDLE_NANOS) continue;
            if (state.published != null && now - state.readAt < DRIFT_MAX_AGE) continue;
            if (best == null || state.requestedAt > best.requestedAt) best = state;
        }
        return best;
    }

    private static Map<String, Object> driftFrame(SeedQuery.Drift query, long readAt, int loaded,
            DriftComparison.Result result) {
        var chunks = new ArrayList<int[]>(result.chunks().size());
        for (var chunk : result.chunks()) {
            chunks.add(new int[]{chunk.chunkX(), chunk.chunkZ(), chunk.samples(), chunk.differing(), chunk.storedBiome(),
                    chunk.predictedBiome()});
        }
        var structures = new ArrayList<int[]>(result.structures().size());
        for (var structure : result.structures()) {
            structures.add(new int[]{structure.status().ordinal(), structure.structure(), structure.chunkX(),
                    structure.chunkZ(), structure.x(), structure.y(), structure.z()});
        }
        var frame = new LinkedHashMap<String, Object>();
        frame.put("schemaVersion", SCHEMA);
        frame.put("dimension", query.dimension());
        frame.put("x", query.x());
        frame.put("z", query.z());
        frame.put("readAt", readAt);
        frame.put("loaded", loaded);
        frame.put("structuresCompared", result.structuresCompared());
        frame.put("chunks", chunks);
        frame.put("structures", structures);
        frame.put("errors", result.errors());
        return frame;
    }

    // ---- Shared ----

    private Dimension dimension(String id) {
        var view = views.get(id);
        if (view == null) return null;
        return dimensions.compute(id, (key, current) ->
                current != null && current.view.sameWorldgen(view) ? current : new Dimension(view));
    }

    /** The dimension's catalog, or null after queueing it to be built. */
    private SeedCatalog catalog(Dimension dimension) {
        var catalog = dimension.catalog;
        if (catalog != null || dimension.catalogError != null) return catalog;
        worker.request(dimension, () -> {
            if (dimension.catalog != null) return;
            try {
                dimension.catalog = new SeedCatalog(dimension.view);
            } catch (RuntimeException failure) {
                LOGGER.warn("Observatory could not read the worldgen registries for {}", dimension.view.dimension(), failure);
                dimension.catalogError = "The worldgen registries for this dimension could not be read. Check the server log.";
            }
        });
        return null;
    }

    private static ServerLevel level(MinecraftServer server, String dimension) {
        var id = ResourceLocation.tryParse(dimension);
        return id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    }

    private static Reply unknownDimension() { return Reply.error(404, "This dimension is not loaded."); }

    private static byte[] json(Object frame) { return JSON.toJson(frame).getBytes(StandardCharsets.UTF_8); }

    @Override
    public void close() {
        worker.close();
        dimensions.clear();
        drift.clear();
    }

    private record OutcomeKey(int set, int chunkX, int chunkZ) {}

    private static final class Dimension {
        final WorldgenView view;
        volatile SeedCatalog catalog;
        volatile String catalogError;
        final Lru<SeedQuery.Biomes, HttpPayload> biomeTiles = new Lru<>(1024);
        final Lru<SeedQuery.Structures, StructureTile> structureTiles = new Lru<>(384);
        final Lru<OutcomeKey, StructurePredictor.Outcome> outcomes = new Lru<>(200_000);

        Dimension(WorldgenView view) { this.view = view; }
    }

    private static final class StructureTile {
        final SeedQuery.Structures query;
        volatile StructurePredictor.Enumeration enumeration;
        StructurePredictor.Outcome[] outcomes;
        volatile int resolved;
        volatile long requestedAt = System.nanoTime();

        StructureTile(SeedQuery.Structures query) { this.query = query; }
    }

    private static final class DriftState {
        final SeedQuery.Drift query;
        volatile long requestedAt = System.nanoTime();
        volatile HttpPayload published;
        volatile long readAt;
        volatile boolean comparing;
        DriftProbe probe;

        DriftState(SeedQuery.Drift query) { this.query = query; }
    }
}
