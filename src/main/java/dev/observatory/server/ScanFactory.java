package dev.observatory.server;

import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/** Shared construction and result projection for panel and SDK scans. */
final class ScanFactory {
    private static final String GOLEM_TARGET = "Select a loaded nearby villager to sample its golem attempt area.";
    private static final String TERRAIN_TARGET = "Select a loaded nearby ground mob to estimate traversable terrain.";
    static final String SLIME_DENIED = "Slime chunk classification is restricted by server settings.";
    static final String TERRAIN_LOST = "Terrain estimate cleared: the selected mob is unloaded, out of range, "
            + "or no longer uses ground navigation.";
    static final String TERRAIN_MOVED = "Terrain scan stopped because the mob moved away from where it started. "
            + "Scan again from its new position.";
    /** An unfinished terrain scan is abandoned after this long; a finished one stays visible longer. */
    static final long TERRAIN_RUNNING_TICKS = 600;
    static final long TERRAIN_RESULT_TICKS = 1200;
    /**
     * Scanners stop at their time slice's deadline rather than after a fixed step count. A fixture that must
     * observe a job mid-scan can cap the steps per visit, since a small scan may otherwise finish in one slice.
     */
    static volatile int stepsPerVisit = Integer.MAX_VALUE;

    private ScanFactory() {}

    static GeometryScan terrain(ServerPlayer player, int radius, Mob selected, boolean openGates) {
        return new GeometryScan(player.serverLevel(), selected, Math.min(radius, InspectionLimits.MAX_SCAN_RADIUS),
                player.blockPosition(), radius, openGates);
    }

    /** Null when a terrain estimate can start for this mob; otherwise a readable reason. */
    static String terrainTargetReason(ServerPlayer player, Mob mob) {
        return mob != null && MobInspector.loaded(player.serverLevel(), mob.blockPosition())
                && MobInspector.supportsGroundScan(mob) ? null : TERRAIN_TARGET;
    }

    /**
     * Shared validity rule for panel and SDK terrain scans. Null while the estimate stays
     * useful; otherwise why it should be dropped. A finished estimate survives the mob
     * walking away, because it still describes the terrain around its origin.
     */
    static String terrainInvalidReason(ServerPlayer player, GeometryScan scan, Mob mob, long gameTime) {
        if (terrainTargetReason(player, mob) != null) return TERRAIN_LOST;
        long age = gameTime - scan.sampledAt();
        if (!scan.complete()) {
            if (movedFrom(scan, mob)) return TERRAIN_MOVED;
            if (age > TERRAIN_RUNNING_TICKS) return "Terrain scan ran out of time. Scan again to retry.";
        } else if (age > TERRAIN_RESULT_TICKS) {
            return "Terrain estimate expired. Scan again to refresh it.";
        }
        return null;
    }

    static boolean movedFrom(GeometryScan scan, Mob mob) {
        return mob != null && scan.origin().distSqr(mob.blockPosition()) > 16;
    }

    static WorldPlan world(ServerPlayer player, int radius, UUID selected, WorldLayer layer, int yOffset) {
        return world(player, radius, selected, layer, yOffset, null);
    }

    /** {@code target} picks one spawner block for the spawner layer; other layers ignore it. */
    static WorldPlan world(ServerPlayer player, int radius, UUID selected, WorldLayer layer, int yOffset,
            BlockPoint target) {
        var level = player.serverLevel();
        var feet = player.blockPosition();
        long sampledAt = level.getGameTime();
        if (layer == WorldLayer.GOLEM_SPAWN) {
            return golem(player, radius, selected, yOffset);
        }
        if (layer == WorldLayer.STRUCTURES) {
            return new WorldPlan(layer, feet, radius, sampledAt, new StructureAreaScan(level, feet, radius), null, "");
        }
        if (layer == WorldLayer.SPAWNER) {
            // Every feet height is checked at once, so the spawner layer has no height offset.
            var picked = target == null ? null : new BlockPos(target.x(), target.y(), target.z());
            return new WorldPlan(layer, feet, radius, sampledAt, new SpawnerAreaScan(level, feet, radius, picked), null, "");
        }
        int worldRadius = Math.min(radius, InspectionLimits.MAX_WORLD_RADIUS);
        var origin = feet.atY(Math.clamp(feet.getY() + yOffset, level.getMinBuildHeight(), level.getMaxBuildHeight() - 1));
        if (layer.farmTiles()) {
            return new WorldPlan(layer, origin, worldRadius, sampledAt,
                    new FarmSpawnScan(level, origin, worldRadius, layer), null, "");
        }
        if (!SubscriptionService.mayInspectWorld(player, layer)) {
            return new WorldPlan(layer, origin, worldRadius, sampledAt, null, null, SLIME_DENIED);
        }
        return new WorldPlan(layer, origin, worldRadius, sampledAt,
                new WorldAreaScan(level, origin, worldRadius, layer), null, "");
    }

