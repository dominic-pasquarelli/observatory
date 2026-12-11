package dev.observatory.network;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.SpawnerData;
import dev.observatory.model.SpawnerData.Body;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Check;
import dev.observatory.model.SpawnerData.CountBasis;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.model.SpawnerData.Site;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpawnerCodecTest {
    private static final BlockPoint BLOCK = new BlockPoint(-30, 12, 4);

    /** A radius-1 check whose cells cycle through every kind, at negative coordinates. */
    private static Check check(int cellCount, float pass) {
        var cells = new ArrayList<Cell>();
        Kind[] kinds = Kind.values();
        for (int index = 0; index < cellCount; index++) {
            Kind kind = kinds[index % kinds.length];
            Kind limit = kind == Kind.PARTIAL ? Kind.BLOCKS : kind;
            cells.add(SpawnerCodec.placed(new Cell(0, 0, 0, kind, limit, index * 9 % 256, 255 - index), BLOCK, 1, index));
        }
        return new Check(BLOCK, true, Rules.DARK_MONSTER, false, 16, CountBasis.VANILLA,
                new BlockBounds(-34, 8, 0, -26, 16, 8),
                List.of(new Body(-29.3f, 12f, 4.2f, -28.7f, 13.95f, 4.8f)), 1, cells, Check.planned(1),
                pass, 0.75f, 0.0625f, true,
                List.of(new Site(-30, 12, 4, "minecraft:zombie", 16, false), new Site(-20, 12, 4, "minecraft:skeleton", -1, true)),
                5);
    }

    private static Snapshot snapshot(Check check) {
        var center = new Point(-29.5, 12.5, 4.5);
        var view = new SpawnerView(center, "minecraft:zombie", 20, 200, 800, 4, 4, 16, 1, 6, false, false, false, check);
        var world = new WorldOverlay(WorldLayer.SPAWNER, new Point(-30, 12, 4), 1, SpawnerData.legacyTiles(check), true,
                "", 3, 900).withAttemptBounds(new BlockBounds(-34, 11, 0, -26, 13, 8)).withSpawner(view);
        return new Snapshot(900, 900, "minecraft:overworld", "ok", "", List.of(), List.of(), null, world);
    }

    @Test void checkRoundTripsAndRebuildsTheWorldTiles() {
        for (var expected : List.of(snapshot(check(Check.planned(1), 0.5f)), snapshot(check(10, -1)))) {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                SnapshotCodec.write(buf, expected);
                var decoded = SnapshotCodec.read(buf);
                assertEquals(expected, decoded);
                assertEquals(0, buf.readableBytes());
                assertEquals(new WorldTile(-31, 11, 3, 0), decoded.world().tiles().getFirst(),
                        "The first cell is the lowest feet height's north-west corner, as unknown");
            } finally {buf.release();}
        }
    }

    @Test void fullSizeCheckFitsTheSnapshotBudget() {
        int radius = 24;
        var block = new BlockPoint(0, 64, 0);
        var cells = new ArrayList<Cell>();
        for (int index = 0; index < Check.planned(radius); index++) {
            cells.add(SpawnerCodec.placed(new Cell(0, 0, 0, Kind.PARTIAL, Kind.TOO_BRIGHT, 128, 64), block, radius, index));
        }
        var bodies = new ArrayList<Body>();
        for (int i = 0; i < 32; i++) bodies.add(new Body(i, 64, 0, i + 0.6f, 65.95f, 0.6f));
        var sites = new ArrayList<Site>();
        for (int i = 0; i < 16; i++) sites.add(new Site(i, 64, 0, "m:" + "a".repeat(254), 16, true));
        var check = new Check(block, false, Rules.NOT_MODELLED, true, 16, CountBasis.MODDED,
                new BlockBounds(-24, 40, -24, 24, 88, 24), bodies, radius, cells, cells.size(), -1, 0.4f, 0.2f, true,
                sites, 4096);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SpawnerCodec.write(buf, check);
            assertTrue(buf.readableBytes() < 40_000, "A full check stays small: " + buf.readableBytes() + " bytes");
            assertEquals(check, SpawnerCodec.read(buf));
        } finally {buf.release();}
    }

    @Test void encoderRefusesTilesOrCellsThatDisagreeWithTheCheck() {
        var good = snapshot(check(Check.planned(1), 0.5f));
        var forged = good.withWorld(new WorldOverlay(WorldLayer.SPAWNER, good.world().origin(), 1,
                List.of(new WorldTile(-30, 12, 4, 3)), true, "", 3, 900).withSpawner(good.world().spawner()));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertThrows(EncoderException.class, () -> SnapshotCodec.write(buf, forged));
            var cells = new ArrayList<>(check(2, 0.5f).cells());
            cells.set(1, new Cell(99, 12, 4, Kind.PASSES, Kind.PASSES, 255, 255));
            var c = check(2, 0.5f);
            var misplaced = new Check(c.block(), c.clicked(), c.rules(), c.extraData(), c.range(), c.countBasis(),
                    c.countBox(), c.counted(), 1, cells, c.plannedCells(), c.passOdds(), c.fitOdds(), c.unknownOdds(),
                    c.lightSampled(), c.sites(), c.sitesFound());
            buf.clear();
            assertThrows(EncoderException.class, () -> SpawnerCodec.write(buf, misplaced));
        } finally {buf.release();}
    }

    @Test void decoderRejectsOutOfRangeValues() {
        var check = check(Check.planned(1), 0.5f);
        // Offsets from the encoded check: block 12, clicked 1, then the rules byte.
        rejects(check, b -> b.setByte(13, Rules.values().length), "an unknown rules value");
        int afterBox = 12 + 1 + 1 + 1 + 1 + 1 + 1 + 24;
        rejects(check, b -> b.setFloat(afterBox + 1, Float.NaN), "a NaN counted box");
        int radiusAt = afterBox + 1 + 24;
        rejects(check, b -> b.setByte(radiusAt + 1, 26), "a cell plan that doesn't match the radius");
        int firstCell = radiusAt + 3;
        rejects(check, b -> b.setByte(firstCell, Kind.values().length), "an unknown cell kind");
        int oddsAt = firstCell + 4 * Check.planned(1);
        rejects(check, b -> b.setFloat(oddsAt, 1.5f), "odds above one");
        rejects(check, b -> b.setFloat(oddsAt + 4, -0.5f), "negative odds other than unknown");
        var withoutSites = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SpawnerCodec.write(withoutSites, check);
            withoutSites.setByte(withoutSites.writerIndex() - 1, 1);
            assertThrows(DecoderException.class, () -> SpawnerCodec.read(withoutSites), "fewer found than listed");
        } finally {withoutSites.release();}
    }

    @Test void queryCarriesAPickedSpawnerOnlyForTheSpawnerLayer() {
        var picked = new WorldRequest(WorldLayer.SPAWNER, 0, 7, new BlockPoint(-30_000_000, -64, 29_999_999));
        assertEquals(picked, roundTrip(picked));
        var nearest = new WorldRequest(WorldLayer.SPAWNER, 0, 8);
        assertEquals(nearest, roundTrip(nearest));
        var buf = registryBuffer();
        try {
            QueryPayload.CODEC.encode(buf, query(new WorldRequest(WorldLayer.BLOCK_LIGHT, 0, 9, new BlockPoint(1, 2, 3))));
            assertThrows(DecoderException.class, () -> QueryPayload.CODEC.decode(buf));
        } finally {buf.release();}
    }

    private static QueryPayload query(WorldRequest world) {
        return new QueryPayload(true, 32, null, ScanMode.NONE, world, null, null, null, null, false);
    }

    private static RegistryFriendlyByteBuf registryBuffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
    }

    private static WorldRequest roundTrip(WorldRequest world) {
        var buf = registryBuffer();
        try {
            QueryPayload.CODEC.encode(buf, query(world));
            var result = QueryPayload.CODEC.decode(buf);
            assertEquals(0, buf.readableBytes());
            return result.world();
        } finally {buf.release();}
    }

    private static void rejects(Check check, Consumer<FriendlyByteBuf> corrupt, String what) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SpawnerCodec.write(buf, check);
            corrupt.accept(buf);
            assertThrows(DecoderException.class, () -> SpawnerCodec.read(buf), "Reject " + what);
        } finally {buf.release();}
    }
}
