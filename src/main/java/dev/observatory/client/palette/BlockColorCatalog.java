package dev.observatory.client.palette;

import dev.observatory.api.ObservatoryPalette.CatalogStatus;
import dev.observatory.api.ObservatoryPalette.Phase;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.SearchRank;
import dev.observatory.palette.SwatchIndex;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The colors of every registered block, read once from the client's models and textures and kept
 * as plain immutable data. Building it reads a few milliseconds' worth of blocks per client tick,
 * pauses while resources are loading, and starts again after a resource reload.
 */
public final class BlockColorCatalog {
    private static final Logger LOGGER = LoggerFactory.getLogger(BlockColorCatalog.class);
    private static final long BUDGET_NANOS = 4_000_000L;

    private static Phase phase = Phase.IDLE;
    private static List<Block> pending = List.of();
    private static int cursor;
    private static int skipped;
    private static int failures;
    private static List<BlockSwatch> built = new ArrayList<>();
    private static Map<String, String> names = new HashMap<>();
    private static SwatchExtractor extractor = new SwatchExtractor();
    private static SwatchIndex index = SwatchIndex.EMPTY;
    private static Map<String, String> readyNames = Map.of();
    private static boolean wanted;

    private BlockColorCatalog() {}

    private static Minecraft game() {
        var minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) throw new IllegalStateException("The block color catalog requires the client thread");
        return minecraft;
    }

    public static CatalogStatus status() {
        game();
        return new CatalogStatus(phase, phase == Phase.READY ? pending.size() : cursor, pending.size(), skipped);
    }

    /** Starts building the catalog if it is not built or being built. */
    public static void request() {
        game();
        wanted = true;
        if (phase == Phase.IDLE) start();
    }

    /** The finished catalog, or an empty one while it is still being built. */
    public static SwatchIndex index() {
        game();
        return index;
    }

    /** The block's name in the current language, or its ID when the catalog does not know it. */
    public static String name(String block) {
        game();
        return readyNames.getOrDefault(block, block);
    }

    /**
     * Blocks whose name or ID contains every word of {@code query}, best matches first: exact
     * names, then names starting with the query, then the rest, shorter names before longer ones.
     */
    public static List<BlockSwatch> search(String query, int limit) {
        game();
        String needle = query.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty() || limit <= 0) return List.of();
        String[] words = needle.split("\\s+");
        var found = new ArrayList<BlockSwatch>();
        for (BlockSwatch swatch : index.swatches()) {
            String name = readyNames.getOrDefault(swatch.block(), swatch.block()).toLowerCase(Locale.ROOT);
            String id = swatch.block();
            boolean every = true;
            for (String word : words) {
                if (!name.contains(word) && !id.contains(word)) {
                    every = false;
                    break;
                }
            }
            if (every) found.add(swatch);
        }
        found.sort(Comparator.<BlockSwatch>comparingInt(swatch -> rank(swatch, needle))
                .thenComparingInt(swatch -> name(swatch.block()).length())
                .thenComparing(swatch -> name(swatch.block()))
                .thenComparing(BlockSwatch.TIE_ORDER));
        return List.copyOf(found.subList(0, Math.min(limit, found.size())));
    }

    private static int rank(BlockSwatch swatch, String needle) {
        String name = readyNames.getOrDefault(swatch.block(), swatch.block()).toLowerCase(Locale.ROOT);
        return SearchRank.of(name, swatch.block(), needle);
    }

    /** Called every client tick; reads blocks within the tick budget while building. */
    public static void tick() {
        var minecraft = Minecraft.getInstance();
        if (phase == Phase.IDLE && wanted) start();
        if (phase != Phase.INDEXING || minecraft.getOverlay() != null) return;
        long deadline = System.nanoTime() + BUDGET_NANOS;
        while (cursor < pending.size() && System.nanoTime() < deadline) {
            Block block = pending.get(cursor++);
            try {
                BlockSwatch swatch = extractor.extract(block.defaultBlockState(), null, null);
                if (swatch == null) {
                    skipped++;
                    continue;
                }
                built.add(swatch);
                names.put(swatch.block(), block.getName().getString());
            } catch (RuntimeException exception) {
                skipped++;
                if (failures++ == 0) LOGGER.warn("Could not read the colors of {}", BuiltInRegistries.BLOCK.getKey(block), exception);
                else LOGGER.debug("Could not read the colors of {}", BuiltInRegistries.BLOCK.getKey(block), exception);
            }
        }
        if (cursor >= pending.size()) finish();
    }

    /**
     * The block under the crosshair, colored as it is placed: with its current state and the biome
     * tint at its position. Empty when no loaded block is targeted.
     */
    public static Optional<BlockSwatch> aimed() {
        var minecraft = game();
        if (minecraft.level == null || !(minecraft.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return Optional.empty();
        var position = hit.getBlockPos();
        if (!minecraft.level.hasChunkAt(position)) return Optional.empty();
        var state = minecraft.level.getBlockState(position);
        try {
            return Optional.ofNullable(new SwatchExtractor().extract(state, minecraft.level, position));
        } catch (RuntimeException exception) {
            LOGGER.debug("Could not read the colors of the aimed block at {}", position, exception);
            return Optional.empty();
        }
    }

    /** Drops everything read from the previous resources; a requested catalog is rebuilt. */
    public static void invalidate() {
        phase = Phase.IDLE;
        pending = List.of();
        cursor = 0;
        skipped = 0;
        failures = 0;
        built = new ArrayList<>();
        names = new HashMap<>();
        extractor = new SwatchExtractor();
        index = SwatchIndex.EMPTY;
        readyNames = Map.of();
    }

    private static void start() {
        invalidate();
        var blocks = new ArrayList<Block>();
        for (Block block : BuiltInRegistries.BLOCK) blocks.add(block);
        pending = List.copyOf(blocks);
        phase = Phase.INDEXING;
    }

    private static void finish() {
        index = new SwatchIndex(built);
        readyNames = Map.copyOf(names);
        built = new ArrayList<>();
        names = new HashMap<>();
        extractor = new SwatchExtractor();
        phase = Phase.READY;
        if (failures > 0) LOGGER.info("Read colors of {} blocks; {} could not be read", index.size(), failures);
    }
}
