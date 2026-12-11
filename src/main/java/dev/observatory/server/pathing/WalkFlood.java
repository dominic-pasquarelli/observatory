package dev.observatory.server.pathing;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.pathfinder.Node;

/**
 * Every position a mob's walking rules connect to a start, within bounds. This is the closure
 * of the steps the engine's path search may take, ignoring step costs and the search's own
 * node budget, so it is the most a single path could reach: if the flood can't leave an area,
 * no path from the start can. A flood that does leave shows a walkable route, which a mob's AI
 * may or may not choose. Advances in bounded slices on the server thread.
 *
 * <p>By default the flood stops at the first step out of bounds. {@link #mapping} instead maps
 * the whole area: it keeps going, records every step out as an exit, and may start from several
 * places at once.
 */
public final class WalkFlood {
    public enum Outcome { RUNNING, CLOSED, ESCAPED, UNKNOWN, TOO_LARGE }

    /** A horizontal square around a center and a vertical band; a node's whole footprint must fit. */
    public record Bounds(int centerX, int centerZ, int radius, int minY, int maxY) {
        public boolean contains(int x, int y, int z, int width) {
            return Math.abs(x - centerX) <= radius && Math.abs(z - centerZ) <= radius
                    && Math.abs(x + width - 1 - centerX) <= radius && Math.abs(z + width - 1 - centerZ) <= radius
                    && y >= minY && y <= maxY;
        }
    }

    private static final long NONE = Long.MIN_VALUE;

    private final WalkRules rules;
    private final Bounds bounds;
    private final int maxNodes;
    private final long seed;
    private final boolean mapping;
    private final LongArrayList exits = new LongArrayList();
    private final Node[] buffer = new Node[32];
    private final ArrayDeque<Node> frontier = new ArrayDeque<>();
    private final Long2LongOpenHashMap parents = new Long2LongOpenHashMap();
    private final Long2ByteOpenHashMap openSides = new Long2ByteOpenHashMap();
    private long exit = NONE;
    private long beyond = NONE;
    private boolean unknown;
    @Nullable private RuntimeException failure;
    private Outcome outcome = Outcome.RUNNING;

    public WalkFlood(WalkRules rules, Node start, Bounds bounds, int maxNodes) {
        this(rules, start, bounds, maxNodes, false);
    }

    private WalkFlood(WalkRules rules, Node start, Bounds bounds, int maxNodes, boolean mapping) {
        this.rules = rules;
        this.bounds = bounds;
        this.maxNodes = maxNodes;
        this.mapping = mapping;
        this.seed = key(start);
        parents.defaultReturnValue(NONE);
        parents.put(seed, seed);
        frontier.add(start);
    }

    /**
     * A flood that maps everything connected to its starts inside the bounds instead of stopping
     * at the first exit. It ends {@link Outcome#ESCAPED} when any step left the bounds, with
     * every such step in {@link #exits()}. {@link #addStart} ignores starts outside the bounds.
     */
    public static WalkFlood mapping(WalkRules rules, Node start, Bounds bounds, int maxNodes) {
        return new WalkFlood(rules, start, bounds, maxNodes, true);
    }

    /**
     * Adds another start to a mapping flood before it completes. False when the start was
     * already reached, lies outside the bounds or the flood is complete.
     */
    public boolean addStart(Node start) {
        if (!mapping) throw new IllegalStateException("only a mapping flood takes more starts");
        long position = key(start);
        if (outcome != Outcome.RUNNING || parents.containsKey(position)
                || !bounds.contains(start.x, start.y, start.z, rules.width())) return false;
        parents.put(position, position);
        frontier.add(start);
        return true;
    }

    public static long key(Node node) { return BlockPos.asLong(node.x, node.y, node.z); }

    public Outcome outcome() { return outcome; }
    public boolean complete() { return outcome != Outcome.RUNNING; }
    public long seed() { return seed; }
    public boolean contains(long position) { return parents.containsKey(position); }
    /** Every reached node, as {@link BlockPos#asLong} footprint corners. */
    public LongSet nodes() { return parents.keySet(); }
    public int size() { return parents.size(); }
    /**
     * Steps out of bounds a mapping flood found, as pairs of {@link BlockPos#asLong} values: the
     * last node inside, then the first beyond. In the order found.
     */
    public LongList exits() { return exits; }
    /** Whether a reached node is one of the flood's starts. */
    public boolean isStart(long position) { return parents.get(position) == position; }
    /** The first exception a rule raised for this flood, which left its area unknown. */
    @Nullable public RuntimeException failure() { return failure; }

    /** Whether the walking rules accepted a straight step from a reached node toward a side. */
    public boolean opens(long position, Direction side) {
        return (openSides.get(position) & (1 << side.get2DDataValue())) != 0;
    }

    /**
     * The walk from the start to the last node inside the bounds, then the first step beyond
     * them, for a flood that escaped. Empty otherwise.
     */
    public List<BlockPos> escapeRoute() {
        if (exit == NONE) return List.of();
        var route = new ArrayList<BlockPos>();
        route.add(BlockPos.of(beyond));
        for (long at = exit; ; at = parents.get(at)) {
            route.add(BlockPos.of(at));
            if (parents.get(at) == at || route.size() > parents.size() + 1) break;
        }
        Collections.reverse(route);
        return route;
    }

    public void advance(long deadline, int maximumSteps) {
        LoadedTerrain terrain = rules.terrain();
        int margin = rules.width() + 2;
        for (int steps = 0; outcome == Outcome.RUNNING && steps < maximumSteps; steps++) {
            if (System.nanoTime() >= deadline) return;
            Node node = frontier.poll();
            if (node == null) {
                outcome = unknown ? Outcome.UNKNOWN : exit != NONE ? Outcome.ESCAPED : Outcome.CLOSED;
                return;
            }
            long at = key(node);
            int count;
            terrain.clearMissing();
            try {
                count = rules.getNeighbors(buffer, node);
            } catch (RuntimeException exception) {
                // Another mod's block rejected the probe. Leave this area unknown, not open or closed.
                if (failure == null) failure = exception;
                unknown = true;
                continue;
            }
            if (terrain.missing() || terrain.nearAbsent(node.x, node.z, margin)) unknown = true;
            byte sides = 0;
            for (int i = 0; i < count; i++) {
                Node next = buffer[i];
                int dx = next.x - node.x, dz = next.z - node.z;
                if (dx == 0 ^ dz == 0) sides |= (byte) (1 << side(dx, dz).get2DDataValue());
                long position = key(next);
                if (!bounds.contains(next.x, next.y, next.z, rules.width())) {
                    if (exit == NONE) {
                        exit = at;
                        beyond = position;
                    }
                    if (!mapping) {
                        outcome = Outcome.ESCAPED;
                        return;
                    }
                    exits.add(at);
                    exits.add(position);
                    continue;
                }
                if (parents.containsKey(position)) continue;
                parents.put(position, at);
                frontier.add(next);
                if (parents.size() > maxNodes) {
                    outcome = Outcome.TOO_LARGE;
                    return;
                }
            }
            openSides.put(at, sides);
        }
    }

    private static Direction side(int dx, int dz) {
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }
}
