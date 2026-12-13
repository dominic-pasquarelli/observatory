package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerList;
import dev.observatory.model.InspectionData.SpawnerRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class NearbyRowsTest {
    private final MobView zombie = TestMobs.mob(1, "Zombie").type("minecraft:zombie", "hostile").build();
    private final MobView cow = TestMobs.mob(2, "Daisy").build();
    private final SpawnerRow zombies = new SpawnerRow(new BlockPoint(10, 20, -30), "minecraft:zombie", 137, 16, true);
    private final SpawnerRow idle = new SpawnerRow(new BlockPoint(40, 12, 8), "minecraft:cave_spider", 20, 16, false);
    private final SpawnerRow unset = new SpawnerRow(new BlockPoint(-4, 30, 6), "", -1, 16, true);
    private final Snapshot snapshot = TestMobs.snapshot(zombie, cow)
            .withSpawners(new SpawnerList(List.of(zombies, idle, unset), false));

    @Test void allListsMobsThenSpawnersAndSpawnersListsOnlySpawners() {
        var all = NearbyRows.matching(NearbyRows.of(snapshot), NearbyCategory.ALL, "");
        assertEquals(List.of(zombie.id(), cow.id(), zombies.block(), idle.block(), unset.block()), keys(all));
        var spawners = NearbyRows.matching(NearbyRows.of(snapshot), NearbyCategory.SPAWNERS, "");
        assertEquals(List.of(zombies.block(), idle.block(), unset.block()), keys(spawners));
    }

    @Test void mobCategoriesNeverListSpawners() {
        for (NearbyCategory category : List.of(NearbyCategory.HOSTILE, NearbyCategory.LIVESTOCK,
                NearbyCategory.VILLAGER, NearbyCategory.OTHER)) {
            var rows = NearbyRows.matching(NearbyRows.of(snapshot), category, "");
            assertTrue(rows.stream().allMatch(row -> row instanceof NearbyRow.OfMob), category + " holds mobs only");
        }
        assertEquals(List.of(zombie.id()), keys(NearbyRows.matching(NearbyRows.of(snapshot), NearbyCategory.HOSTILE, "")));
    }

    @Test void searchMatchesSpawnerRowsByMobNameTheWordSpawnerAndTypeId() {
        var rows = NearbyRows.of(snapshot);
        assertEquals(List.of(zombie.id(), zombies.block()), keys(NearbyRows.matching(rows, NearbyCategory.ALL, " ZOMBIE ")));
        assertEquals(List.of(zombies.block(), idle.block(), unset.block()),
                keys(NearbyRows.matching(rows, NearbyCategory.ALL, "spawner")));
        assertEquals(List.of(idle.block()), keys(NearbyRows.matching(rows, NearbyCategory.SPAWNERS, "cave_spider")));
        assertEquals(List.of(idle.block()), keys(NearbyRows.matching(rows, NearbyCategory.ALL, "cave spider")));
        assertEquals(List.of(), keys(NearbyRows.matching(rows, NearbyCategory.SPAWNERS, "daisy")));
    }

    @Test void theSdkListsFilterMobsAndSpawnersSeparately() {
        assertEquals(List.of(zombie), NearbyRows.matchingMobs(snapshot.mobs(), NearbyCategory.ALL, "zombie"));
        assertEquals(List.of(), NearbyRows.matchingMobs(snapshot.mobs(), NearbyCategory.SPAWNERS, ""));
        assertEquals(List.of(zombies), NearbyRows.matchingSpawners(snapshot.spawners().rows(), NearbyCategory.ALL, "zombie"));
        assertEquals(List.of(), NearbyRows.matchingSpawners(snapshot.spawners().rows(), NearbyCategory.HOSTILE, ""));
    }

    @Test void aClientViewSnapshotHasNoSpawnerRows() {
        assertEquals(List.of(zombie.id()), keys(NearbyRows.of(TestMobs.snapshot(zombie))));
    }

    @Test void rowTextNamesTheMobAndSaysWhatTheSpawnerIsWaitingFor() {
        assertEquals("Zombie spawner", SpawnerText.name(zombies));
        assertEquals("Cave Spider spawner", SpawnerText.name(idle));
        assertEquals("Spawner · mob type unavailable", SpawnerText.name(unset));
        assertEquals("Active · next attempt in 137 ticks", SpawnerText.status(zombies));
        assertEquals("Waiting for a player within 16 blocks", SpawnerText.status(idle));
        assertEquals("Active · timer resetting", SpawnerText.status(unset));
        assertEquals("Active · next attempt in 137 ticks · 10, 20, -30", SpawnerText.info(zombies));
        assertEquals(PanelStyle.WARNING, SpawnerText.statusColor(idle));
        assertEquals(PanelStyle.MUTED, SpawnerText.statusColor(zombies));
    }

    private static List<Object> keys(List<NearbyRow> rows) { return rows.stream().map(NearbyRow::key).toList(); }
}
