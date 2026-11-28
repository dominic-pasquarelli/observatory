package dev.observatory.integration;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.model.InspectionLimits;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.level.ServerLevel;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Read-only map markers for loaded Sable sub-levels in an Aeronautics installation. */
public final class SableMapMarkers {
    private static final Logger LOGGER = LoggerFactory.getLogger(SableMapMarkers.class);
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final Result MISSING = new Result("missing", List.of(), false);
    private static final Result UNAVAILABLE = new Result("unavailable", List.of(), false);

    private SableMapMarkers() {}

    /** Reads at most {@code limit} loaded rows on the parent level's owning server thread. */
    public static Result read(ServerLevel level, int limit) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Sable markers require the owning server thread");
        if (!OptionalIntegrations.isModLoaded("aeronautics") || !OptionalIntegrations.isModLoaded("sable")) return MISSING;
        var access = Installed.ACCESS;
        if (access == null) return UNAVAILABLE;
        try {
            var container = access.getContainer.invoke(level);
            if (container == null) return UNAVAILABLE;
            var loaded = (List<?>) access.getAllSubLevels.invoke(container);
            int loadedRows = loaded.size();
            int rows = Math.clamp(limit, 0, loadedRows);
            var markers = new ArrayList<Marker>(rows);
            var ids = new HashSet<String>();
            var velocity = access.velocity();
            boolean hasPhysics = velocity != null && velocity.hasPhysics(container);
            for (int i = 0; i < rows; i++) {
                try {
                    var marker = access.marker(loaded.get(i), hasPhysics);
                    if (marker != null && ids.add(marker.id())) markers.add(marker);
                } catch (RuntimeException failure) {
                    // A failed row should not hide the other loaded sub-levels.
                }
            }
            return new Result("available", markers, loadedRows > rows);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            warnUnavailable(failure);
        }
        return UNAVAILABLE;
    }

    public record Result(String status, List<Marker> markers, boolean truncated) {
        public Result { markers = List.copyOf(markers); }
    }

    /** Parent-world physics pivot, local-to-parent orientation, and optional world-frame velocities. */
    public record Marker(String id, String label, double x, double y, double z, Double yaw,
            AirshipTelemetry.Orientation orientation, AirshipTelemetry.Vector linearVelocity,
            AirshipTelemetry.Vector angularVelocity) {}

    private static final class Installed {
        private static final Access ACCESS = Access.resolve();
    }

    private record Access(MethodHandle getContainer, MethodHandle getAllSubLevels, MethodHandle isRemoved,
            MethodHandle getUniqueId, MethodHandle getName, MethodHandle logicalPose, MethodHandle position,
            MethodHandle orientation, VelocityAccess velocity) {
        private static Access resolve() {
            try {
                var container = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
                var serverContainer = Class.forName("dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer");
                var subLevel = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
                var subLevelAccess = Class.forName("dev.ryanhcode.sable.companion.SubLevelAccess");
                var pose = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc");
                var lookup = MethodHandles.lookup();
                // Exact descriptors avoid resolving Sable's ClientLevel overloads on dedicated servers.
                return new Access(lookup.findStatic(container, "getContainer", MethodType.methodType(serverContainer, ServerLevel.class)),
                        lookup.findVirtual(container, "getAllSubLevels", MethodType.methodType(List.class)),
                        lookup.findVirtual(subLevel, "isRemoved", MethodType.methodType(boolean.class)),
                        lookup.findVirtual(subLevelAccess, "getUniqueId", MethodType.methodType(UUID.class)),
                        lookup.findVirtual(subLevelAccess, "getName", MethodType.methodType(String.class)),
                        lookup.findVirtual(subLevelAccess, "logicalPose", MethodType.methodType(pose)),
                        lookup.findVirtual(pose, "position", MethodType.methodType(Vector3dc.class)),
                        lookup.findVirtual(pose, "orientation", MethodType.methodType(Quaterniondc.class)),
                        VelocityAccess.resolve(lookup, serverContainer));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                warnUnavailable(failure);
                return null;
            }
        }

        private Marker marker(Object subLevel, boolean hasPhysics) throws Throwable {
            if (!isRemoved.type().parameterType(0).isInstance(subLevel) || (boolean) isRemoved.invoke(subLevel)) return null;
            if (!(getUniqueId.invoke(subLevel) instanceof UUID id)) return null;
            Object pose = logicalPose.invoke(subLevel);
            if (pose == null || !(position.invoke(pose) instanceof Vector3dc point)) return null;
            double x = point.x(), y = point.y(), z = point.z();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return null;
            String name = InspectionLimits.text((String) getName.invoke(subLevel)).strip();
            String label = name.isEmpty() ? "Sable sub-level" : name;
            var rotation = normalizedRotation(orientation.invoke(pose));
            var facing = rotation == null ? null
                    : new AirshipTelemetry.Orientation(rotation.x(), rotation.y(), rotation.z(), rotation.w());
            var body = hasPhysics ? velocity.body(subLevel) : null;
            var linear = body == null ? null : VelocityAccess.readVector(velocity.linear(), body);
            var angular = body == null ? null : VelocityAccess.readVector(velocity.angular(), body);
            return new Marker(id.toString(), label, x, y, z, yaw(rotation), facing, linear, angular);
        }
    }

    private record VelocityAccess(MethodHandle physicsSystem, MethodHandle getPipeline, Class<?> staticPipeline,
            MethodHandle getBody, MethodHandle valid, MethodHandle linear, MethodHandle angular) {
        private static VelocityAccess resolve(MethodHandles.Lookup lookup, Class<?> serverContainer) {
            try {
                var serverSubLevel = Class.forName("dev.ryanhcode.sable.sublevel.ServerSubLevel");
                var system = Class.forName("dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem");
                var pipeline = Class.forName("dev.ryanhcode.sable.api.physics.PhysicsPipeline");
                var staticPipeline = Class.forName("dev.ryanhcode.sable.physics.impl.none.StaticPhysicsPipeline");
                var handle = Class.forName("dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle");
                return new VelocityAccess(
                        lookup.findVirtual(serverContainer, "physicsSystem", MethodType.methodType(system)),
                        lookup.findVirtual(system, "getPipeline", MethodType.methodType(pipeline)),
                        staticPipeline,
                        lookup.findStatic(handle, "of", MethodType.methodType(handle, serverSubLevel)),
                        lookup.findVirtual(handle, "isValid", MethodType.methodType(boolean.class)),
                        resolveVector(lookup, handle, "getLinearVelocity"),
                        resolveVector(lookup, handle, "getAngularVelocity"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                return null;
            }
        }

        private static MethodHandle resolveVector(MethodHandles.Lookup lookup, Class<?> handle, String name) {
            try {
                return lookup.findVirtual(handle, name, MethodType.methodType(Vector3d.class, Vector3d.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                return null;
            }
        }

        private boolean hasPhysics(Object container) {
            try {
                var system = physicsSystem.invoke(container);
                var pipeline = system == null ? null : getPipeline.invoke(system);
                // Sable's non-physics pipeline returns zero from the interface's default getters.
                return pipeline != null && !staticPipeline.isInstance(pipeline) && (linear != null || angular != null);
            } catch (Throwable failure) {
                propagateUnexpectedError(failure);
                return false;
            }
        }

        private Object body(Object subLevel) {
            try {
                var body = getBody.invoke(subLevel);
                return body != null && (boolean) valid.invoke(body) ? body : null;
            } catch (Throwable failure) {
                propagateUnexpectedError(failure);
                return null;
            }
        }

        private static AirshipTelemetry.Vector readVector(MethodHandle getter, Object body) {
            if (getter == null) return null;
            try {
                // In the Sable physics grid one meter is one block. Both values are in parent-world axes.
                var velocity = (Vector3d) getter.invoke(body, new Vector3d());
                if (velocity == null || !velocity.isFinite()) return null;
                return new AirshipTelemetry.Vector(velocity.x(), velocity.y(), velocity.z());
            } catch (Throwable failure) {
                propagateUnexpectedError(failure);
                return null;
            }
        }
    }

    private static Quaterniond normalizedRotation(Object orientation) {
        if (!(orientation instanceof Quaterniondc rotation)) return null;
        double x = rotation.x(), y = rotation.y(), z = rotation.z(), w = rotation.w();
        double length = Math.hypot(Math.hypot(x, y), Math.hypot(z, w));
        if (!Double.isFinite(length) || length < 1e-12) return null;
        return new Quaterniond(x / length, y / length, z / length, w / length);
    }

    private static Double yaw(Quaterniondc rotation) {
        if (rotation == null) return null;
        var forward = rotation.transformPositiveZ(new Vector3d());
        double horizontal = Math.hypot(forward.x, forward.z);
        if (!Double.isFinite(horizontal) || horizontal < 1e-9) return null;
        // Minecraft yaw points south at 0 degrees and west at 90 degrees.
        return Math.toDegrees(Math.atan2(-forward.x, forward.z));
    }

    private static void propagateUnexpectedError(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
    }

    private static void warnUnavailable(Throwable failure) {
        if (WARNED.compareAndSet(false, true)) LOGGER.warn("Observatory cannot read map markers from this Sable runtime", failure);
    }
}
