package dev.observatory.server;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Tile;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Bounded geometry estimate. Both passes share the same sampled block states. */
final class GeometryScan {
    private static final int CONNECTED = 0;
    private static final int BLOCKED = 1;
    private static final int UNKNOWN = 2;
    private static final int OPEN_GATE_ACCESS = 3;
    private static final int MAX_SAMPLED_BLOCKS = 32768;
    private static final double EPSILON = 1.0e-6;
    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
    private static final int[] ELEVATIONS = {0, 1, -1};
    /** Collision lookup used by the scan; tests substitute a failing reader for one block. */
    static final ShapeReader WORLD_SHAPES = BlockState::getCollisionShape;

    private final UUID mob;
    private final BlockPos origin;
    private final BlockPos viewer;
    private final int radius;
    private final int viewRadius;
    private final long sampledAt;
    private final double halfWidth;
    private final double height;
    private final boolean compareGates;
    private final ShapeReader shapes;
    private String unsupportedBlock;
    private final Map<BlockPos, BlockState> sampled = new HashMap<>();
    private final LinkedHashMap<BlockPos, Tile> tiles = new LinkedHashMap<>();
    private final Set<BlockPos> currentAccess = new HashSet<>();
    private final Set<BlockPos> newlyReachableGates = new HashSet<>();
    private final BlockPos seed;
    private Pass pass;
    private int additional;
    private boolean truncated;
    private boolean complete;
    private boolean comparisonUnavailable;

    GeometryScan(ServerLevel level, Mob entity, int radius, BlockPos viewer, int viewRadius) {
        this(level, entity, radius, viewer, viewRadius, false);
    }

    GeometryScan(ServerLevel level, Mob entity, int radius, BlockPos viewer, int viewRadius,
            boolean openGates) {
        this(level, entity, radius, viewer, viewRadius, openGates, WORLD_SHAPES);
    }

    GeometryScan(ServerLevel level, Mob entity, int radius, BlockPos viewer, int viewRadius,
            boolean openGates, ShapeReader shapes) {
        this.shapes = shapes;
        this.mob = entity.getUUID();
        this.origin = entity.blockPosition().immutable();
        this.viewer = viewer.immutable();
        this.radius = InspectionLimits.scanRadius(radius);
        this.viewRadius = viewRadius;
        this.sampledAt = level.getGameTime();
        this.halfWidth = entity.getBbWidth() / 2.0;
        this.height = entity.getBbHeight();
        this.compareGates = openGates;

        pass = new Pass(false);
        if (halfWidth <= 0 || halfWidth > 2 || height <= 0 || height > 4 || !entity.onGround()) {
            record(origin, UNKNOWN);
            seed = origin;
            complete = true;
            comparisonUnavailable = openGates;
            return;
        }

        TerrainView view = new TerrainView(level, false);
        Placement placement = placement(view, origin);
        // Dirt paths and farmland occupy the integral block containing the mob's
        // feet. Their standing tile is stored one Y above that support block.
        if (placement.status() != CONNECTED && inside(origin.above())) {
            Placement above = placement(view, origin.above());
            if (above.status() == CONNECTED && Math.abs(above.y() - entity.getY()) <= 0.125) {
                placement = above;
            }
        }
        seed = placement.pos();
        if (placement.status() == CONNECTED && Math.abs(placement.y() - entity.getY()) <= 0.125) {
            reach(placement);
        } else {
            record(origin, placement.status() == CONNECTED ? UNKNOWN : placement.status());
            complete = true;
            comparisonUnavailable = openGates;
        }
    }

    boolean complete() { return complete; }
    BlockPos origin() { return origin; }
    long sampledAt() { return sampledAt; }

    void advance(ServerLevel level, long deadline, int maximumSteps) {
        TerrainView view = new TerrainView(level, pass.openGates);
        int steps = 0;
        while (!complete && steps < maximumSteps && System.nanoTime() < deadline) {
            if (pass.frontier.isEmpty()) {
                if (!compareGates || pass.openGates || pass.missingGeometry || currentAccess.isEmpty()) {
                    comparisonUnavailable = compareGates && !pass.openGates;
                    complete = true;
                    continue;
                }
                pass = new Pass(true);
                view = new TerrainView(level, true);
                reach(placement(view, seed));
                if (pass.frontier.isEmpty()) {
                    comparisonUnavailable = true;
                    complete = true;
                    continue;
                }
            }
            Placement current = pass.frontier.removeFirst();
            steps++;
            for (Direction direction : HORIZONTAL) {
                examineAdjacent(view, current, current.pos().relative(direction));
                if (complete) break;
            }
        }
    }

