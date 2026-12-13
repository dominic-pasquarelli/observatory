package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Check;
import dev.observatory.model.SpawnerData.CountBasis;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.model.SpawnerData.Site;
import dev.observatory.spawner.AttemptSpread;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class SpawnerTextTest {
    private static final BlockPoint BLOCK = new BlockPoint(10, 64, -5);

    /** A range-1 check; {@code cells} picks each cell's kind and shares by raster index. */
    private static Check check(IntFunction<Cell> cells, float pass, List<Site> sites) {
        var list = new ArrayList<Cell>();
        for (int index = 0; index < Check.planned(1); index++) {
            Cell cell = cells.apply(index);
            int dy = index / 9 - 1, dz = index % 9 / 3 - 1, dx = index % 3 - 1;
            list.add(new Cell(BLOCK.x() + dx, BLOCK.y() + dy, BLOCK.z() + dz, cell.kind(), cell.limit(), cell.fit(), cell.rule()));
        }
        return new Check(BLOCK, false, Rules.DARK_MONSTER, false, 16, CountBasis.VANILLA,
                new BlockBounds(9, 63, -6, 11, 65, -4), List.of(), 1, list, list.size(), pass, 0.6f, 0, false,
                sites, sites.size());
    }

    private static Cell of(Kind kind) { return new Cell(0, 0, 0, kind, kind, kind.spawns() ? 255 : 0, 255); }

    /** Floor below, open room at the spawner's level, a half-blocked row above. */
    private static Cell room(int index) {
        int dy = index / 9 - 1;
        if (dy < 0) return of(Kind.BLOCKS);
        if (dy == 0) return of(Kind.PASSES);
        return new Cell(0, 0, 0, Kind.PARTIAL, Kind.BLOCKS, 128, 255);
    }

    private static SpawnerView view(Check check, int nearby) {
        return new SpawnerView(new Point(10.5, 64.5, -4.5), "minecraft:zombie", 40, 200, 800, 4, 1, 16, nearby, 6,
                true, false, false, check);
    }

    @Test void aimedColumnNamesEachFeetHeightAndItsShareOfAttempts() {
        var check = check(SpawnerTextTest::room, 0.5f, List.of());
        String expected = "Spawner column 10, -5 · below blocked · level spawns · above 50% spawns · gets "
                + SpawnerText.percent(AttemptSpread.cellShare(0, 1) * AttemptSpread.cellShare(0, 1)) + " of attempts";
        assertEquals(expected, SpawnerText.aimed(check, 1, 10, -5));
        assertTrue(SpawnerText.aimed(check, 1, 11, -6).startsWith("Spawner column 11, -6 · below blocked"));
        assertNull(SpawnerText.aimed(check, 1, 12, -5), "Outside the checked square");
        assertEquals("<0.1%", SpawnerText.percent(0.0005), "A sliver of attempts never reads as none");
        assertEquals("0%", SpawnerText.percent(0));
    }

    @Test void liveLineUsesTheExactPositionAndCountsEverySpawnerListed() {
        var sites = List.of(new Site(10, 64, -5, "minecraft:zombie", 16, true), new Site(40, 64, -5, "minecraft:skeleton", 6, false),
                new Site(0, 30, 0, "minecraft:blaze", -1, true));
        var check = check(SpawnerTextTest::room, 0.5f, sites);
        assertEquals("Spawner 5.0 of 16 blocks · running · here 2 of 3 run", SpawnerText.live(check, 10.5, 64.5, 0.5));
        assertEquals("Spawner 26.0 of 16 blocks · move 10.0 closer · here 2 of 3 run",
                SpawnerText.live(check, 36.5, 64.5, -4.5), "Out of its own range but inside the skeleton spawner's");
        // The engine's test is strictly closer than the range.
        assertTrue(SpawnerText.live(check, 26.5, 64.5, -4.5).contains("move 0.0 closer"));
    }

    @Test void mainLossCountsPartialBlocksByTheirLimit() {
        var check = check(index -> index / 9 == 1 ? of(Kind.TOO_BRIGHT) : new Cell(0, 0, 0, Kind.PARTIAL, Kind.BLOCKS, 100, 255),
                0, List.of());
        assertEquals(Kind.BLOCKS, SpawnerText.worstLoss(check, 1), "Two heights of partial blocks outweigh one of light");
        var lines = new ArrayList<Component>();
        SpawnerText.describe(view(check(index -> of(Kind.TOO_BRIGHT), 0, List.of()), 2), null, lines);
        assertTrue(text(lines).contains("No attempt can spawn now; most are stopped by light."));
    }

    @Test void detailsGiveOddsRateAndAFullCountBox() {
        var lines = new ArrayList<Component>();
        SpawnerText.describe(view(check(SpawnerTextTest::room, 0.5f, List.of()), 6), null, lines);
        var all = text(lines);
        assertTrue(all.contains("Attempts that spawn ≈ 50% · body fits 60% · estimate"), all::toString);
        assertTrue(all.stream().anyMatch(line -> line.startsWith("≈ ") && line.contains("mobs per cycle")));
        assertTrue(all.contains("Counted in the box 6 of 6 · full"));
        assertTrue(all.stream().anyMatch(line -> line.startsWith("While full, each cycle ends without spawning")));
        assertTrue(all.contains("Running: a player within 16 blocks."));
    }

    @Test void legendCountsOnlyTheShownHeights() {
        var lines = new ArrayList<Component>();
        SpawnerText.legend(check(SpawnerTextTest::room, 0.5f, List.of()), SpawnerClient.Heights.LEVEL, lines);
        var all = text(lines);
        assertTrue(all.contains("■ Spawns · 9"));
        assertFalse(all.stream().anyMatch(line -> line.startsWith("■ Blocked by blocks")), "No blocked cells at the level");
    }

    private static List<String> text(List<Component> lines) {
        return lines.stream().map(Component::getString).toList();
    }
}
