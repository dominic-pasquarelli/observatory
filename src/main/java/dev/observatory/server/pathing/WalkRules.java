package dev.observatory.server.pathing;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;

/**
 * Minecraft 1.21.1's ground walking rules for one mob, read through {@link LoadedTerrain}.
 *
 * <p>This is the engine's own {@link WalkNodeEvaluator}: step and jump heights, safe falls,
 * body size, doors, fences, diagonal moves and the mob's path-type costs. Two differences keep
 * observation free of side effects, and both are covered by GameTests:
 * <ul>
 *   <li>Path types never pass through the server's shared {@code PathTypeCache}. The cache stores
 *       whatever the probing view reports, so a probe through it could leave values that real
 *       navigation later reuses. {@link #getPathType} recomputes them from the view instead.</li>
 *   <li>{@code prepare} and {@code done} are not called, so {@code Mob.onPathfindingStart} and
 *       {@code onPathfindingDone} never run. The Sniffer changes its water cost in those hooks.</li>
 * </ul>
 * Use one instance per probe on the server thread; it caches results per position.
 */
public final class WalkRules extends WalkNodeEvaluator {
    private final LoadedTerrain terrain;

    private WalkRules(Mob mob, LoadedTerrain terrain) {
        this.terrain = terrain;
        NodeEvaluator source = mob.getNavigation().getNodeEvaluator();
        setCanPassDoors(source.canPassDoors());
        setCanOpenDoors(source.canOpenDoors());
        setCanFloat(source.canFloat());
        setCanWalkOverFences(source.canWalkOverFences());
        // NodeEvaluator.prepare's setup without the mob hooks. The context is required by the
        // inherited code; its cache is never consulted because getPathType is overridden.
        this.currentContext = new PathfindingContext(terrain, mob);
        this.mob = mob;
        this.entityWidth = Mth.floor(mob.getBbWidth() + 1.0F);
        this.entityHeight = Mth.floor(mob.getBbHeight() + 1.0F);
        this.entityDepth = Mth.floor(mob.getBbWidth() + 1.0F);
    }

    /** The mob's walking rules, or null when {@link #unsupported} names a reason. */
    @Nullable
    public static WalkRules of(Mob mob, LoadedTerrain terrain) {
        return unsupported(mob) == null ? new WalkRules(mob, terrain) : null;
    }

    /**
     * Why these rules can't stand in for the mob's movement, or null when they can. Only exact
     * vanilla ground navigation qualifies: amphibious, swimming, flying and custom evaluators
     * have rules of their own.
     */
    @Nullable
    public static String unsupported(Mob mob) {
        if (!(mob instanceof PathfinderMob)) return "it doesn't use pathfinding";
        var navigation = mob.getNavigation();
        if (!(navigation instanceof GroundPathNavigation)) return "it uses " + movementName(navigation) + " movement";
        if (navigation.getNodeEvaluator().getClass() != WalkNodeEvaluator.class) return "it uses custom walking rules";
        float width = mob.getBbWidth(), height = mob.getBbHeight();
        if (!(width > 0 && width <= 4 && height > 0 && height <= 6)) return "its body size is unusual";
        return null;
    }

    private static String movementName(Object navigation) {
        String name = navigation.getClass().getSimpleName().replace("PathNavigation", "").replace("Navigation", "");
        if (name.isEmpty()) return "custom";
        return switch (name) {
            case "Amphibious" -> "amphibious";
            case "Flying" -> "flying";
            case "WaterBound" -> "swimming";
            case "WallClimber" -> "wall-climbing";
            default -> "custom (" + name + ")";
        };
    }

    public Mob mob() { return mob; }
    public LoadedTerrain terrain() { return terrain; }
    /** Blocks the body spans across X and Z; nodes name the footprint's minimum corner. */
    public int width() { return entityWidth; }
    /** WalkNodeEvaluator.getMobJumpHeight: the largest floor rise one step can climb. */
    public double jumpHeight() { return Math.max(1.125, mob.maxUpStep()); }
    /** Deepest fall the rules accept, read live: it depends on the mob's target and health. */
    public int maxFall() { return mob.getMaxFallDistance(); }
    public float malus(PathType type) { return mob.getPathfindingMalus(type); }