    private void examineAdjacent(TerrainView view, Placement from, BlockPos adjacent) {
        if (!inside(adjacent)) {
            truncated = true;
            return;
        }
        int frontierStatus = BLOCKED;
        boolean connectedNeighbor = false;
        for (int elevation : ELEVATIONS) {
            BlockPos candidate = adjacent.offset(0, elevation, 0);
            if (!inside(candidate)) {
                truncated = true;
                continue;
            }
            Placement next = placement(view, candidate);
            int status = next.status() == CONNECTED ? transition(view, from, next) : next.status();
            if (status == CONNECTED) {
                reach(next);
                connectedNeighbor = true;
                if (complete) return;
            }
            if (status == UNKNOWN) frontierStatus = UNKNOWN;
        }
        if (frontierStatus == UNKNOWN) {
            pass.missingGeometry = true;
            truncated = true;
        }
        if (!connectedNeighbor && !tiles.containsKey(adjacent)) record(adjacent, frontierStatus);
    }

    private Placement placement(TerrainView view, BlockPos position) {
        return pass.placements.computeIfAbsent(position, pos -> {
            double floor = supportHeight(view, pos.below());
            if (Double.isNaN(floor)) return new Placement(pos, pos.getY(), UNKNOWN);
            if (floor < 0) return new Placement(pos, pos.getY(), BLOCKED);
            double y = pos.getY() - 1 + floor;
            return new Placement(pos, y, clearance(view, body(pos, y)));
        });
    }

    private double supportHeight(TerrainView view, BlockPos support) {
        view.missing = false;
        BlockState state = view.getBlockState(support);
        double floor = -1;
        try {
            if (state.getFluidState().isEmpty()) {
                for (AABB box : shapes.read(state, view, support).toAabbs()) {
                    // The support must have a flat top across the whole block, at
                    // block height or the shallow height of paths and farmland.
                    if (box.minX <= EPSILON && box.minZ <= EPSILON && box.maxX >= 1 - EPSILON
                            && box.maxZ >= 1 - EPSILON && box.maxY >= 0.9375 && box.maxY <= 1) {
                        floor = Math.max(floor, box.maxY);
                    }
                }
            }
        } catch (RuntimeException failure) {
            unsupported(view, state, failure);
        }
        return view.missing ? Double.NaN : floor;
    }

    private int transition(TerrainView view, Placement from, Placement to) {
        double raised = Math.max(from.y(), to.y());
        // Model a step up at the source or a one-block drop at the destination.
        // The horizontal sweep across both centers must fit at the higher Y.
        AABB fromRaised = body(from.pos(), raised);
        AABB toRaised = body(to.pos(), raised);
        int across = clearance(view, fromRaised.minmax(toRaised));
        if (across != CONNECTED) return across;
        if (raised > from.y() + EPSILON) {
            return clearance(view, fromRaised.minmax(body(from.pos(), from.y())));
        }
        if (raised > to.y() + EPSILON) {
            return clearance(view, toRaised.minmax(body(to.pos(), to.y())));
        }
        return CONNECTED;
    }

    private AABB body(BlockPos tile, double y) {
        double x = tile.getX() + 0.5;
        double z = tile.getZ() + 0.5;
        return new AABB(x - halfWidth, y + EPSILON, z - halfWidth,
                x + halfWidth, y + height, z + halfWidth);
    }

    private int clearance(TerrainView view, AABB body) {
        view.missing = false;
        int maxX = Mth.floor(body.maxX - EPSILON);
        int maxY = Mth.floor(body.maxY - EPSILON);
        int maxZ = Mth.floor(body.maxZ - EPSILON);
        // Check one block below the body because fences and gates extend up
        // into the next block. Fluids only matter inside the body itself.
        int minY = Mth.floor(body.minY);
        boolean blocked = false;
        for (int x = Mth.floor(body.minX); x <= maxX; x++) {
            for (int z = Mth.floor(body.minZ); z <= maxZ; z++) {
                for (int y = minY - 1; y <= maxY; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = view.getBlockState(pos);
                    try {
                        if (y >= minY && !state.getFluidState().isEmpty()) blocked = true;
                        if (state.isAir()) continue;
                        for (AABB collision : shapes.read(state, view, pos).toAabbs()) {
                            if (body.intersects(collision.move(x, y, z))) blocked = true;
                        }
                    } catch (RuntimeException failure) {
                        // Leave this space unknown instead of guessing open or blocked.
                        unsupported(view, state, failure);
                    }
                }
            }
        }
        if (blocked) return BLOCKED;
        return view.missing ? UNKNOWN : CONNECTED;
    }

