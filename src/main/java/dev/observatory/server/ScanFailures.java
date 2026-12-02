package dev.observatory.server;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared policy for failures raised by other mods' blocks and entities during inspection.
 *
 * <p>A misbehaving implementation should degrade one cell, mob or scanner to an
 * explicit unknown result instead of ending the viewer's whole subscription. The
 * first failure for each source and exception type is logged with its stack trace;
 * repeats are logged at debug level so a periodic re-request cannot flood the log.
 */
final class ScanFailures {
    private static final Logger LOGGER = LoggerFactory.getLogger(ScanFailures.class);
    private static final int MAX_REMEMBERED = 256;
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private ScanFailures() {}

    /** Records a failure. Returns {@code true} when this signature was logged in full. */
    static boolean report(String context, String source, RuntimeException failure) {
        String signature = context + '|' + source + '|' + failure.getClass().getName();
        boolean first = REPORTED.size() < MAX_REMEMBERED && REPORTED.add(signature);
        if (first) {
            LOGGER.warn("Observatory {} failed for {}; showing it as unknown. Later repeats are logged at debug level.",
                    context, source, failure);
        } else {
            LOGGER.debug("Observatory {} failed again for {}", context, source, failure);
        }
        return first;
    }

    /** Registry identifier of a block state, without its properties. */
    static String describe(BlockState state) {
        if (state == null) return "an unknown block";
        try {
            return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        } catch (RuntimeException unavailable) {
            return state.getBlock().getClass().getName();
        }
    }

    /** Registry identifier of an entity type. */
    static String describe(Entity entity) {
        if (entity == null) return "an unknown entity";
        try {
            return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        } catch (RuntimeException unavailable) {
            return entity.getClass().getName();
        }
    }

    /** Test hook: forget logged signatures. */
    static void reset() {
        REPORTED.clear();
    }
}
