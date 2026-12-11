package dev.observatory.flight;

import java.util.ArrayDeque;
import java.util.BitSet;

/**
 * Every cell a flying mob's pathfinding can join to a start, using the engine's flight moves.
 *
 * <p>The closure covers every route a single search could return and every chain of searches,
 * so a cell outside it can't be flown to under these rules. It says nothing about where the mob
 * chooses to go. Unknown cells (unloaded or outside the airspace) stop the flood and are counted
 * so a result that touches them can be marked incomplete.
 */
public final class FlightFlood {
    private FlightFlood() {}

    /**
     * @param cells reachable cells by {@link Airspace#index}
     * @param reached how many cells are in {@code cells}
     * @param unknownEdges straight moves from a reached cell into unknown space
     * @param truncated the flood stopped at its cell limit
     */
    public record Reach(BitSet cells, int reached, int unknownEdges, boolean truncated) {
        public boolean contains(Airspace airspace, int x, int y, int z) {
            int index = airspace.index(x, y, z);
            return index >= 0 && cells.get(index);
        }

        /** Whether the flood met unknown terrain or its limit, so it may be missing cells. */
        public boolean incomplete() { return unknownEdges > 0 || truncated; }
    }

    /** Floods from every accepted start cell. Starts that are refused are skipped. */
    public static Reach flood(Airspace airspace, int[] startIndices, int maxCells) {
        BitSet seen = new BitSet(airspace.cellCount());
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int start : startIndices) {
            if (start >= 0 && start < airspace.cellCount() && airspace.acceptedAt(start) && !seen.get(start)) {
                seen.set(start);
                queue.add(start);
            }
        }
        int reached = queue.size();
        int unknownEdges = 0;
        boolean truncated = false;
        while (!queue.isEmpty()) {
            int index = queue.poll();
            int x = airspace.xOf(index), y = airspace.yOf(index), z = airspace.zOf(index);
            for (int move = 0; move < 6; move++) {
                if (!airspace.known(x + FlightMoves.DX[move], y + FlightMoves.DY[move], z + FlightMoves.DZ[move])) unknownEdges++;
            }
            int allowed = FlightMoves.allowed(airspace, x, y, z);
            for (int move = 0; move < FlightMoves.COUNT; move++) {
                if ((allowed & (1 << move)) == 0) continue;
                int next = airspace.index(x + FlightMoves.DX[move], y + FlightMoves.DY[move], z + FlightMoves.DZ[move]);
                if (seen.get(next)) continue;
                if (reached >= maxCells) {
                    truncated = true;
                    continue;
                }
                seen.set(next);
                reached++;
                queue.add(next);
            }
        }
        return new Reach(seen, reached, unknownEdges, truncated);
    }
}