    private void unsupported(TerrainView view, BlockState state, RuntimeException failure) {
        view.missing = true;
        String block = ScanFailures.describe(state);
        if (unsupportedBlock == null) unsupportedBlock = block;
        ScanFailures.report("terrain collision check", block, failure);
    }

    private void reach(Placement placement) {
        if (placement.status() != CONNECTED || !pass.reached.add(placement.pos())) return;
        BlockPos pos = placement.pos();
        if (!pass.openGates) {
            if (!record(pos, CONNECTED)) return;
            currentAccess.add(pos);
        } else if (!currentAccess.contains(pos)) {
            if (!record(pos, OPEN_GATE_ACCESS)) return;
            additional++;
            BlockState state = sampled.get(pos);
            if (state != null && state.getBlock() instanceof FenceGateBlock
                    && !state.getValue(FenceGateBlock.OPEN)) newlyReachableGates.add(pos);
        }
        pass.frontier.addLast(placement);
    }

    private boolean record(BlockPos pos, int status) {
        if (tiles.size() >= InspectionLimits.MAX_TILES && !tiles.containsKey(pos)) {
            truncated = true;
            comparisonUnavailable = compareGates && !pass.openGates;
            complete = true;
            return false;
        }
        tiles.put(pos, new Tile(pos.getX(), pos.getY(), pos.getZ(), status));
        return true;
    }

    AreaScan snapshot() {
        String note;
        if (currentAccess.isEmpty()) {
            note = "ESTIMATED terrain. A supported, grounded starting position is needed.";
        } else if (comparisonUnavailable) {
            note = "ESTIMATED terrain. Open-gate comparison needs a complete baseline within the scanned area.";
        } else {
            note = "ESTIMATED terrain. One-block rises and drops. Deeper cuts, slabs and hazards aren't modeled. "
                    + (compareGates ? "Preview opens all reachable fence gates. " : "")
                    + "Rescan after edits.";
        }
        if (unsupportedBlock != null) {
            note = "Unreadable block shown as unknown: " + unsupportedBlock + ". " + note;
        }
        return new AreaScan(mob, new Point(origin.getX(), origin.getY(), origin.getZ()),
                radius, new ArrayList<>(tiles.values()), truncated, InspectionLimits.text(note),
                compareGates ? "open_gates" : "current", complete,
                complete && compareGates && !comparisonUnavailable, currentAccess.size(), additional,
                newlyReachableGates.size());
    }

    private boolean inside(BlockPos pos) {
        int dx = pos.getX() - origin.getX();
        int dy = pos.getY() - origin.getY();
        int dz = pos.getZ() - origin.getZ();
        return dx * dx + dz * dz <= radius * radius && Math.abs(dy) <= radius
                && pos.distSqr(viewer) <= (double) viewRadius * viewRadius;
    }

    private record Placement(BlockPos pos, double y, int status) {}

    /** Reads a block's collision shape; a seam for isolating other mods' implementations. */
    @FunctionalInterface
    interface ShapeReader {
        VoxelShape read(BlockState state, BlockGetter view, BlockPos pos);
    }

    private static final class Pass {
        final boolean openGates;
        final ArrayDeque<Placement> frontier = new ArrayDeque<>();
        final Set<BlockPos> reached = new HashSet<>();
        final Map<BlockPos, Placement> placements = new HashMap<>();
        boolean missingGeometry;

        Pass(boolean openGates) { this.openGates = openGates; }
    }

    private final class TerrainView implements BlockGetter {
        private final ServerLevel level;
        private final boolean openGates;
        private boolean missing;

        TerrainView(ServerLevel level, boolean openGates) {
            this.level = level;
            this.openGates = openGates;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            // Block-entity-specific collision is outside this sample model.
            missing = true;
            return null;
        }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if (isOutsideBuildHeight(pos)) return Blocks.VOID_AIR.defaultBlockState();
            BlockState state = sampled.get(pos);
            if (state == null && sampled.size() < MAX_SAMPLED_BLOCKS) {
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk != null) {
                    state = chunk.getBlockState(pos);
                    sampled.put(pos.immutable(), state);
                }
            }
            if (state == null) {
                missing = true;
                return Blocks.VOID_AIR.defaultBlockState();
            }
            if (openGates && state.getBlock() instanceof FenceGateBlock
                    && !state.getValue(FenceGateBlock.OPEN)) {
                return state.setValue(FenceGateBlock.OPEN, true);
            }
            return state;
        }
    }
}
