package dev.observatory.client;

import dev.observatory.model.InspectionData.BlockPoint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Joins block cells that sit side by side along x at the same height into strips, so a map of
 * thousands of cells draws as far fewer quads. Pure, so tests need no game.
 */
final class TileStrips {
    /** Cells {@code fromX} to {@code toX}, both included, at one height and z. */
    record Strip(int fromX, int toX, int y, int z) {
        int length() { return toX - fromX + 1; }
    }

    private static final Comparator<BlockPoint> ROW_ORDER = Comparator.comparingInt(BlockPoint::y)
            .thenComparingInt(BlockPoint::z).thenComparingInt(BlockPoint::x);

    private TileStrips() {}

    /** The fewest strips along x that cover every distinct cell exactly once. */
    static List<Strip> of(List<BlockPoint> cells) {
        var sorted = new ArrayList<>(cells);
        sorted.sort(ROW_ORDER);
        var strips = new ArrayList<Strip>();
        BlockPoint start = null, last = null;
        for (BlockPoint cell : sorted) {
            if (last != null && cell.equals(last)) continue;
            if (start != null && cell.y() == last.y() && cell.z() == last.z() && cell.x() == last.x() + 1) {
                last = cell;
                continue;
            }
            if (start != null) strips.add(new Strip(start.x(), last.x(), start.y(), start.z()));
            start = cell;
            last = cell;
        }
        if (start != null) strips.add(new Strip(start.x(), last.x(), start.y(), start.z()));
        return strips;
    }
}
