package dev.observatory.server.pathing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.BinaryHeap;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Target;

/**
 * One ground route as Minecraft 1.21.1 plans it: {@code GroundPathNavigation.createPath}'s target
 * adjustment, then {@code PathFinder.findPath}, over {@link WalkRules}.
 *
 * <p>The search is the engine's A*: the heuristic is weighted by 1.5, it stops once a node is
 * within {@code accuracy} blocks (Manhattan) of the target, it expands no node {@code maxRange}
 * or more from the start nor any step past {@code maxRange} walked, and it visits fewer than
 * {@code maxVisited} nodes. When the target isn't reached the route ends at the node that came
 * closest, as the engine's partial path does. Nothing is stored on a mob or its navigation, so
 * a search is an observation. A GameTest compares routes with the engine's node by node.
 *
 * <p>Server thread only, like {@link WalkRules}. One search at a time per rules instance: a
 * search reuses the rules' node cache and clears it first.
 */
public final class WalkSearch {
    private static final float FUDGING = 1.5F;

    /**
     * @param nodes the route from the start, footprint corners as the engine's path nodes
     * @param reached whether a node came within the accuracy of the target ({@code Path.canReach})
     * @param visited nodes the search popped
     * @param target the adjusted target the search aimed at
     * @param walked the route's walked length in blocks
     */
    public record Route(List<BlockPos> nodes, boolean reached, int visited, BlockPos target, float walked) {
        public BlockPos end() { return nodes.get(nodes.size() - 1); }
    }

    private WalkSearch() {}

    /**
     * The target {@code GroundPathNavigation.createPath(BlockPos, int)} actually searches for: an
     * air target drops to the first block above the ground below it, and a solid one rises to
     * the first non-solid block above it. Null when the target's chunk isn't loaded, as there.
     */
    @Nullable
    public static BlockPos groundTarget(LoadedTerrain terrain, BlockPos target) {
        if (!terrain.loaded(target.getX() >> 4, target.getZ() >> 4)) return null;
        int min = terrain.getMinBuildHeight(), max = terrain.getMaxBuildHeight();
        BlockPos at = target;
        if (terrain.getBlockState(at).isAir()) {
            BlockPos below = at.below();
            while (below.getY() > min && terrain.getBlockState(below).isAir()) below = below.below();
            if (below.getY() > min) return below.above();
            while (below.getY() < max && terrain.getBlockState(below).isAir()) below = below.above();
            at = below;
        }
        BlockState state = terrain.getBlockState(at);
        if (!state.isSolid()) return at;
        BlockPos above = at.above();
        while (above.getY() < max && terrain.getBlockState(above).isSolid()) above = above.above();
        return above;
    }

    /**
     * The node budget the mob's navigation searches with: its follow range when the navigation
     * was built, times 16, times the navigation's current multiplier.
     */
    public static int budget(Mob mob) {
        var navigation = mob.getNavigation();
        return (int) (navigation.pathFinder.maxVisitedNodes * navigation.maxVisitedNodesMultiplier);
    }

    /** The farthest the mob's navigation searches: its follow range now. */
    public static float range(Mob mob) {
        return (float) mob.getAttributeValue(Attributes.FOLLOW_RANGE);
    }

    /** From where the rules' mob stands now, as its navigation would search. */
    @Nullable
    public static Route fromMob(WalkRules rules, BlockPos target, float maxRange, int accuracy, int maxVisited) {
        BlockPos aim = groundTarget(rules.terrain(), target);
        if (aim == null) return null;
        rules.resetSearch();
        return search(rules, rules.getStart(), aim, maxRange, accuracy, maxVisited);
    }

    /** From a standing position, as if the rules' mob stood there on the ground. */
    @Nullable
    public static Route from(WalkRules rules, BlockPos at, BlockPos target, float maxRange, int accuracy, int maxVisited) {
        BlockPos aim = groundTarget(rules.terrain(), target);
        if (aim == null) return null;
        rules.resetSearch();
        return search(rules, rules.start(at.getX(), at.getY(), at.getZ()), aim, maxRange, accuracy, maxVisited);
    }

    @Nullable
    private static Route search(WalkRules rules, @Nullable Node start, BlockPos aim, float maxRange, int accuracy, int maxVisited) {
        if (start == null) return null;
        Target target = rules.getTarget(aim.getX(), aim.getY(), aim.getZ());
        Node[] neighbors = new Node[32];
        BinaryHeap open = new BinaryHeap();
        start.g = 0.0F;
        start.h = best(start, target);
        start.f = start.h;
        open.insert(start);
        int visited = 0;
        boolean reached = false;
        while (!open.isEmpty()) {
            if (++visited >= maxVisited) break;
            Node node = open.pop();
            node.closed = true;
            if (node.distanceManhattan(target) <= (float) accuracy) {
                target.setReached();
                reached = true;
                break;
            }
            if (node.distanceTo(start) >= maxRange) continue;
            int count = rules.getNeighbors(neighbors, node);
            for (int i = 0; i < count; i++) {
                Node next = neighbors[i];
                float step = node.distanceTo(next);
                next.walkedDistance = node.walkedDistance + step;
                float cost = node.g + step + next.costMalus;
                if (next.walkedDistance < maxRange && (!next.inOpenSet() || cost < next.g)) {
                    next.cameFrom = node;
                    next.g = cost;
                    next.h = best(next, target) * FUDGING;
                    if (next.inOpenSet()) {
                        open.changeCost(next, next.g + next.h);
                    } else {
                        next.f = next.g + next.h;
                        open.insert(next);
                    }
                }
            }
        }
        Node end = target.getBestNode();
        if (end == null) return null;
        var nodes = new ArrayList<BlockPos>();
        for (Node at = end; at != null; at = at.cameFrom) nodes.add(at.asBlockPos());
        Collections.reverse(nodes);
        return new Route(List.copyOf(nodes), reached, visited, aim, end.walkedDistance);
    }

    private static float best(Node node, Target target) {
        float distance = node.distanceTo(target);
        target.updateBest(distance, node);
        return distance;
    }
}
