package dev.observatory.client;

import dev.observatory.model.InspectionData.MobView;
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
 */
final class NearbyOrder {
    enum Sort {
        /** Rows stay put: known mobs keep their place, new mobs join at the end. */
        KEPT,
        /** Nearest to the viewer first, re-sorted on every snapshot. */
        NEAREST,
        /** Alphabetical by name, then type. */
        NAME
    }

    private static final Comparator<MobView> BY_NAME = Comparator
            .comparing(MobView::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(MobView::type)
            .thenComparing(MobView::id);

    private NearbyOrder() {}

    /**
     * Arranges {@code incoming} for display.
     *
     * @param previous the row order last shown, by mob ID
     * @param viewer the position distances are measured from; required for {@link Sort#NEAREST}
     */
    static List<MobView> arrange(List<UUID> previous, List<MobView> incoming, Sort sort, Point viewer) {
        List<MobView> rows = new ArrayList<>(incoming);
        switch (sort) {
            case KEPT -> {
                Map<UUID, Integer> rank = new HashMap<>(previous.size() * 2);
                for (int index = 0; index < previous.size(); index++) rank.putIfAbsent(previous.get(index), index);
                // A stable sort keeps the reported order among new mobs, which all share the last rank.
                rows.sort(Comparator.comparingInt(mob -> rank.getOrDefault(mob.id(), Integer.MAX_VALUE)));
            }
            case NEAREST -> rows.sort(Comparator.comparingDouble((MobView mob) -> distanceSquared(mob.position(), viewer))
                    .thenComparing(BY_NAME));
            case NAME -> rows.sort(BY_NAME);
        }
        return rows;
    }

    static List<UUID> ids(List<MobView> mobs) {
        List<UUID> ids = new ArrayList<>(mobs.size());
        for (MobView mob : mobs) ids.add(mob.id());
        return List.copyOf(ids);
    }

    private static double distanceSquared(Point a, Point b) {
        double dx = a.x() - b.x(), dy = a.y() - b.y(), dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
