package dev.observatory.integration;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Position;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where a site plan's block coordinates belong when Create Aeronautics' Sable is installed, without
 * a runtime dependency on Sable. An assembled ship keeps its blocks at fixed coordinates in Sable's
 * reserved plot grid; this names the ship holding such a block and maps its coordinates to where the
 * ship is drawn now, through Sable Companion. Read-only. Without Sable, or if its API doesn't match,
 * everything is a world block and ship sites can't be drawn.
 */
public final class SableSiteFrames {
    private static final Logger LOGGER = LoggerFactory.getLogger(SableSiteFrames.class);

    private SableSiteFrames() {}

    /** The frame of a block: {@code sable:<uuid>} for a ship's block, {@code sable:unknown} for an unidentified plot, or null for a world block. */
    public static @Nullable String shipFrame(Level level, BlockPos pos) {
        var probe = Installed.probe;
        if (probe == null) return null;
        try {
            if (!(boolean) probe.isInPlotGrid.invoke(probe.companion, level, pos.getX() >> 4, pos.getZ() >> 4)) return null;
            Object ship = probe.getContaining.invoke(probe.companion, level, (Vec3i) pos);
            UUID id = ship == null ? null : (UUID) probe.getUniqueId.invoke(ship);
            return id == null ? "sable:unknown" : "sable:" + id;
        } catch (InvocationTargetException failure) {
            rethrowSevere(failure);
            Installed.disable(failure.getCause());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Installed.disable(failure);
        }
        return null;
    }

    /**
     * Where the plot point (x, y, z) and the points one block along each axis from it are drawn
     * now: {ox, oy, oz, xx, xy, xz, yx, yy, yz, zx, zy, zz}, the drawn origin then the drawn X, Y
     * and Z unit steps. Null without Sable or when the point is not on a loaded ship.
     */
    public static double @Nullable [] basis(Level level, int x, int y, int z) {
        var probe = Installed.probe;
        if (probe == null) return null;
        try {
            if (!(boolean) probe.isInPlotGrid.invoke(probe.companion, level, x >> 4, z >> 4)) return null;
            Vec3 o = project(probe, level, new Vec3(x, y, z));
            Vec3 ex = project(probe, level, new Vec3(x + 1, y, z));
            Vec3 ey = project(probe, level, new Vec3(x, y + 1, z));
            Vec3 ez = project(probe, level, new Vec3(x, y, z + 1));
            if (o == null || ex == null || ey == null || ez == null) return null;
            // A point that didn't move is not on a ship the client knows about.
            if (o.distanceToSqr(x, y, z) < 1e-9 && ex.distanceToSqr(x + 1, y, z) < 1e-9) return null;
            return new double[] {o.x, o.y, o.z, ex.x - o.x, ex.y - o.y, ex.z - o.z, ey.x - o.x, ey.y - o.y, ey.z - o.z,
                    ez.x - o.x, ez.y - o.y, ez.z - o.z};
        } catch (InvocationTargetException failure) {
            rethrowSevere(failure);
            Installed.disable(failure.getCause());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Installed.disable(failure);
        }
        return null;
    }

    /** True when Sable Companion answered and ship sites can be identified and drawn. */
    public static boolean available() { return Installed.probe != null; }

    private static @Nullable Vec3 project(Probe probe, Level level, Vec3 point) throws ReflectiveOperationException {
        Object result = probe.project.invoke(probe.companion, level, (Position) point);
        return result instanceof Vec3 vec ? vec : null;
    }

    private static void rethrowSevere(InvocationTargetException failure) {
        if (failure.getCause() instanceof Error error && !(error instanceof LinkageError)) throw error;
    }

    private record Probe(Object companion, Method isInPlotGrid, Method getContaining, Method getUniqueId, Method project) {
        private static @Nullable Probe resolve() {
            Class<?> companionType;
            try {
                companionType = Class.forName("dev.ryanhcode.sable.companion.SableCompanion");
            } catch (ClassNotFoundException | LinkageError absent) {
                return null;
            }
            try {
                Object companion = companion(companionType);
                if (companion == null) throw new IllegalStateException("No Sable Companion instance");
                var access = Class.forName("dev.ryanhcode.sable.companion.SubLevelAccess");
                return new Probe(companion, companionType.getMethod("isInPlotGrid", Level.class, int.class, int.class),
                        companionType.getMethod("getContaining", Level.class, Vec3i.class), access.getMethod("getUniqueId"),
                        companionType.getMethod("projectOutOfSubLevel", Level.class, Position.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                logUnavailable(failure);
                return null;
            }
        }

        /** The active provider: the interface's INSTANCE, or Sable's HELPER as older builds name it. */
        private static @Nullable Object companion(Class<?> companionType) throws ReflectiveOperationException {
            try {
                Object instance = companionType.getField("INSTANCE").get(null);
                if (instance != null) return instance;
            } catch (NoSuchFieldException absent) {
                // Fall through to Sable's own field.
            }
            var sable = Class.forName("dev.ryanhcode.sable.Sable");
            return companionType.cast(sable.getField("HELPER").get(null));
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
        LOGGER.warn("Observatory cannot place site plans on Sable ships with this Sable runtime", failure);
    }
}
