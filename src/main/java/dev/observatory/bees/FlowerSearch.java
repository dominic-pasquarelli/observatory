package dev.observatory.bees;

import dev.observatory.flight.Airspace;
import dev.observatory.flight.RandomTargets.Cell;
import java.util.HashMap;
import java.util.Map;

/**
 * {@code BeePollinateGoal.findNearbyFlower}: the first flower in the engine's search order within
 * five blocks of a bee's block. The order rings outward level by level, so the flower a bee picks
 * from a given block is fixed. Results are cached per block; an instance is not thread safe.
 */
public final class FlowerSearch {
    private static final Cell NONE = new Cell(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE);
    private final Airspace airspace;
    private final Map<Long, Cell> cache = new HashMap<>();

    public FlowerSearch(Airspace airspace) { this.airspace = airspace; }

    /** The flower a bee at this block would choose, or null. Unknown cells hold no flower. */
    public Cell from(int x, int y, int z) {
        long key = ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | ((long) y & 0xFFF);
        Cell found = cache.get(key);
        if (found == null) {
            found = search(airspace, x, y, z);
            cache.put(key, found == null ? NONE : found);
        }
        return found == NONE ? null : found;
    }

    static Cell search(Airspace airspace, int x, int y, int z) {
        double distance = BeeRules.FLOWER_SEARCH_DISTANCE;
        for (int i = 0; (double) i <= distance; i = i > 0 ? -i : 1 - i) {
            for (int j = 0; (double) j < distance; j++) {
                for (int k = 0; k <= j; k = k > 0 ? -k : 1 - k) {
                    for (int l = k < j && k > -j ? j : 0; l <= j; l = l > 0 ? -l : 1 - l) {
                        int dy = i - 1;
                        if ((double) (k * k + dy * dy + l * l) < distance * distance
                                && airspace.has(x + k, y + dy, z + l, BeeRules.FLOWER | Airspace.KNOWN)) {
                            return new Cell(x + k, y + dy, z + l);
                        }
                    }
                }
            }
        }
        return null;
    }
}