    /** The path type the mob's whole body meets with its footprint corner at a position. */
    public PathType bodyType(int x, int y, int z) { return getCachedPathType(x, y, z); }

    /** Whether the mob may start a path standing here (WalkNodeEvaluator.canStartAt). */
    public boolean standable(int x, int y, int z) { return canStartAt(new BlockPos(x, y, z)); }

    /**
     * Forgets the nodes of an earlier search, as {@code NodeEvaluator.prepare} does before each
     * engine search, so a new search starts from fresh costs and links. Per-position path types
     * stay cached: they don't depend on the search.
     */
    public void resetSearch() { nodes.clear(); }

    /** A fresh node for a start position, typed and costed as a path start would be. */
    public Node start(int x, int y, int z) { return getStartNode(new BlockPos(x, y, z)); }

    /** The height a body standing in this block rests at, as the rules measure it. */
    public double floor(int x, int y, int z) { return getFloorLevel(new BlockPos(x, y, z)); }

    @Override
    public PathType getPathType(PathfindingContext context, int x, int y, int z) {
        return blockType(terrain, x, y, z);
    }

    /**
     * WalkNodeEvaluator.getPathTypeStatic for one block, reading {@code level} directly rather
     * than through a PathfindingContext and the server's shared cache.
     */
    public static PathType blockType(BlockGetter level, int x, int y, int z) {
        var pos = new BlockPos.MutableBlockPos(x, y, z);
        PathType type = getPathTypeFromState(level, pos);
        if (type != PathType.OPEN || y < level.getMinBuildHeight() + 1) return type;
        return switch (getPathTypeFromState(level, pos.setY(y - 1))) {
            case OPEN, WATER, LAVA, WALKABLE -> PathType.OPEN;
            case DAMAGE_FIRE -> PathType.DAMAGE_FIRE;
            case DAMAGE_OTHER -> PathType.DAMAGE_OTHER;
            case STICKY_HONEY -> PathType.STICKY_HONEY;
            case POWDER_SNOW -> PathType.DANGER_POWDER_SNOW;
            case DAMAGE_CAUTIOUS -> PathType.DAMAGE_CAUTIOUS;
            case TRAPDOOR -> PathType.DANGER_TRAPDOOR;
            default -> neighbourType(level, x, y, z, PathType.WALKABLE);
        };
    }

    /** The type of the block itself, before any standing-surface or neighbour adjustment. */
    public static PathType stateType(BlockGetter level, BlockPos pos) { return getPathTypeFromState(level, pos); }

    /**
     * WalkNodeEvaluator.checkNeighbourBlocks with NeoForge's adjacent-block hooks, in the same
     * order, so the first matching neighbour decides as it does in the engine.
     */
    private static PathType neighbourType(BlockGetter level, int x, int y, int z, PathType fallback) {
        var pos = new BlockPos.MutableBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    pos.set(x + dx, y + dy, z + dz);
                    PathType adjacent = adjacentType(level, pos, level.getBlockState(pos), getPathTypeFromState(level, pos));
                    if (adjacent != null) return adjacent;
                }
            }
        }
        return fallback;
    }

    /**
     * What one block of checkNeighbourBlocks makes of the position beside it: NeoForge's block
     * hook, then its fluid hook, then the vanilla danger types. Null when the block doesn't
     * matter to its neighbours. {@code type} is the block's own {@link #stateType}.
     */
    @Nullable
    public static PathType adjacentType(BlockGetter level, BlockPos pos, BlockState state, PathType type) {
        PathType hooked = state.getAdjacentBlockPathType(level, pos, null, type);
        if (hooked != null) return hooked;
        hooked = state.getFluidState().getAdjacentBlockPathType(level, pos, null, type);
        if (hooked != null) return hooked;
        if (type == PathType.DAMAGE_OTHER) return PathType.DANGER_OTHER;
        if (type == PathType.DAMAGE_FIRE || type == PathType.LAVA) return PathType.DANGER_FIRE;
        if (type == PathType.WATER) return PathType.WATER_BORDER;
        if (type == PathType.DAMAGE_CAUTIOUS) return PathType.DAMAGE_CAUTIOUS;
        return null;
    }
}
