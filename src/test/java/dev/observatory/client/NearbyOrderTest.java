package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.observatory.client.NearbyOrder.Sort;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NearbyOrderTest {
    private static final Point ORIGIN = new Point(0, 64, 0);
    private final MobView ash = TestMobs.mob(1, "Ash").at(9, 64, 0).build();
    private final MobView birch = TestMobs.mob(2, "birch").at(2, 64, 0).build();
    private final MobView cedar = TestMobs.mob(3, "Cedar").at(5, 64, 0).build();
    private final MobView dune = TestMobs.mob(4, "Dune").at(1, 64, 0).build();

    @Test void keptOrderIgnoresTheServersDistanceReshuffle() {
        var shown = ids(ash, birch, cedar);
        // The server now reports nearest first, and the selected mob first.
        var next = NearbyOrder.arrange(shown, List.of(cedar, birch, ash), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, birch, cedar), next);
    }

    @Test void newMobsJoinAtTheEndInReportedOrderAndMissingOnesDrop() {
        var shown = ids(ash, birch, cedar);
        var next = NearbyOrder.arrange(shown, List.of(dune, cedar, ash, TestMobs.mob(5, "Elm").build()), Sort.KEPT, ORIGIN);
        assertEquals(List.of("Ash", "Cedar", "Dune", "Elm"), next.stream().map(MobView::name).toList());
    }

    @Test void mobThatLeavesAndReturnsIsTreatedAsNew() {
        var withoutBirch = NearbyOrder.ids(NearbyOrder.arrange(ids(ash, birch, cedar), List.of(ash, cedar), Sort.KEPT, ORIGIN));
        var back = NearbyOrder.arrange(withoutBirch, List.of(birch, ash, cedar), Sort.KEPT, ORIGIN);
        assertEquals(List.of(ash, cedar, birch), back);
    }

    @Test void firstListingKeepsTheReportedOrder() {
        assertEquals(List.of(cedar, ash, birch), NearbyOrder.arrange(List.of(), List.of(cedar, ash, birch), Sort.KEPT, ORIGIN));
    }

    @Test void duplicateIdsInThePreviousOrderUseTheFirstPlace() {
        List<UUID> shown = List.of(cedar.id(), ash.id(), cedar.id());
        assertEquals(List.of(cedar, ash), NearbyOrder.arrange(shown, List.of(ash, cedar), Sort.KEPT, ORIGIN));
    }

    @Test void nearestUsesTheViewerNotTheReportedOrderAndBreaksTiesByName() {
        var twin = TestMobs.mob(6, "Aspen").at(-2, 64, 0).build();
        var sorted = NearbyOrder.arrange(ids(ash, birch, cedar, dune), List.of(ash, cedar, birch, dune, twin), Sort.NEAREST, ORIGIN);
        assertEquals(List.of("Dune", "Aspen", "birch", "Cedar", "Ash"), sorted.stream().map(MobView::name).toList());
        var fromFarSide = NearbyOrder.arrange(List.of(), List.of(dune, ash), Sort.NEAREST, new Point(10, 64, 0));
        assertEquals(List.of(ash, dune), fromFarSide);
    }

    @Test void nameSortIgnoresCaseAndKeepsSameNamedMobsApart() {
        var otherAsh = TestMobs.mob(7, "ash").type("minecraft:allay", "other").build();
        var sorted = NearbyOrder.arrange(List.of(), List.of(cedar, ash, birch, otherAsh), Sort.NAME, ORIGIN);
        assertEquals(List.of(otherAsh, ash, birch, cedar), sorted);
    }

    @Test void arrangingDoesNotModifyTheSnapshotList() {
        var reported = List.of(cedar, ash);
        NearbyOrder.arrange(List.of(), reported, Sort.NAME, ORIGIN);
        assertEquals(List.of(cedar, ash), reported);
    }

    private static List<UUID> ids(MobView... mobs) { return NearbyOrder.ids(List.of(mobs)); }
}
