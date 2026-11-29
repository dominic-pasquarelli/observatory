package dev.observatory.server;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Captures loaded diagnostics on the owning server thread for one map region. */
public final class MapDiagnosticsProbe {
    public static final int MAX_MOBS = 64;
    private static final int MAX_MOBS_VISITED = 256;
    private static final int MAX_PATH_NODES = 128;

    private final AABB area;
    private final StructureAreaScan structureScan;
    private boolean mobsTruncated;

    public MapDiagnosticsProbe(ServerLevel level, BlockPos center, int radius, boolean structures) {
        int boundedRadius = InspectionLimits.radius(radius);
        area = new AABB(center.getX() - boundedRadius, level.getMinBuildHeight(), center.getZ() - boundedRadius,
                center.getX() + boundedRadius + 1, level.getMaxBuildHeight(), center.getZ() + boundedRadius + 1);
        structureScan = structures ? new StructureAreaScan(level, center, boundedRadius, false) : null;
    }

    /** Returns the closest mobs in the bounded sample, including mobs without a current path. */
    public List<MobPath> mobs(ServerLevel level) {
        List<Mob> candidates = new ArrayList<>();
        // The entity-section query visits only entities already loaded in this level.
        level.getEntities().get(EntityTypeTest.forClass(Mob.class), area, mob -> {
            candidates.add(mob);
            return candidates.size() < MAX_MOBS_VISITED
                    ? AbortableIterationConsumer.Continuation.CONTINUE : AbortableIterationConsumer.Continuation.ABORT;
        });
        mobsTruncated = candidates.size() == MAX_MOBS_VISITED;
        candidates.removeIf(mob -> !mob.isAlive() || !area.contains(mob.position()));
        mobsTruncated |= candidates.size() > MAX_MOBS;
        Vec3 center = area.getCenter();
        candidates.sort(Comparator.<Mob>comparingDouble(mob -> horizontalDistanceSquared(mob, center))
                .thenComparing(Mob::getUUID));
        return candidates.stream().limit(MAX_MOBS).map(MapDiagnosticsProbe::mobPath).toList();
    }

    public boolean mobsTruncated() {
        return mobsTruncated;
    }

    public void advanceStructures(ServerLevel level, long deadline, int steps) {
        if (structureScan != null) structureScan.advance(level, deadline, steps);
    }

    public StructureResult structures() {
        if (structureScan == null) return new StructureResult(true, "", List.of());
        var snapshot = structureScan.snapshot();
        return new StructureResult(snapshot.complete(), snapshot.note(), snapshot.structures());
    }

    private static double horizontalDistanceSquared(Mob mob, Vec3 center) {
        double dx = mob.getX() - center.x;
        double dz = mob.getZ() - center.z;
        return dx * dx + dz * dz;
    }

    private static MobPath mobPath(Mob mob) {
        var activePath = MobInspector.activePath(mob.getNavigation());
        var route = MobInspector.capturePath(mob, activePath, MAX_PATH_NODES);
        BlockPos destination = activePath == null ? null : activePath.getTarget();
        return new MobPath(mob.getUUID(), InspectionLimits.text(mob.getName().getString()),
                InspectionLimits.text(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString()),
                point(mob.position()), route.points(), route.nextIndex(),
                destination == null ? null : point(Vec3.atBottomCenterOf(destination)),
                route.truncated(), activePath != null && !activePath.canReach());
    }

    private static Point point(Vec3 value) {
        return new Point(value.x, value.y, value.z);
    }

    public record MobPath(UUID id, String name, String type, Point position, List<Point> path, int pathIndex,
            Point target, boolean pathTruncated, boolean partialPath) {
        public MobPath { path = List.copyOf(path); }
    }

    public record StructureResult(boolean complete, String note, List<StructureBox> boxes) {
        public StructureResult { boxes = List.copyOf(boxes); }
    }
}
