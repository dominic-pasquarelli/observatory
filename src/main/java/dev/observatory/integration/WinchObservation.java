package dev.observatory.integration;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Snapshots one adjacent Simulated winch and at most its two already loaded endpoints. */
final class WinchObservation {
    private static final Logger LOGGER = LoggerFactory.getLogger(WinchObservation.class);
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final int MAX_POINTS = 4096;

    private WinchObservation() {}

    record Result(Map<String, Object> data, String reason) {}

    private static Result missing(String reason) {
        return new Result(null, reason);
    }

    static Result read(ServerLevel level, BlockPos computer, String side) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Winch reads require the owning server thread");
        var access = Installed.ACCESS;
        if (access == null) return missing("Unsupported ComputerCraft, Simulated or Sable version");
        try {
            Object container = access.sable.container.invoke(level);
            var computerEntity = access.sable.loadedEntity(level, container, computer);
            if (!access.computerDirection.type().parameterType(0).isInstance(computerEntity)) {
                return missing("Winch snapshots require a placed ComputerCraft computer");
            }
            var front = (Direction) access.computerDirection.invoke(computerEntity);
            Direction face = null;
            for (var candidate : Direction.values()) {
                if (side.equals(access.sideName.invoke(access.localSide.invoke(front, candidate)))) {
                    face = candidate;
                    break;
                }
            }
            if (face == null) return missing("No such computer side");
            var winchPos = computer.relative(face);
            var winch = access.sable.loadedEntity(level, container, winchPos);
            if (!access.rope.winchType.isInstance(winch)) return missing("No loaded Simulated rope winch on that side");
            return access.rope.read(level, container, access.sable, winch, winchPos);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            warn(failure);
            return missing("Winch snapshot unavailable");
        }
    }

    private static void warn(Throwable failure) {
        if (WARNED.compareAndSet(false, true)) LOGGER.warn("Simulated winch observations unavailable", failure);
    }

    private static final class Installed {
        private static final Access ACCESS = Access.resolve();
    }

    private record Access(MethodHandle computerDirection, MethodHandle localSide, MethodHandle sideName,
            SableAccess sable, RopeAccess rope) {
        private static Access resolve() {
            try {
                var lookup = MethodHandles.publicLookup();
                var computer = Class.forName("dan200.computercraft.shared.computer.blocks.ComputerBlockEntity");
                var direction = Class.forName("dan200.computercraft.shared.util.DirectionUtil");
                var side = Class.forName("dan200.computercraft.core.computer.ComputerSide");
                return new Access(lookup.findVirtual(computer, "getDirection", MethodType.methodType(Direction.class)),
                        lookup.findStatic(direction, "toLocal", MethodType.methodType(side, Direction.class, Direction.class)),
                        lookup.findVirtual(side, "getName", MethodType.methodType(String.class)),
                        SableAccess.resolve(lookup), RopeAccess.resolve(lookup));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                warn(failure);
                return null;
            }
        }
    }

    private record RopeAccess(Class<?> winchType, MethodHandle behavior, MethodHandle owned, MethodHandle block,
            MethodHandle craftId, MethodHandle point, MethodHandle points, MethodHandle goal, MethodHandle path,
            MethodHandle min, MethodHandle max, MethodHandle id, MethodHandle attachment, Object start, Object end) {
        private static RopeAccess resolve(MethodHandles.Lookup lookup) throws ReflectiveOperationException {
            String base = "dev.simulated_team.simulated.content.blocks.rope.";
            String server = base + "strand.server.";
            var winch = Class.forName(base + "rope_winch.RopeWinchBlockEntity");
            var holder = Class.forName(base + "RopeStrandHolderBlockEntity");
            var behavior = Class.forName(base + "RopeStrandHolderBehavior");
            var strand = Class.forName(server + "ServerRopeStrand");
            var attachment = Class.forName(server + "RopeAttachment");
            var endpoint = Class.forName(server + "RopeAttachmentPoint");
            var objectList = Class.forName("it.unimi.dsi.fastutil.objects.ObjectList");
            return new RopeAccess(winch, lookup.findVirtual(holder, "getBehavior", MethodType.methodType(behavior)),
                    lookup.findVirtual(behavior, "getOwnedStrand", MethodType.methodType(strand)),
                    lookup.findVirtual(attachment, "blockAttachment", MethodType.methodType(BlockPos.class)),
                    lookup.findVirtual(attachment, "subLevelID", MethodType.methodType(UUID.class)),
                    lookup.findVirtual(behavior, "getAttachmentPoint", MethodType.methodType(Vec3.class)),
                    lookup.findVirtual(strand, "getPoints", MethodType.methodType(objectList)),
                    lookup.findVirtual(strand, "getExtension", MethodType.methodType(double.class)),
                    lookup.findVirtual(strand, "getCurrentExtension", MethodType.methodType(double.class)),
                    lookup.findVirtual(winch, "getMinValue", MethodType.methodType(int.class)),
                    lookup.findVirtual(winch, "getMaxValue", MethodType.methodType(int.class)),
                    lookup.findVirtual(strand, "getUUID", MethodType.methodType(UUID.class)),
                    lookup.findVirtual(strand, "getAttachment", MethodType.methodType(attachment, endpoint)),
                    endpoint.getField("START").get(null), endpoint.getField("END").get(null));
        }

        private Result read(ServerLevel level, Object container, SableAccess sable, BlockEntity winch,
                BlockPos winchPos) throws Throwable {
            Object holder = behavior.invoke(winch);
            Object strand = holder == null ? null : owned.invoke(holder);
            if (strand == null) return missing("Winch has no loaded owned rope");
            int count = ((List<?>) points.invoke(strand)).size();
            double rest = restLength(count, (double) goal.invoke(strand));
            int low = (int) min.invoke(winch), high = (int) max.invoke(winch);
            if (!(id.invoke(strand) instanceof UUID rope) || !Double.isFinite(rest)
                    || low < 0 || high < low || rest < low || rest > high) return missing("Invalid deployed rope length");
            var snapshot = new LinkedHashMap<String, Object>();
            snapshot.put("id", rope.toString());
            snapshot.put("restLength", rest);
            snapshot.put("minLength", low);
            snapshot.put("maxLength", high);
            snapshot.put("tick", level.getGameTime());
            double measured = (double) path.invoke(strand);
            if (Double.isFinite(measured) && measured >= 0) snapshot.put("pathLength", measured);
            var first = readEndpoint(level, container, sable, attachment.invoke(strand, start));
            var last = readEndpoint(level, container, sable, attachment.invoke(strand, end));
            if (first != null) snapshot.put("start", first.details());
            if (last != null) snapshot.put("end", last.details());
            var load = payload(winchPos, first, last);
            if (load != null) snapshot.put("payload", load);
            else snapshot.put("payloadReason", "Opposite endpoint is not on a distinct loaded Sable craft");
            return new Result(Map.copyOf(snapshot), null);
        }

        private Endpoint readEndpoint(ServerLevel level, Object container, SableAccess sable, Object source) throws Throwable {
            if (source == null) return null;
            var pos = (BlockPos) block.invoke(source);
            var craft = (UUID) craftId.invoke(source);
            var entity = sable.loadedEntity(level, container, pos);
            if (!behavior.type().parameterType(0).isInstance(entity)) return null;
            Object holder = behavior.invoke(entity);
            if (holder == null || !(point.invoke(holder) instanceof Vec3 local) || !finite(local)) return null;
            if (craft == null) {
                if (container != null && (boolean) sable.inBounds.invoke(container, pos)) return null;
                return new Endpoint(pos, null, null, local, null);
            }
            return sable.movingEndpoint(container, pos, craft, local);
        }
    }

    private record SableAccess(MethodHandle container, MethodHandle inBounds, MethodHandle chunk, MethodHandle plot,
            MethodHandle getSublevel, MethodHandle sublevelPlot, MethodHandle removed, MethodHandle pose,
            MethodHandle project, MethodHandle pivot, MethodHandle position, MethodHandle orientation) {
        private static SableAccess resolve(MethodHandles.Lookup lookup) throws ReflectiveOperationException {
            String base = "dev.ryanhcode.sable.";
            var container = Class.forName(base + "api.sublevel.SubLevelContainer");
            var server = Class.forName(base + "api.sublevel.ServerSubLevelContainer");
            var sublevel = Class.forName(base + "sublevel.SubLevel");
            var plot = Class.forName(base + "sublevel.plot.LevelPlot");
            var sublevelAccess = Class.forName(base + "companion.SubLevelAccess");
            var pose = Class.forName(base + "companion.math.Pose3dc");
            return new SableAccess(
                    lookup.findStatic(container, "getContainer", MethodType.methodType(server, ServerLevel.class)),
                    lookup.findVirtual(container, "inBounds", MethodType.methodType(boolean.class, BlockPos.class)),
                    lookup.findVirtual(container, "getChunk", MethodType.methodType(LevelChunk.class, ChunkPos.class)),
                    lookup.findVirtual(container, "getPlot", MethodType.methodType(plot, ChunkPos.class)),
                    lookup.findVirtual(container, "getSubLevel", MethodType.methodType(sublevel, UUID.class)),
                    lookup.findVirtual(sublevel, "getPlot", MethodType.methodType(plot)),
                    lookup.findVirtual(sublevel, "isRemoved", MethodType.methodType(boolean.class)),
                    lookup.findVirtual(sublevelAccess, "logicalPose", MethodType.methodType(pose)),
                    lookup.findVirtual(pose, "transformPosition", MethodType.methodType(Vec3.class, Vec3.class)),
                    lookup.findVirtual(pose, "rotationPoint", MethodType.methodType(Vector3dc.class)),
                    lookup.findVirtual(pose, "position", MethodType.methodType(Vector3dc.class)),
                    lookup.findVirtual(pose, "orientation", MethodType.methodType(Quaterniondc.class)));
        }

        private BlockEntity loadedEntity(ServerLevel level, Object frame, BlockPos pos) throws Throwable {
            var loaded = frame != null && (boolean) inBounds.invoke(frame, pos)
                    ? (LevelChunk) chunk.invoke(frame, new ChunkPos(pos))
                    : level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (loaded == null) return null;
            var entity = loaded.getBlockEntities().get(pos);
            return entity == null || entity.isRemoved() ? null : entity;
        }

        private Endpoint movingEndpoint(Object frame, BlockPos pos, UUID craft, Vec3 local) throws Throwable {
            if (frame == null) return null;
            Object loaded = getSublevel.invoke(frame, craft);
            if (loaded == null || (boolean) removed.invoke(loaded)
                    || sublevelPlot.invoke(loaded) != plot.invoke(frame, new ChunkPos(pos))) return null;
            Object transform = pose.invoke(loaded);
            if (transform == null) return null;
            var center = (Vector3dc) pivot.invoke(transform);
            var world = (Vec3) project.invoke(transform, local);
            if (center == null || !finite(world)) return null;
            var relative = local.subtract(center.x(), center.y(), center.z());
            if (!finite(relative)) return null;
            var rotation = (Quaterniondc) orientation.invoke(transform);
            var origin = (Vector3dc) position.invoke(transform);
            Map<String, Object> payloadPose = null;
            if (rotation != null && origin != null && origin.isFinite()
                    && Double.isFinite(rotation.x()) && Double.isFinite(rotation.y())
                    && Double.isFinite(rotation.z()) && Double.isFinite(rotation.w())) {
                payloadPose = Map.of("position", Map.of("x", origin.x(), "y", origin.y(), "z", origin.z()),
                        "orientation", Map.of("x", rotation.x(), "y", rotation.y(), "z", rotation.z(), "w", rotation.w()));
            }
            return new Endpoint(pos, craft, relative, world, payloadPose);
        }
    }

    record Endpoint(BlockPos block, UUID craft, Vec3 local, Vec3 world, Map<String, Object> pose) {
        private Map<String, Object> details() {
            return craft == null ? Map.of("block", vector(Vec3.atLowerCornerOf(block)), "world", vector(world))
                    : Map.of("id", craft.toString(), "local", vector(local), "world", vector(world));
        }
    }

    static Map<String, Object> payload(BlockPos winch, Endpoint first, Endpoint last) {
        if (first == null || last == null || first.craft == null || last.craft == null || first.craft.equals(last.craft)) return null;
        boolean atFirst = winch.equals(first.block), atLast = winch.equals(last.block);
        if (atFirst == atLast) return null;
        var owner = atFirst ? first : last;
        var load = atFirst ? last : first;
        double drop = owner.world.y - load.world.y;
        double span = owner.world.distanceTo(load.world);
        if (!(drop > 0) || !Double.isFinite(span) || load.pose == null) return null;
        return Map.of("id", load.craft.toString(), "anchorY", load.world.y, "anchorLocalY", load.local.y,
                "span", span, "drop", drop, "pose", load.pose);
    }

    static double restLength(int points, double extensionGoal) {
        if (points < 2 || points > MAX_POINTS || !Double.isFinite(extensionGoal)
                || extensionGoal < 0 || extensionGoal > 1) return Double.NaN;
        return points - 2 + extensionGoal;
    }

    private static boolean finite(Vec3 point) {
        return point != null && Double.isFinite(point.x) && Double.isFinite(point.y) && Double.isFinite(point.z);
    }

    private static Map<String, Double> vector(Vec3 point) {
        return Map.of("x", point.x, "y", point.y, "z", point.z);
    }
}
