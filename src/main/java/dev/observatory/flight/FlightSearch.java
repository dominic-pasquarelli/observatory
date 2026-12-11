package dev.observatory.flight;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minecraft 1.21.1's flight path search over an {@link Airspace}.
 *
 * <p>This follows {@code PathFinder.findPath} with {@code FlyNodeEvaluator} step for step: the
 * same open-set heap and tie order, the 1.5 heuristic weight, the visited-node and distance
 * limits, the partial path to the node that came closest when the target isn't reached, and the
 * evaluator's habit of adding one to a surface cell's cost every time a neighbor looks at it. A
 * GameTest compares its paths with the engine's.
 *
 * <p>One instance reuses its node table between searches and is not thread safe.
 */
public final class FlightSearch {
    private static final float HEURISTIC_WEIGHT = 1.5F;

    private final Airspace airspace;
    private final Node[] nodes;
    private final int[] touched;
    private int touchedCount;
    private final Heap open = new Heap();
    private final Node[] neighbors = new Node[FlightMoves.COUNT];
    private final Node[] accepted = new Node[FlightMoves.COUNT];

    public FlightSearch(Airspace airspace) {
        this.airspace = airspace;
        this.nodes = new Node[airspace.cellCount()];
        this.touched = new int[airspace.cellCount()];
    }

    public Airspace airspace() { return airspace; }

    /** A found route. {@link #reached} is false for a partial route to the closest node found. */
    public record FlightPath(int[] xs, int[] ys, int[] zs, boolean reached, int targetX, int targetY, int targetZ) {
        public int size() { return xs.length; }
        public int x(int index) { return xs[index]; }
        public int y(int index) { return ys[index]; }
        public int z(int index) { return zs[index]; }
        public int lastX() { return xs[xs.length - 1]; }
        public int lastY() { return ys[ys.length - 1]; }
        public int lastZ() { return zs[zs.length - 1]; }

        /** {@code Path.sameAs}: the same nodes in the same order. */
        public boolean sameAs(FlightPath other) {
            return other != null && Arrays.equals(xs, other.xs) && Arrays.equals(ys, other.ys) && Arrays.equals(zs, other.zs);
        }
    }

    /**
     * Searches from a start cell toward a target cell.
     *
     * @param accuracy a node within this Manhattan distance of the target reaches it
     * @param maxVisited the navigation's node budget, already multiplied
     * @param maxDistance the follow range: no node is expanded at or beyond it from the start,
     *     and no route walks that far
     * @return the route, or null when the start lies outside the airspace
     */
    public FlightPath find(int startX, int startY, int startZ, int targetX, int targetY, int targetZ,
                           int accuracy, int maxVisited, float maxDistance) {
        int startIndex = airspace.index(startX, startY, startZ);
        if (startIndex < 0) return null;
        reset();
        Node start = node(startIndex, startX, startY, startZ);
        // NodeEvaluator.getStartNode: the start takes its cell's cost as is, without the surface bonus.
        start.costMalus = airspace.malusAt(startIndex);
        if (Float.isNaN(start.costMalus)) start.costMalus = -1;
        int targetIndex = airspace.index(targetX, targetY, targetZ);
        if (targetIndex >= 0) node(targetIndex, targetX, targetY, targetZ);
        Target target = new Target(targetX, targetY, targetZ);

        start.g = 0;
        start.h = bestH(start, target);
        start.f = start.h;
        open.insert(start);
        int visited = 0;
        boolean reached = false;
        while (!open.isEmpty()) {
            if (++visited >= maxVisited) break;
            Node node = open.pop();
            node.closed = true;
            if (node.distanceManhattan(target) <= (float) accuracy) {
                reached = true;
                break;
            }
            if (!(node.distanceTo(start) >= maxDistance)) {
                int count = neighbors(node);
                for (int index = 0; index < count; index++) {
                    Node next = neighbors[index];
                    float step = node.distanceTo(next);
                    next.walkedDistance = node.walkedDistance + step;
                    float g = node.g + step + next.costMalus;
                    if (next.walkedDistance < maxDistance && (!next.inOpenSet() || g < next.g)) {
                        next.cameFrom = node;
                        next.g = g;
                        next.h = bestH(next, target) * HEURISTIC_WEIGHT;
                        if (next.inOpenSet()) {
                            open.changeCost(next, next.g + next.h);
                        } else {
                            next.f = next.g + next.h;
                            open.insert(next);
                        }
                    }
                }
            }
        }
        Node best = target.bestNode;
        if (best == null) best = start;
        List<Node> route = new ArrayList<>();
        for (Node node = best; node != null; node = node.cameFrom) route.add(node);
        int size = route.size();
        int[] xs = new int[size], ys = new int[size], zs = new int[size];
        for (int index = 0; index < size; index++) {
            Node node = route.get(size - 1 - index);
            xs[index] = node.x;
            ys[index] = node.y;
            zs[index] = node.z;
        }
        return new FlightPath(xs, ys, zs, reached, targetX, targetY, targetZ);
    }

