package dev.observatory.server;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Tile;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;

/** Incremental collision-only estimate. This never invokes an entity's pathfinder. */
final class GeometryScan {
    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
    private final UUID villager;
    private final BlockPos origin;
    private final BlockPos viewer;
    private final int radius;
    private final int viewRadius;
    private final long sampledAt;
    private final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
    private final Set<BlockPos> visited = new HashSet<>();
    private final LinkedHashMap<BlockPos, Tile> tiles = new LinkedHashMap<>();
    private boolean truncated;
    private boolean complete;

    GeometryScan(ServerLevel level, Villager entity, int radius, BlockPos viewer, int viewRadius) {
        this.villager = entity.getUUID();
        this.origin = entity.blockPosition().immutable();
        this.viewer = viewer.immutable();
        this.radius = InspectionLimits.scanRadius(radius);
        this.viewRadius = viewRadius;
        this.sampledAt = level.getGameTime();
        int seedStatus = classify(level, origin);
        put(origin, seedStatus);
        visited.add(origin);
        if (seedStatus == 0) frontier.add(origin);
        else complete = true;
    }

    boolean complete() { return complete; }
    UUID villager() { return villager; }
    BlockPos origin() { return origin; }
    long sampledAt() { return sampledAt; }

    void advance(ServerLevel level, long deadline, int maximumSteps) {
        int steps = 0;
        while (!frontier.isEmpty() && !complete && steps++ < maximumSteps
                && System.nanoTime() < deadline) {
            BlockPos current = frontier.removeFirst();
            for (Direction direction : HORIZONTAL) {
                BlockPos adjacent = current.relative(direction);
                if (!inside(adjacent)) {
                    put(current, 0);
                    truncated = true;
                    continue;
                }
                // Whole-block flat surfaces only. One-block ascents/descents are
                // deliberately conservative geometric candidates, not AI routes.
                BlockPos chosen = adjacent;
                int status = classify(level, adjacent);
                if (status == 1) {
                    BlockPos up = adjacent.above();
                    BlockPos down = adjacent.below();
                    if (inside(up) && classify(level, up) == 0) {
                        chosen = up;
                        status = 0;
                    } else if (inside(down) && classify(level, down) == 0) {
                        chosen = down;
                        status = 0;
                    }
                }
                if (!visited.add(chosen)) continue;
                put(chosen, status);
                if (status == 0) frontier.add(chosen);
                if (tiles.size() >= InspectionLimits.MAX_TILES) {
                    truncated = true;
                    complete = true;
                    frontier.clear();
                    break;
                }
            }
        }
        if (frontier.isEmpty()) complete = true;
    }

    AreaScan snapshot() {
        String note = "ESTIMATED collision surfaces; sampled from tick " + sampledAt
                + (complete ? ". " : "; scanning. ")
                + "Doors/slabs/hazards/moving structures unsupported. "
                + "Perimeter is scan extent, not a wander border. Re-scan after edits.";
        return new AreaScan(villager, new Point(origin.getX(), origin.getY(), origin.getZ()),
                radius, new ArrayList<>(tiles.values()), truncated,
                InspectionLimits.text(note));
    }

    private boolean inside(BlockPos pos) {
        int dx = pos.getX() - origin.getX();
        int dy = pos.getY() - origin.getY();
        int dz = pos.getZ() - origin.getZ();
        return dx * dx + dz * dz <= radius * radius && Math.abs(dy) <= radius
                && pos.distSqr(viewer) <= (double) viewRadius * viewRadius;
    }

    private int classify(ServerLevel level, BlockPos feet) {
        if (!VillagerInspector.loaded(level, feet.below())
                || !VillagerInspector.loaded(level, feet.above())) return 2;
        BlockState floor = level.getBlockState(feet.below());
        BlockState legs = level.getBlockState(feet);
        BlockState head = level.getBlockState(feet.above());
        // Reject fluids and partial-height support rather than present a broad
        // optimistic flood-fill as exact navigation. No entity collision callbacks.
        return floor.isCollisionShapeFullBlock(level, feet.below())
                && legs.getCollisionShape(level, feet).isEmpty()
                && head.getCollisionShape(level, feet.above()).isEmpty()
                && floor.getFluidState().isEmpty() && legs.getFluidState().isEmpty()
                && head.getFluidState().isEmpty() ? 0 : 1;
    }

    private void put(BlockPos pos, int status) {
        if (tiles.size() < InspectionLimits.MAX_TILES || tiles.containsKey(pos)) {
            tiles.put(pos.immutable(), new Tile(pos.getX(), pos.getY(), pos.getZ(), status));
        }
    }
}
