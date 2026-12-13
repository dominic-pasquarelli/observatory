package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.observatory.client.NearbyOrder.Sort;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerRow;
import java.util.List;
import org.junit.jupiter.api.Test;

class NearbyOrderTest {
    private static final Point ORIGIN = new Point(0, 64, 0);
    private final NearbyRow ash = row(TestMobs.mob(1, "Ash").at(9, 64, 0).build());
    private final NearbyRow birch = row(TestMobs.mob(2, "birch").at(2, 64, 0).build());
    private final NearbyRow cedar = row(TestMobs.mob(3, "Cedar").at(5, 64, 0).build());
    private final NearbyRow dune = row(TestMobs.mob(4, "Dune").at(1, 64, 0).build());
    /** "Zombie spawner", centered 3.5 blocks east of the origin. */
    private final NearbyRow zombies = new NearbyRow.OfSpawner(
            new SpawnerRow(new BlockPoint(3, 63, 0), "minecraft:zombie", 40, 16, true));

    @Test void keptOrderIgnoresTheServersDistanceReshuffle() {
        var shown = ids(ash, birch, cedar);
        // The server now reports nearest first, and the selected mob first.
        var next = NearbyOrder.arrange(shown, List.of(cedar, birch, ash), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, birch, cedar), next);
    }

    @Test void newMobsJoinAtTheEndInReportedOrderAndMissingOnesDrop() {
        var shown = ids(ash, birch, cedar);
        var next = NearbyOrder.arrange(shown, List.of(dune, cedar, ash, row(TestMobs.mob(5, "Elm").build())), Sort.KEPT, ORIGIN);
        assertEquals(List.of("Ash", "Cedar", "Dune", "Elm"), names(next));
    }

    @Test void mobThatLeavesAndReturnsIsTreatedAsNew() {
        var withoutBirch = NearbyOrder.keys(NearbyOrder.arrange(ids(ash, birch, cedar), List.of(ash, cedar), Sort.KEPT, ORIGIN));
        var back = NearbyOrder.arrange(withoutBirch, List.of(birch, ash, cedar), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, cedar, birch), back);
    }

    @Test void firstListingKeepsTheReportedOrder() {
        assertEquals(List.of(cedar, ash, birch), NearbyOrder.arrange(List.of(), List.of(cedar, ash, birch), Sort.KEPT, ORIGIN));
    }

    @Test void duplicateIdsInThePreviousOrderUseTheFirstPlace() {
        List<Object> shown = List.of(cedar.key(), ash.key(), cedar.key());
        assertEquals(List.of(cedar, ash), NearbyOrder.arrange(shown, List.of(ash, cedar), Sort.KEPT, ORIGIN));
    }

    @Test void nearestUsesTheViewerNotTheReportedOrderAndBreaksTiesByName() {
        var twin = row(TestMobs.mob(6, "Aspen").at(-2, 64, 0).build());
        var sorted = NearbyOrder.arrange(ids(ash, birch, cedar, dune), List.of(ash, cedar, birch, dune, twin), Sort.NEAREST, ORIGIN);
        assertEquals(List.of("Dune", "Aspen", "birch", "Cedar", "Ash"), names(sorted));
        var fromFarSide = NearbyOrder.arrange(List.of(), List.of(dune, ash), Sort.NEAREST, new Point(10, 64, 0));
        assertEquals(List.of(ash, dune), fromFarSide);
    }

    @Test void nameSortIgnoresCaseAndKeepsSameNamedMobsApart() {
        var otherAsh = row(TestMobs.mob(7, "ash").type("minecraft:allay", "other").build());
        var sorted = NearbyOrder.arrange(List.of(), List.of(cedar, ash, birch, otherAsh), Sort.NAME, ORIGIN);
        assertEquals(List.of(otherAsh, ash, birch, cedar), sorted);
    }

    @Test void arrangingDoesNotModifyTheSnapshotList() {
        var reported = List.of(cedar, ash);
        NearbyOrder.arrange(List.of(), reported, Sort.NAME, ORIGIN);
        assertEquals(List.of(cedar, ash), reported);
    }

    @Test void spawnerRowsKeepTheirPlaceAndJoinAfterKnownRows() {
        // The server lists mobs first and spawners after them; a new spawner joins at the end.
        var first = NearbyOrder.arrange(ids(ash, birch), List.of(birch, ash, zombies), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, birch, zombies), first);
        var later = NearbyOrder.arrange(NearbyOrder.keys(first), List.of(dune, ash, birch, zombies), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, birch, zombies, dune), later, "A known spawner stays put when a new mob arrives");
    }

    @Test void spawnerRowsSortWithMobsByDistanceAndByName() {
        var nearest = NearbyOrder.arrange(List.of(), List.of(ash, cedar, birch, dune, zombies), Sort.NEAREST, ORIGIN);
        assertEquals(List.of(dune, birch, zombies, cedar, ash), nearest);
        var named = NearbyOrder.arrange(List.of(), List.of(zombies, cedar, ash), Sort.NAME, ORIGIN);
        assertEquals(List.of("Ash", "Cedar", "Zombie spawner"), names(named));
    }

    @Test void spawnersWithTheSameNameAreOrderedByBlock() {
        var east = new NearbyRow.OfSpawner(new SpawnerRow(new BlockPoint(8, 63, 0), "minecraft:zombie", 40, 16, true));
        assertEquals(List.of(zombies, east), NearbyOrder.arrange(List.of(), List.of(east, zombies), Sort.NAME, ORIGIN));
    }

    private static NearbyRow row(MobView mob) { return new NearbyRow.OfMob(mob); }
    private static List<String> names(List<NearbyRow> rows) { return rows.stream().map(NearbyRow::name).toList(); }
    private static List<Object> ids(NearbyRow... rows) { return NearbyOrder.keys(List.of(rows)); }
}