    private static WorldPlan golem(ServerPlayer player, int radius, UUID selected, int yOffset) {
        var level = player.serverLevel();
        var viewer = player.blockPosition();
        long sampledAt = level.getGameTime();
        int horizontal = InspectionLimits.GOLEM_RADIUS;
        int vertical = InspectionLimits.GOLEM_VERTICAL_RANGE;
        var mob = loadedMob(player, selected, radius);
        if (!(mob instanceof Villager villager)) {
            return new WorldPlan(WorldLayer.GOLEM_SPAWN, viewer, horizontal, sampledAt, null, null, GOLEM_TARGET);
        }
        var anchor = villager.blockPosition();
        int y = Math.clamp(anchor.getY() + Math.clamp(yOffset, -vertical, vertical),
                level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
        var origin = anchor.atY(y);
        var bounds = new BlockBounds(anchor.getX() - horizontal, anchor.getY() - vertical, anchor.getZ() - horizontal,
                anchor.getX() + horizontal, anchor.getY() + vertical, anchor.getZ() + horizontal);
        var scan = new WorldAreaScan(level, origin, horizontal, WorldLayer.GOLEM_SPAWN, anchor.getY(), viewer, radius);
        return new WorldPlan(WorldLayer.GOLEM_SPAWN, origin, horizontal, sampledAt, scan, bounds, "");
    }

    static EnclosurePlan enclosure(ServerPlayer player, int radius, BlockPos anchor, Direction face) {
        return enclosure(player, radius, anchor, face, null);
    }

    /** {@code selected} supplies walking rules only when no walking resident is near the boundary. */
    static EnclosurePlan enclosure(ServerPlayer player, int radius, BlockPos anchor, Direction face, UUID selected) {
        var level = player.serverLevel();
        boolean nearby = withinRadius(player, anchor, radius);
        boolean loaded = nearby && MobInspector.loaded(level, anchor);
        long sampledAt = level.getGameTime();
        if (loaded) {
            double distance = Math.sqrt(player.position().distanceToSqr(Vec3.atCenterOf(anchor)));
            // The whole square fits in the observation radius, including its diagonals.
            int extent = Math.clamp((int) ((radius - distance) / Math.sqrt(2)), 0,
                    InspectionLimits.MAX_ENCLOSURE_RADIUS);
            if (extent >= 2) {
                Mob chosen = loadedMob(player, selected, radius);
                return new EnclosurePlan(new EnclosureScan(level, anchor, extent, face, chosen), null, sampledAt);
            }
        }
        var point = new Point(anchor.getX() + 0.5, anchor.getY() + 0.5, anchor.getZ() + 0.5);
        var unavailable = new EnclosureView(EnclosureStatus.UNKNOWN, point, List.of(), List.of(), 0,
                nearby && !loaded ? "Boundary terrain is unavailable." : "Move closer to scan this enclosure.");
        return new EnclosurePlan(null, unavailable, sampledAt);
    }

    static boolean withinRadius(ServerPlayer player, BlockPos anchor, int radius) {
        return player.position().distanceToSqr(Vec3.atCenterOf(anchor)) <= (double) radius * radius;
    }

    static JobScan job(ServerPlayer viewer, ScanRequest request, int radius) {
        return switch (request) {
            case ScanRequest.Terrain terrain -> terrainJob(viewer, radius, terrain);
            case ScanRequest.World world -> worldJob(viewer, radius, world);
            case ScanRequest.Enclosure enclosure -> enclosureJob(viewer, radius, enclosure);
        };
    }

    private static JobScan terrainJob(ServerPlayer viewer, int radius, ScanRequest.Terrain request) {
        var mob = loadedMob(viewer, request.mob(), radius);
        if (mob == null || !MobInspector.supportsGroundScan(mob)) {
            throw new UnavailableTarget(TERRAIN_TARGET);
        }
        var scan = terrain(viewer, radius, mob, request.openGates());
        return new JobScan() {
            @Override String invalidReason(ServerPlayer player) {
                return terrainInvalidReason(player, scan, MobInspector.selected(player, request.mob(), radius),
                        player.serverLevel().getGameTime());
            }

            @Override boolean complete() { return scan.complete(); }
            @Override void advance(ServerLevel level, long deadline) { scan.advance(level, deadline, stepsPerVisit); }
            @Override ScanResult result() { return new ScanResult.Terrain(scan.snapshot()); }
        };
    }

    private static JobScan worldJob(ServerPlayer viewer, int radius, ScanRequest.World request) {
        var plan = world(viewer, radius, request.selectedMob(), request.layer(), request.yOffset());
        if (plan.scan() == null) throw new UnavailableTarget(plan.unavailable());
        return new JobScan() {
            @Override String invalidReason(ServerPlayer player) {
                if (request.layer() == WorldLayer.GOLEM_SPAWN
                        && !(loadedMob(player, request.selectedMob(), radius) instanceof Villager)) {
                    return GOLEM_TARGET;
                }
                return null;
            }

            @Override boolean complete() { return plan.complete(); }
            @Override void advance(ServerLevel level, long deadline) { plan.advance(level, deadline); }
            @Override ScanResult result() { return new ScanResult.World(plan.snapshot(0)); }
        };
    }

    private static JobScan enclosureJob(ServerPlayer viewer, int radius, ScanRequest.Enclosure request) {
        var point = request.anchor();
        var anchor = new BlockPos(point.x(), point.y(), point.z());
        Direction face = switch (request.face()) {
            case AUTO -> null;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
            case EAST -> Direction.EAST;
            case WEST -> Direction.WEST;
            case UP -> Direction.UP;
            case DOWN -> Direction.DOWN;
        };
        var plan = enclosure(viewer, radius, anchor, face);
        // A valid boundary starts in SCANNING; immediate completion means it could not be inspected.
        if (plan.complete()) throw new UnavailableTarget(plan.snapshot(0).note());
        return new JobScan() {
            @Override String invalidReason(ServerPlayer player) {
                if (!withinRadius(player, anchor, radius)) return "The enclosure boundary is outside inspection range.";
                var level = player.serverLevel();
                var chunk = level.getChunkSource().getChunkNow(anchor.getX() >> 4, anchor.getZ() >> 4);
                if (chunk == null || level.isOutsideBuildHeight(anchor) || !level.getWorldBorder().isWithinBounds(anchor)) {
                    return "Boundary terrain is unavailable.";
                }
                return EnclosureScan.anchorBlock(chunk.getBlockState(anchor)) ? null
                        : "Choose a loaded fence, wall, or closed fence gate.";
            }

            @Override boolean complete() { return plan.complete(); }
            @Override void advance(ServerLevel level, long deadline) { plan.advance(level, deadline); }
            @Override ScanResult result() { return new ScanResult.Enclosure(plan.snapshot(0)); }
        };
    }

    private static Mob loadedMob(ServerPlayer player, UUID selected, int radius) {
        var mob = MobInspector.selected(player, selected, radius);
        return mob != null && MobInspector.loaded(player.serverLevel(), mob.blockPosition()) ? mob : null;
    }

    static final class UnavailableTarget extends IllegalArgumentException {
        UnavailableTarget(String message) { super(message); }
    }

    abstract static class JobScan {
        /** Null while the scan's target remains usable. */
        abstract String invalidReason(ServerPlayer viewer);
        abstract boolean complete();
        abstract void advance(ServerLevel level, long deadline);
        abstract ScanResult result();
    }

    record WorldPlan(WorldLayer layer, BlockPos origin, int radius, long sampledAt, WorldScan scan,
            BlockBounds attemptBounds, String unavailable) {
        boolean complete() { return scan == null || scan.complete(); }

        void advance(ServerLevel level, long deadline) {
            if (!complete()) scan.advance(level, deadline, stepsPerVisit);
        }

        WorldPlan withoutScan(String reason) {
            return new WorldPlan(layer, origin, radius, sampledAt, null, attemptBounds, reason);
        }

        WorldOverlay snapshot(int requestId) {
            if (scan != null) {
                var result = scan.snapshot().withRequest(requestId, sampledAt);
                return attemptBounds == null ? result : result.withAttemptBounds(attemptBounds);
            }
            var point = new Point(origin.getX(), origin.getY(), origin.getZ());
            return new WorldOverlay(layer, point, radius, List.of(), true, unavailable, requestId, sampledAt);
        }
    }

    record EnclosurePlan(EnclosureScan scan, EnclosureView unavailable, long sampledAt) {
        boolean complete() { return scan == null || scan.complete(); }

        void advance(ServerLevel level, long deadline) {
            if (!complete()) scan.advance(level, deadline, stepsPerVisit);
        }

        EnclosureView snapshot(int requestId) {
            return (scan == null ? unavailable : scan.snapshot()).withRequest(requestId, sampledAt);
        }
    }
}
