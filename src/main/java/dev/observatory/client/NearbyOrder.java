package dev.observatory.client;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Orders the Nearby rows. The server reports mobs nearest first, so its order changes whenever
 * mobs move; the default {@link Sort#KEPT} order keeps rows where the player last saw them.
 * Spawner rows are ordered with the mobs by the same rules.
 */
final class NearbyOrder {
    enum Sort {
        /** Rows stay put: known rows keep their place, new ones join at the end. */
        KEPT,
        /** Nearest to the viewer first, re-sorted on every snapshot. */
        NEAREST,
        /** Alphabetical by name, then type. */
        NAME
    }

    /** Settles rows whose name and type are equal: mobs by UUID, then spawners by block. */
    private static final Comparator<NearbyRow> BY_IDENTITY = (first, second) -> {
        if (first.key() instanceof UUID a && second.key() instanceof UUID b) return a.compareTo(b);
        if (first.key() instanceof BlockPoint a && second.key() instanceof BlockPoint b) {
            return Comparator.comparingInt(BlockPoint::x).thenComparingInt(BlockPoint::y)
                    .thenComparingInt(BlockPoint::z).compare(a, b);
        }
        return first.key() instanceof UUID ? -1 : 1;
    };

    private static final Comparator<NearbyRow> BY_NAME = Comparator
            .comparing(NearbyRow::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(NearbyRow::type)
            .thenComparing(BY_IDENTITY);

    private NearbyOrder() {}

    /**
     * Arranges {@code incoming} for display.
     *
     * @param previous the row order last shown, by row key
     * @param viewer the position distances are measured from; required for {@link Sort#NEAREST}
     */
    static List<NearbyRow> arrange(List<Object> previous, List<NearbyRow> incoming, Sort sort, Point viewer) {
        List<NearbyRow> rows = new ArrayList<>(incoming);
        switch (sort) {
            case KEPT -> {
                Map<Object, Integer> rank = new HashMap<>(previous.size() * 2);
                for (int index = 0; index < previous.size(); index++) rank.putIfAbsent(previous.get(index), index);
                // A stable sort keeps the reported order among new rows, which all share the last rank.
                rows.sort(Comparator.comparingInt(row -> rank.getOrDefault(row.key(), Integer.MAX_VALUE)));
            }
            case NEAREST -> rows.sort(Comparator.comparingDouble((NearbyRow row) -> distanceSquared(row.position(), viewer))
                    .thenComparing(BY_NAME));
            case NAME -> rows.sort(BY_NAME);
        }
        return rows;
    }

    static List<Object> keys(List<NearbyRow> rows) {
        List<Object> keys = new ArrayList<>(rows.size());
        for (NearbyRow row : rows) keys.add(row.key());
        return List.copyOf(keys);
    }

    private static double distanceSquared(Point a, Point b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
