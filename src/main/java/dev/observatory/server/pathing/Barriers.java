package dev.observatory.server.pathing;

import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.RouteStep;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;

/**
 * Explains walking-rule results in terms a builder can act on: why a step was refused at a pen
 * edge, and what is notable about a step on an escape route. It reads the same rule values the
 * flood used and changes nothing.
 */
public final class Barriers {
    private static final int DROP_SEARCH = 64;

    private Barriers() {}

    /**
     * Why the rules refused a straight step from the node with footprint corner (x, y, z) toward
     * {@code side}. Reported {@link BarrierKind#UNKNOWN} when the answer needed unloaded terrain.
     */
    public static BarrierKind refused(WalkRules rules, int x, int y, int z, Direction side) {
        LoadedTerrain terrain = rules.terrain();
        int tx = x + side.getStepX(), tz = z + side.getStepZ();
        terrain.clearMissing();
        BarrierKind kind = classify(rules, x, y, z, tx, tz);
        if (terrain.missing() || terrain.nearAbsent(tx, tz, rules.width() + 1)) return BarrierKind.UNKNOWN;
        return kind;
    }

    private static BarrierKind classify(WalkRules rules, int x, int y, int z, int tx, int tz) {
        // WalkNodeEvaluator.findAcceptedNode refuses a floor rise above the jump height first.
        if (rules.floor(tx, y, tz) - rules.floor(x, y, z) > rules.jumpHeight()) return wallOrGate(rules, tx, y, tz);
        PathType type = rules.bodyType(tx, y, tz);
        return switch (type) {
            case FENCE, DOOR_WOOD_CLOSED, DOOR_IRON_CLOSED -> wallOrGate(rules, tx, y, tz);
            case OPEN -> drop(rules, tx, y, tz);
            case BLOCKED, LEAVES -> {
                // The jump onto this block was refused: it is too tall, lacks headroom, or what
                // lies on top is refused in turn.
                PathType above = rules.bodyType(tx, y + 1, tz);
                yield rules.malus(above) < 0 && !solid(above) ? kind(above) : wallOrGate(rules, tx, y + 1, tz);
            }
            default -> rules.malus(type) < 0 ? kind(type) : BarrierKind.AVOIDED;
        };
    }

    private static BarrierKind drop(WalkRules rules, int x, int y, int z) {
        int bottom = Math.max(rules.terrain().getMinBuildHeight(), y - DROP_SEARCH);
        for (int below = y - 1; below >= bottom; below--) {
            PathType type = rules.bodyType(x, below, z);
            if (type == PathType.OPEN) continue;
            if (y - below > rules.maxFall()) return BarrierKind.DROP;
            if (rules.malus(type) < 0) return solid(type) ? BarrierKind.DROP : kind(type);
            // A safe landing the rules still refused, for example by its collision shape.
            return BarrierKind.AVOIDED;
        }
        return BarrierKind.DROP;
    }

    private static BarrierKind wallOrGate(WalkRules rules, int x, int y, int z) {
        var terrain = rules.terrain();
        var pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < rules.width(); dx++) {
            for (int dz = 0; dz < rules.width(); dz++) {
                BlockState state = terrain.getBlockState(pos.set(x + dx, y, z + dz));
                if (state.getBlock() instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) {
                    return BarrierKind.GATE;
                }
            }
        }
        return BarrierKind.WALL;
    }

    private static boolean solid(PathType type) {
        return switch (type) {
            case BLOCKED, LEAVES, FENCE, DOOR_WOOD_CLOSED, DOOR_IRON_CLOSED -> true;
            default -> false;
        };
    }

    /** The barrier kind of a path type the mob's rules refuse to enter. */
    static BarrierKind kind(PathType type) {
        return switch (type) {
            case RAIL, UNPASSABLE_RAIL -> BarrierKind.RAIL;
            case DAMAGE_FIRE, DANGER_FIRE, DAMAGE_OTHER, DANGER_OTHER, LAVA, POWDER_SNOW,
                    DANGER_POWDER_SNOW, DAMAGE_CAUTIOUS -> BarrierKind.HAZARD;
            case BLOCKED, LEAVES, FENCE, DOOR_WOOD_CLOSED, DOOR_IRON_CLOSED -> BarrierKind.WALL;
            default -> BarrierKind.AVOIDED;
        };
    }

    /** The most telling feature of one step on a route, or null for an ordinary step. */
    @Nullable
    public static RouteStep step(WalkRules rules, BlockPos from, BlockPos to) {
        if (to.getY() > from.getY()) return RouteStep.JUMP;
        if (from.getY() - to.getY() >= 2) return RouteStep.DROP;
        var terrain = rules.terrain();
        for (int dy = 0; dy <= 1; dy++) {
            BlockState state = terrain.getBlockState(to.above(dy));
            if (state.getBlock() instanceof FenceGateBlock) return RouteStep.GATE;
            if (state.getBlock() instanceof DoorBlock) return RouteStep.DOOR;
        }
        PathType type = rules.bodyType(to.getX(), to.getY(), to.getZ());
        if (type == PathType.WALKABLE_DOOR || type == PathType.DOOR_OPEN) return RouteStep.DOOR;
        if (type == PathType.WATER || !terrain.getFluidState(to).isEmpty()) return RouteStep.SWIM;
        int dx = Integer.signum(to.getX() - from.getX()), dz = Integer.signum(to.getZ() - from.getZ());
        if (dx != 0 && dz != 0) {
            boolean postA = rules.bodyType(from.getX() + dx, from.getY(), from.getZ()) == PathType.FENCE;
            boolean postB = rules.bodyType(from.getX(), from.getY(), from.getZ() + dz) == PathType.FENCE;
            return postA && postB ? RouteStep.DIAGONAL : null;
        }
        // A straight step through an opening one body wide, with a barrier on both sides.
        int width = rules.width();
        int px = dz != 0 ? 1 : 0, pz = dx != 0 ? 1 : 0;
        return barrier(terrain, to.getX() - px, to.getY(), to.getZ() - pz)
                && barrier(terrain, to.getX() + px * width, to.getY(), to.getZ() + pz * width) ? RouteStep.GAP : null;
    }

    private static boolean barrier(LoadedTerrain terrain, int x, int y, int z) {
        return solid(WalkRules.stateType(terrain, new BlockPos(x, y, z)));
    }
}