    private static float bestH(Node node, Target target) {
        float distance = node.distanceTo(target.x, target.y, target.z);
        if (distance < target.bestHeuristic) {
            target.bestHeuristic = distance;
            target.bestNode = node;
        }
        return distance;
    }

    /** FlyNodeEvaluator.getNeighbors, including findAcceptedNode's cost updates. */
    private int neighbors(Node from) {
        for (int move = 0; move < FlightMoves.COUNT; move++) {
            accepted[move] = accept(from.x + FlightMoves.DX[move], from.y + FlightMoves.DY[move], from.z + FlightMoves.DZ[move]);
        }
        int count = 0;
        for (int move = 0; move < FlightMoves.COUNT; move++) {
            Node node = accepted[move];
            if (node == null || node.closed) continue;
            boolean ok = true;
            for (int required : FlightMoves.REQUIRES[move]) {
                Node other = accepted[required];
                if (other == null || other.costMalus < 0) {
                    ok = false;
                    break;
                }
            }
            if (ok) neighbors[count++] = node;
        }
        return count;
    }

    private Node accept(int x, int y, int z) {
        int index = airspace.index(x, y, z);
        if (index < 0) return null;
        float cost = airspace.malusAt(index);
        if (!(cost >= 0)) return null;
        Node node = node(index, x, y, z);
        node.costMalus = Math.max(node.costMalus, cost);
        if ((airspace.flagsAt(index) & Airspace.WALKABLE) != 0) node.costMalus++;
        return node;
    }

    private Node node(int index, int x, int y, int z) {
        Node node = nodes[index];
        if (node == null) {
            node = new Node(x, y, z);
            nodes[index] = node;
            touched[touchedCount++] = index;
        }
        return node;
    }

    private void reset() {
        for (int index = 0; index < touchedCount; index++) nodes[touched[index]] = null;
        touchedCount = 0;
        open.clear();
    }

    private static final class Target {
        final int x, y, z;
        float bestHeuristic = Float.MAX_VALUE;
        Node bestNode;

        Target(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    static final class Node {
        final int x, y, z;
        int heapIdx = -1;
        float g, h, f;
        Node cameFrom;
        boolean closed;
        float walkedDistance;
        float costMalus;

        Node(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        boolean inOpenSet() { return heapIdx >= 0; }

        float distanceTo(Node other) { return distanceTo(other.x, other.y, other.z); }

        float distanceTo(int ox, int oy, int oz) {
            float dx = (float) (ox - x), dy = (float) (oy - y), dz = (float) (oz - z);
            return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        float distanceManhattan(Target target) {
            return (float) Math.abs(target.x - x) + (float) Math.abs(target.y - y) + (float) Math.abs(target.z - z);
        }
    }

    /** The engine's BinaryHeap, so equal costs leave the heap in the same order. */
    static final class Heap {
        private Node[] heap = new Node[128];
        private int size;

        void insert(Node node) {
            if (node.heapIdx >= 0) throw new IllegalStateException("Node already in the open set");
            if (size == heap.length) heap = Arrays.copyOf(heap, size << 1);
            heap[size] = node;
            node.heapIdx = size;
            upHeap(size++);
        }

        void clear() {
            Arrays.fill(heap, 0, size, null);
            size = 0;
        }

        boolean isEmpty() { return size == 0; }

        Node pop() {
            Node node = heap[0];
            heap[0] = heap[--size];
            heap[size] = null;
            if (size > 0) downHeap(0);
            node.heapIdx = -1;
            return node;
        }

        void changeCost(Node node, float cost) {
            float old = node.f;
            node.f = cost;
            if (cost < old) upHeap(node.heapIdx);
            else downHeap(node.heapIdx);
        }

        private void upHeap(int index) {
            Node node = heap[index];
            float f = node.f;
            while (index > 0) {
                int parent = index - 1 >> 1;
                Node other = heap[parent];
                if (!(f < other.f)) break;
                heap[index] = other;
                other.heapIdx = index;
                index = parent;
            }
            heap[index] = node;
            node.heapIdx = index;
        }

        private void downHeap(int index) {
            Node node = heap[index];
            float f = node.f;
            while (true) {
                int left = 1 + (index << 1);
                int right = left + 1;
                if (left >= size) break;
                Node leftNode = heap[left];
                float leftF = leftNode.f;
                Node rightNode;
                float rightF;
                if (right >= size) {
                    rightNode = null;
                    rightF = Float.POSITIVE_INFINITY;
                } else {
                    rightNode = heap[right];
                    rightF = rightNode.f;
                }
                if (leftF < rightF) {
                    if (!(leftF < f)) break;
                    heap[index] = leftNode;
                    leftNode.heapIdx = index;
                    index = left;
                } else {
                    if (!(rightF < f)) break;
                    heap[index] = rightNode;
                    rightNode.heapIdx = index;
                    index = right;
                }
            }
            heap[index] = node;
            node.heapIdx = index;
        }
    }
}
