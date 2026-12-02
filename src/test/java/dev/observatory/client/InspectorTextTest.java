package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.TradeItem;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.TradeOffer;
import dev.observatory.model.InspectionData.WardenView;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class InspectorTextTest {
    private static final HorseView TAME = new HorseView(20, 0.2, 0.6, true, true, 0, false);

    @Test void missingMobDistinguishesNoSelectionFromAnUnobservedOne() {
        Snapshot expired = Snapshot.message("expired", "The observation lease expired.");
        var none = text(input(expired, null, false, true));
        var gone = text(input(expired, null, true, true));
        assertEquals(List.of("Choose a mob from Nearby or use Inspect click in the world.", "The observation lease expired."), none);
        assertEquals("The selected mob is unloaded or outside the inspection radius.", gone.getFirst());
    }

    @Test void clientViewShowsOnlyClientTrackedFacts() {
        var cow = TestMobs.mob(1, "Daisy").age(-200).build();
        var lines = text(input(TestMobs.snapshot(cow), cow, true, false));
        assertEquals("Observed mob", lines.getFirst());
        assertTrue(lines.contains("Health  10.0 HP · Young"));
        assertFalse(lines.contains("Terrain estimate"));
        assertFalse(lines.contains("Movement"));
    }

    @Test void terrainResultForAnotherMobIsNotAttributedToTheSelection() {
        var cow = TestMobs.mob(1, "Daisy").build();
        var scan = new AreaScan(new UUID(0, 9), new Point(0, 64, 0), 16, List.of(), false, "", "current", true,
                false, 40, 0, 0);
        var snapshot = new Snapshot(100, 6000, TestMobs.OVERWORLD, "ok", "", List.of(cow), List.of(), scan);
        var lines = text(input(snapshot, cow, true, true));
        assertTrue(lines.contains("Scan terrain around this mob or compare with nearby fence gates open."));
        assertFalse(lines.stream().anyMatch(line -> line.contains("connected surfaces")));
    }

    @Test void wardenLinesKeepTheWordingTheSmokeAndExportsRelyOn() {
        var target = new EntityTarget("Smoke Target", "minecraft:villager", new Point(3, 64, 4));
        var warden = TestMobs.mob(2, "Smoke Warden").type("minecraft:warden", "hostile")
                .warden(new WardenView(100, 80, "angry", target, new BlockPoint(1, 64, -7)))
                .attack(target).targetBlock(new BlockPoint(4, 64, -9)).build();
        var lines = text(input(TestMobs.snapshot(warden), warden, true, true));
        assertEquals("Warden anger", lines.getFirst());
        assertEquals("Angry · Anger 100 · Angry at 80", lines.get(1));
        assertTrue(lines.contains("Leading suspect  Smoke Target · 3, 64, 4"));
        assertTrue(lines.contains("Remembered disturbance  1, 64, -7"));
        assertTrue(lines.contains("Target block  4, 64, -9"));
        assertTrue(lines.contains("Attack target  Smoke Target · 3, 64, 4"));
    }

    @Test void chosenMateOutsideObservationsIsReportedForAdultsOnly() {
        var adult = TestMobs.mob(3, "Juniper").type("minecraft:horse", "livestock").horse(TAME).build();
        var foal = TestMobs.mob(4, "Pip").type("minecraft:horse", "livestock").horse(TAME).age(-100).build();
        var adultLines = text(new InspectorText.Input(TestMobs.snapshot(adult), adult, true, true, Optional.empty(),
                null, true, Component::literal));
        var foalLines = text(new InspectorText.Input(TestMobs.snapshot(foal), foal, true, true, Optional.empty(),
                null, true, Component::literal));
        assertTrue(adultLines.contains("The chosen horse is outside the current observations."));
        assertFalse(foalLines.stream().anyMatch(line -> line.contains("chosen horse") || line.contains("Choose a nearby")));
        assertTrue(foalLines.contains("Waiting · foal"));
    }

    @Test void tradesTakeTheJumpAnchorAndUseTheItemNameResolver() {
        var offer = new TradeOffer(new TradeItem("minecraft:emerald", 2, ""), null,
                new TradeItem("minecraft:bread", 6, ""), 12, 12);
        var trades = new TradeListing(2, 15, true, false, List.of(offer));
        var horseTrader = TestMobs.mob(5, "Odd").horse(TAME).trades(trades).build();
        var detail = InspectorText.details(new InspectorText.Input(TestMobs.snapshot(horseTrader), horseTrader, true,
                true, Optional.empty(), null, false, id -> Component.literal("<" + id + ">")));
        var lines = detail.lines().stream().map(Component::getString).toList();
        assertEquals("Trades", lines.get(detail.anchor()));
        assertTrue(lines.contains("• 2 × <minecraft:emerald> → 6 × <minecraft:bread>"));
        assertTrue(lines.contains("Out of stock · 12/12 used"));
    }

    @Test void noAnchorWithoutHorseOrTrades() {
        var cow = TestMobs.mob(1, "Daisy").build();
        assertEquals(-1, InspectorText.details(input(TestMobs.snapshot(cow), cow, true, true)).anchor());
    }

    private static InspectorText.Input input(Snapshot snapshot, MobView mob, boolean selected, boolean serverTools) {
        return new InspectorText.Input(snapshot, mob, selected, serverTools, Optional.empty(), null, false,
                Component::literal);
    }

    private static List<String> text(InspectorText.Input input) {
        return InspectorText.details(input).lines().stream().map(Component::getString).toList();
    }
}
