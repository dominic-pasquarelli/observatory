package dev.observatory.network;

import dev.observatory.model.InspectionData.*;
import dev.observatory.model.InspectionLimits;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotCodecTest {
    private final UUID id = UUID.fromString("143c4ca9-160c-4202-9de3-11b6ee45c714");
    private MobView villager() {
        return new MobView(id, 42, "Ada", "minecraft:farmer", new Point(2.5, 65, -3.5),
                "minecraft:work", -100, 8, false, false,
                List.of(new Destination("home", "minecraft:overworld", -12, 65, 24)),
                List.of(new Point(2.5,65,-3.5),new Point(3.5,65,-3.5)), 1,
                List.of(new ScheduleEntry(0,"minecraft:idle"),new ScheduleEntry(13000,"minecraft:rest")),
                List.of("Food reflects inventory only"), "minecraft:villager", "villager", "ground",
                "Walk target", new Point(-2, 65, -9.5), 16, 20,
                new TradeListing(2, 15, true, false, List.of(
                        new TradeOffer(new TradeItem("minecraft:emerald", 12, ""), new TradeItem("minecraft:book", 1, ""),
                                new TradeItem("minecraft:enchanted_book", 1, "Mending"), 12, 12),
                        new TradeOffer(new TradeItem("minecraft:paper", 24, ""), null,
                                new TradeItem("minecraft:emerald", 1, ""), 0, 16))),
                new BellView(new Point(8.5, 67.5, -9.5), 32), null, null, new BlockPoint(-2, 65, -10), null, null);
    }
    private Snapshot snapshot() {
        return new Snapshot(123456, 6000, "minecraft:overworld", "ok", "Live observation",
                List.of(villager()), List.of(new PoiView("minecraft:home", -12,65,24,0)),
                new AreaScan(id, new Point(2,65,-3), 12,
                        List.of(new Tile(2,65,-3,0), new Tile(3,65,-3,2), new Tile(4,65,-3,3)),
                        true, "Scan edge reached", "open_gates", true, true, 1, 1, 1),
                new WorldOverlay(WorldLayer.HOSTILE_SPAWN, new Point(2, 65, -3), 24,
                        List.of(new WorldTile(2, 65, -3, 3), new WorldTile(3, 65, -3, 4)), true,
                        "Standard hostile ground spawn candidates", 27, 123400));
    }
    @Test void preservesIdentityNegativeCoordinatesAgeAndUnknownFrontier() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf,snapshot());
            assertEquals(snapshot(),SnapshotCodec.read(buf));
            assertEquals(0,buf.readableBytes());
        } finally {buf.release();}
    }
    @Test void rejectsOversizedInboundListBeforeAllocating() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeLong(0).writeLong(0);
            buf.writeUtf("").writeUtf("ok").writeUtf("");
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class,()->SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void refusesOversizedOutboundSnapshots() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var invalid = new Snapshot(0,0,"","ok","",Collections.nCopies(InspectionLimits.MAX_MOBS+1,villager()),List.of(),null);
            assertThrows(EncoderException.class,()->SnapshotCodec.write(buf,invalid));
        } finally {buf.release();}
    }
    @Test void emptyFailureResponseIsNotMistakenForAnObservation() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var denial = Snapshot.message("denied","Operator permission required");
            SnapshotCodec.write(buf,denial);
            assertEquals(denial,SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void rejectsInvalidWorldTileValue() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var world = new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(0, 64, 0), 12,
                    List.of(new WorldTile(0, 64, 0, 17)), true, "", 1, 0);
            SnapshotCodec.write(buf, snapshot().withWorld(world));
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void preservesNewWorldLayersAndRejectsMisalignedChunkTiles() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (WorldLayer layer : List.of(WorldLayer.SKY_LIGHT, WorldLayer.SLIME_CHUNKS)) {
                var world = new WorldOverlay(layer, new Point(-5, 39, 11), 24,
                        List.of(new WorldTile(-16, 39, 0, layer.chunkTiles() ? 2 : 15)),
                        true, "", 4, 123400);
                SnapshotCodec.write(buf, snapshot().withWorld(world));
                assertEquals(world, SnapshotCodec.read(buf).world());
                assertEquals(0, buf.readableBytes());
            }
            var misaligned = new WorldOverlay(WorldLayer.SLIME_CHUNKS, new Point(0, 39, 0), 24,
                    List.of(new WorldTile(-1, 39, 0, 2)), true, "", 1, 0);
            SnapshotCodec.write(buf, snapshot().withWorld(misaligned));
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void snapshotsDoNotRetainMutableCollectorLists() {
        var values = new ArrayList<MobView>(); values.add(villager());
        var snapshot = new Snapshot(0,0,"","ok","",values,List.of(),null);
        values.clear();
        assertEquals(1,snapshot.mobs().size());
        assertThrows(UnsupportedOperationException.class,()->snapshot.mobs().clear());
    }
    @Test void preservesThreeDimensionalStructureBoundsAndGolemAttemptEnvelope() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var bounds = new BlockBounds(-12, 63, -27, 3, 76, -11);
            var structures = new WorldOverlay(WorldLayer.STRUCTURES, new Point(-6, 67, -20), InspectionLimits.MAX_RADIUS,
                    List.of(), true, "", 15, 123);
            structures = structures.withStructures(List.of(
                    new StructureBox("minecraft:woodland_mansion", bounds, true, true)));
            var golems = new WorldOverlay(WorldLayer.GOLEM_SPAWN, new Point(-6, 67, -20), 8,
                    List.of(new WorldTile(-6, 67, -20, 4)), true, "", 16, 124).withAttemptBounds(bounds);
            for (WorldOverlay world : List.of(structures, golems)) {
                SnapshotCodec.write(buf, snapshot().withWorld(world));
                assertEquals(world, SnapshotCodec.read(buf).world());
                assertEquals(0, buf.readableBytes());
            }
            var inverted = new BlockBounds(12, 63, -27, 3, 76, -11);
            SnapshotCodec.write(buf, snapshot().withWorld(golems.withAttemptBounds(inverted)));
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void preservesFarmDiagnosticsAndSpawnerStatus() {
        var origin = new Point(2.5, 63.5, -7.5);
        // Without a check there are no spawner tiles: they travel in the check (see SpawnerCodecTest).
        var spawner = new WorldOverlay(WorldLayer.SPAWNER, origin, 4, List.of(), true, "", 5, 2400)
                .withAttemptBounds(new BlockBounds(-2, 62, -12, 6, 64, -4))
                .withSpawner(new SpawnerView(origin, "minecraft:zombie", 17, 200, 800, 4, 4, 16, -1, 6,
                        false, false, true));
        var horse = new MobView(new UUID(0, 2), 2, "Horse", "", origin, "idle", -200, 0, false, false,
                List.of(), List.of(), 0, List.of(), List.of(), "minecraft:horse", "livestock", "ground", "", null,
                22, 26, null, null, new HorseView(26, 0.23, 0.61, true, false, 0, false), null, null, null, null);
        var allay = new MobView(new UUID(0, 3), 3, "Allay", "", origin, "idle", 0, 0, false, false,
                List.of(), List.of(), 0, List.of(), List.of(), "minecraft:allay", "other", "other", "", null,
                20, 20, null, null, null, new AllayView(true, false, 1234), null, null, null);
        var expected = new Snapshot(2400, 2400, "minecraft:overworld", "ok", "", List.of(horse, allay),
                List.of(), null, spawner);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf, expected);
            assertEquals(expected, SnapshotCodec.read(buf));
            assertEquals(0, buf.readableBytes());
        } finally {buf.release();}
    }
    @Test void preservesSpawnerRowsTheirOrderAndTheTruncationMark() {
        var rows = List.of(new SpawnerRow(new BlockPoint(-12, -40, 300), "minecraft:zombie", 137, 16, true),
                new SpawnerRow(new BlockPoint(4, 12, -9), "", -1, 0, false));
        for (boolean truncated : new boolean[] {false, true}) {
            var expected = snapshot().withSpawners(new SpawnerList(rows, truncated));
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                SnapshotCodec.write(buf, expected);
                var decoded = SnapshotCodec.read(buf);
                assertEquals(expected, decoded);
                assertEquals(rows, decoded.spawners().rows());
                assertEquals(truncated, decoded.spawners().truncated());
                assertEquals(0, buf.readableBytes());
            } finally {buf.release();}
        }
        assertEquals(SpawnerList.EMPTY, snapshot().spawners(), "A snapshot without rows has an empty list, never null");
    }
    @Test void boundsSpawnerRowsInBothDirections() {
        var row = new SpawnerRow(new BlockPoint(0, 64, 0), "minecraft:zombie", 20, 16, true);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var tooMany = snapshot().withSpawners(new SpawnerList(
                    Collections.nCopies(InspectionLimits.MAX_SPAWNER_ROWS + 1, row), true));
            assertThrows(EncoderException.class, () -> SnapshotCodec.write(buf, tooMany));
            buf.clear();
            // A hostile sender announces more rows than the protocol allows, after empty mob and POI lists.
            buf.writeLong(0).writeLong(0);
            buf.writeUtf("").writeUtf("ok").writeUtf("");
            buf.writeVarInt(0).writeVarInt(0);
            buf.writeVarInt(InspectionLimits.MAX_SPAWNER_ROWS + 1);
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
            for (var invalid : List.of(new SpawnerRow(row.block(), "minecraft:zombie", -2, 16, true),
                    new SpawnerRow(row.block(), "minecraft:zombie", 20, -1, true))) {
                buf.clear();
                SnapshotCodec.write(buf, snapshot().withSpawners(new SpawnerList(List.of(invalid), false)));
                assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
            }
        } finally {buf.release();}
    }
    @Test void spawnerTargetRoundTripsAndOnlyTheSpawnerLayerTakesOne() {
        var target = new WorldTarget("minecraft:the_nether", -31, 70, 2_000_000);
        var chosen = new QueryPayload(true, 32, null, ScanMode.NONE, new WorldRequest(WorldLayer.SPAWNER, -2, 9, target), null);
        var nearest = new QueryPayload(true, 32, null, ScanMode.NONE, new WorldRequest(WorldLayer.SPAWNER, 0, 10), null);
        assertEquals(chosen, roundTrip(chosen));
        assertEquals(nearest, roundTrip(nearest));
        assertNull(roundTrip(nearest).world().target());
        assertThrows(IllegalArgumentException.class, () -> new WorldRequest(WorldLayer.BLOCK_LIGHT, 0, 11, target));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            QueryPayload.CODEC.encode(buf, chosen);
            // enabled, radius, no selection, no terrain scan, a world request: the layer is the sixth byte.
            assertEquals(11, buf.getByte(5));
            buf.setByte(5, 2);
            assertThrows(DecoderException.class, () -> QueryPayload.CODEC.decode(buf));
        } finally {buf.release();}
    }
    private static QueryPayload roundTrip(QueryPayload query) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            QueryPayload.CODEC.encode(buf, query);
            var result = QueryPayload.CODEC.decode(buf);
            assertEquals(0, buf.readableBytes());
            return result;
        } finally {buf.release();}
    }
    @Test void keepsWalkBlockCombatTargetAndWardenSuspectSeparate() {
        var origin = new Point(-5.5, 52, 4.5);
        var walkBlock = new BlockPoint(-9, 51, 8);
        var combatTarget = new EntityTarget("Target", "minecraft:zombie", new Point(-1.5, 50, 6));
        var suspect = new EntityTarget("Suspect", "minecraft:player", new Point(-16.5, 51, 11));
        var warden = new MobView(new UUID(0, 4), 4, "Warden", "", origin, "", 0, 0, false, false,
                List.of(), List.of(), 0, List.of(), List.of(), "minecraft:warden", "hostile", "ground",
                "Remembered walk target", new Point(-8.5, 51, 8.5), 500, 500, null, null, null, null,
                walkBlock, combatTarget, new WardenView(126, 80, "angry", suspect, new BlockPoint(-17, 51, 10)));
        var expected = new Snapshot(200, 200, "minecraft:overworld", "ok", "", List.of(warden), List.of(), null);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf, expected);
            assertEquals(expected, SnapshotCodec.read(buf));
            assertEquals(0, buf.readableBytes());
        } finally {buf.release();}
    }
    @Test void worstCaseAllowedGeometryFitsClientPayloadBudget() {
        var base=villager();
        var target = new EntityTarget("t".repeat(256), "m:" + "a".repeat(254), new Point(5, 65, 12));
        var block = new BlockPoint(-1, 64, 3);
        var max=new MobView(id,42,"x".repeat(256),"p".repeat(256),base.position(),"a".repeat(256),0,0,false,true,
                Collections.nCopies(InspectionLimits.MAX_DESTINATIONS,new Destination("home","minecraft:overworld",1,2,3)),
                Collections.nCopies(InspectionLimits.MAX_PATH_NODES,new Point(1,2,3)),0,
                Collections.nCopies(InspectionLimits.MAX_SCHEDULE,new ScheduleEntry(0,"minecraft:idle")),
                Collections.nCopies(InspectionLimits.MAX_NOTES,"n".repeat(256)),
                "minecraft:warden", "hostile", "ground", "Wandering", new Point(-1, 64, 3), 500, 500,
                null, null, null, null, block, target, new WardenView(150, 80, "angry", target, block));
        var item = new TradeItem("m:" + "a".repeat(254), 64, "d".repeat(256));
        var listing = new TradeListing(5, 999, true, true,
                Collections.nCopies(InspectionLimits.MAX_TRADE_OFFERS, new TradeOffer(item, item, item, 12, 12)));
        var mobs = new ArrayList<>(Collections.nCopies(InspectionLimits.MAX_MOBS, max));
        mobs.set(0, new MobView(id, 43, max.name(), max.profession(), max.position(), max.activity(), 0, 0,
                false, true, max.destinations(), max.path(), max.pathIndex(), max.schedule(), max.notes(),
                "minecraft:villager", "villager", "ground", max.intent(), max.target(), 20, 20, listing, base.bell(),
                null, null, block, null, null));
        var horse = new EnclosureAnimal(new UUID(0, 222), 222, "h".repeat(256), "minecraft:horse",
                new Point(-2.5, 64, 3.5), 0, new HorseView(22, 0.26, 0.72, true, true, 300, false),
                300, "a".repeat(256), true);
        // Route points far from the anchor take the wide cell encoding.
        var check = new EnclosureCheck("m:" + "c".repeat(254), true, 99, EnclosureStatus.OPEN, "n".repeat(256),
                Collections.nCopies(InspectionLimits.MAX_ROUTE_POINTS, new BlockPoint(-1_000_000, 64, 1_000_000)),
                Collections.nCopies(InspectionLimits.MAX_WEAK_SPOTS, new WeakSpot(-1_000_000, 64, 3, RouteStep.DIAGONAL)));
        var enclosure = new EnclosureView(EnclosureStatus.CLOSED_TO_WANDERING, new Point(-2.5, 64, 2.5),
                Collections.nCopies(InspectionLimits.MAX_ENCLOSURE_CELLS, new EnclosureCell(-2, 64, 3)),
                Collections.nCopies(InspectionLimits.MAX_ENCLOSURE_ANIMALS, horse),
                InspectionLimits.MAX_ENCLOSURE_ANIMALS + 1, "n".repeat(256), 77, 2600,
                Collections.nCopies(InspectionLimits.MAX_ENCLOSURE_EDGES,
                        new EnclosureEdge(1_000_000, 64, -1_000_000, 3, BarrierKind.AVOIDED)),
                Collections.nCopies(InspectionLimits.MAX_ENCLOSURE_CHECKS, check));
        var large=new Snapshot(0,0,"minecraft:overworld","ok","",mobs,
                Collections.nCopies(InspectionLimits.MAX_POIS,new PoiView("minecraft:home",1,2,3,0)),
                new AreaScan(id,new Point(0,64,0),24,Collections.nCopies(InspectionLimits.MAX_TILES,new Tile(1,64,2,0)),true,"truncated", "current", true, false, InspectionLimits.MAX_TILES, 0, 0),
                new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(0, 64, 0), 24,
                        Collections.nCopies(InspectionLimits.MAX_WORLD_TILES, new WorldTile(0, 64, 0, 15)),
                        true, "", 1, 0), enclosure, ApiaryCodecTest.worstCase(), VillageCodecTest.worstCase(),
                WanderCodecTest.worstCase(), new SpawnerList(Collections.nCopies(InspectionLimits.MAX_SPAWNER_ROWS,
                        new SpawnerRow(new BlockPoint(-30_000_000, -64, 30_000_000), "m:" + "s".repeat(254),
                                Integer.MAX_VALUE, Integer.MAX_VALUE, true)), true));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf,large);
            assertTrue(buf.readableBytes()<1_048_576,"Must fit NeoForge clientbound payload limit, was "+buf.readableBytes());
            assertEquals(large,SnapshotCodec.read(buf));
        } finally {buf.release();}
    }

    @Test void preservesPenEdgesSpeciesChecksAndRosterState() {
        var edges = new ArrayList<EnclosureEdge>();
        for (BarrierKind kind : BarrierKind.values()) {
            for (int side = 0; side < 4; side++) edges.add(new EnclosureEdge(-3 + side, 63 + kind.ordinal(), 7, side, kind));
        }
        var calf = new EnclosureAnimal(new UUID(0, 5), 5, "Cow", "minecraft:cow", new Point(-1.5, 64, 2.5), -2400,
                null, 0, "Following parent", false);
        var mother = new EnclosureAnimal(new UUID(0, 6), 6, "Cow", "minecraft:cow", new Point(-2.5, 64, 2.5), 0,
                null, 412, "Seeking a mate", true);
        var chicken = new EnclosureCheck("minecraft:chicken", false, 3, EnclosureStatus.OPEN, "Can walk out.",
                List.of(new BlockPoint(-2, 64, 3), new BlockPoint(-1, 64, 4), new BlockPoint(40, 70, -900)),
                List.of(new WeakSpot(-1, 64, 4, RouteStep.DIAGONAL), new WeakSpot(40, 70, -900, RouteStep.JUMP)));
        var cows = new EnclosureCheck("minecraft:cow", false, 2, EnclosureStatus.CLOSED_TO_WANDERING,
                "Relies on rails.", List.of(), List.of());
        var expected = snapshot().withEnclosure(new EnclosureView(EnclosureStatus.CLOSED_TO_WANDERING,
                new Point(-2.5, 64, 2.5), List.of(new EnclosureCell(-2, 64, 3)), List.of(calf, mother), 2,
                "Relies on rails.", 9, 1200, edges, List.of(cows, chicken)));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf, expected);
            assertEquals(expected, SnapshotCodec.read(buf));
            assertEquals(0, buf.readableBytes());
        } finally {buf.release();}
    }

    @Test void edgesOnlyFaceHorizontalSides() {
        assertThrows(IllegalArgumentException.class, () -> new EnclosureEdge(0, 64, 0, 4, BarrierKind.WALL));
        assertThrows(IllegalArgumentException.class, () -> new EnclosureEdge(0, 64, 0, -1, BarrierKind.WALL));
    }

    @Test void rejectsImpossibleEnclosureOccupantTotals() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var enclosure = new EnclosureView(EnclosureStatus.OPEN, new Point(0, 64, 0), List.of(),
                    List.of(), 1, "", 0, 0);
            SnapshotCodec.write(buf, snapshot().withEnclosure(enclosure));
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
}
