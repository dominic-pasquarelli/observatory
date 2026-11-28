package dev.observatory.integration;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Classifies Sable's reserved plot coordinates without a runtime dependency on Sable. */
final class SableStationaryGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(SableStationaryGuard.class);

    private SableStationaryGuard() {}

    static boolean supports(Level level, BlockPos pos) {
        var probe = Installed.probe;
        if (probe == null) return false;
        try {
            return !(boolean) probe.isInPlotGrid.invoke(probe.companion, level, pos.getX() >> 4, pos.getZ() >> 4);
        } catch (InvocationTargetException failure) {
            var cause = failure.getCause();
            if (cause instanceof Error error && !(error instanceof LinkageError)) throw error;
            Installed.disable(cause);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Installed.disable(failure);
        }
        return false;
    }

    private record Probe(Object companion, Method isInPlotGrid) {
        private static Probe resolve() {
            try {
                // HELPER is the active provider. The companion library also offers a no-op default.
                var sable = Class.forName("dev.ryanhcode.sable.Sable");
                var companion = Class.forName("dev.ryanhcode.sable.companion.SableCompanion");
                return new Probe(companion.cast(sable.getField("HELPER").get(null)),
                        companion.getMethod("isInPlotGrid", Level.class, int.class, int.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logUnavailable(failure);
                return null;
            }
        }
    }

    private static final class Installed {
        private static volatile Probe probe = Probe.resolve();

        private static synchronized void disable(Throwable failure) {
            if (probe == null) return;
            probe = null;
            logUnavailable(failure);
        }
    }

    private static void logUnavailable(Throwable failure) {
        LOGGER.warn("Observatory cannot classify stationary block coordinates with this Sable runtime", failure);
    }
}
