package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Builds and filters the Nearby rows. Pure functions of their arguments. */
final class NearbyRows {
    private NearbyRows() {}

    /** Every reported row: mobs in the reported order, then spawners nearest first. */
    static List<NearbyRow> of(Snapshot snapshot) {
        List<NearbyRow> rows = new ArrayList<>(snapshot.mobs().size() + snapshot.spawners().rows().size());
        for (MobView mob : snapshot.mobs()) rows.add(new NearbyRow.OfMob(mob));
        for (SpawnerRow spawner : snapshot.spawners().rows()) rows.add(new NearbyRow.OfSpawner(spawner));
        return rows;
    }

    /** The rows a category and a search leave, in the order given. */
    static List<NearbyRow> matching(List<NearbyRow> rows, NearbyCategory category, String search) {
        String query = normalize(search);
        return rows.stream().filter(row -> switch (row) {
            case NearbyRow.OfMob mob -> matches(mob.mob(), category, query);
            case NearbyRow.OfSpawner spawner -> matches(spawner.spawner(), category, query);
        }).toList();
    }

    static List<MobView> matchingMobs(List<MobView> mobs, NearbyCategory category, String search) {
        String query = normalize(search);
        return mobs.stream().filter(mob -> matches(mob, category, query)).toList();
    }

    static List<SpawnerRow> matchingSpawners(List<SpawnerRow> spawners, NearbyCategory category, String search) {
        String query = normalize(search);
        return spawners.stream().filter(spawner -> matches(spawner, category, query)).toList();
    }

    private static String normalize(String search) { return search.strip().toLowerCase(Locale.ROOT); }

    private static boolean matches(MobView mob, NearbyCategory category, String query) {
        if (category != NearbyCategory.ALL && !category.name().equalsIgnoreCase(mob.category())) return false;
        return query.isEmpty() || contains(mob.name(), query) || contains(mob.type(), query)
                || contains(PanelText.typeName(mob.type()), query)
                || contains(PanelText.shortId(mob.profession()).replace('_', ' '), query);
    }

    /** A spawner matches its row name, such as "Zombie spawner", and the stored type id. */
    private static boolean matches(SpawnerRow spawner, NearbyCategory category, String query) {
        if (category != NearbyCategory.ALL && category != NearbyCategory.SPAWNERS) return false;
        return query.isEmpty() || contains(SpawnerText.name(spawner), query) || contains(spawner.entityId(), query);
    }

    private static boolean contains(String text, String query) {
        return text.toLowerCase(Locale.ROOT).contains(query);
    }
}
