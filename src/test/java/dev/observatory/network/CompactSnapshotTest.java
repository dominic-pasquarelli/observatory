package dev.observatory.network;

import dev.observatory.model.InspectionData.*;
import dev.observatory.model.InspectionLimits;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Protocol 9: compact geometry and references to overlays the receiver already holds. */
class CompactSnapshotTest {
    private static final UUID MOB = new UUID(1, 2);

    @Test
    void farCellsFractionalPathsAndUnorderedTilesStayExact() {
        var path = List.of(new Point(0.5, 64, 0.5), new Point(1.3, 64.25, -7.0001), new Point(-3.5, 63, 2.5));
        var mob = mob(path);
        var scan = new AreaScan(MOB, new Point(10, 64, 10), 8,
                List.of(new Tile(10, 64, 10, 0), new Tile(400_000, 70, -9, 2)), false, "", "current", true, false, 1, 0, 0);
        var world = new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(0, 64, 0), 8,
                List.of(new WorldTile(3, 64, 1, 7), new WorldTile(-2, 64, 5, 0), new WorldTile(3, 65, 1, 15)),
                true, "", 1, 9);
        var enclosure = new EnclosureView(EnclosureStatus.OPEN, new Point(0.5, 64, 0.5),
                List.of(new EnclosureCell(0, 64, 1), new EnclosureCell(-1_000_000, 64, 1)), List.of(), 0, "", 2, 3);
        var snapshot = new Snapshot(5, 6, "minecraft:overworld", "ok", "", List.of(mob), List.of(), scan, world, enclosure);
        assertEquals(snapshot, roundTrip(snapshot));
    }

    @Test
    void scannerGeometryUsesCompactForms() {
        var grid = new ArrayList<WorldTile>();
        for (int z = -24; z <= 24; z++) {
            for (int x = -24; x <= 24; x++) grid.add(new WorldTile(x, 64, z, (x + z) & 15));
        }
        var world = new WorldOverlay(WorldLayer.SKY_LIGHT, new Point(0, 64, 0), 24, grid, true, "", 1, 0);
        var chunks = new ArrayList<WorldTile>();
        for (int z = -32; z <= 32; z += 16) {
            for (int x = -32; x <= 32; x += 16) chunks.add(new WorldTile(x, 64, z, 1));
        }
        var chunkLayer = new WorldOverlay(WorldLayer.CHUNKS, new Point(0, 64, 0), 24, chunks, true, "", 2, 0);
        var empty = snapshotWith(null, null, null);
        int base = encoded(empty).length;

        assertEquals(snapshotWith(null, world, null), roundTrip(snapshotWith(null, world, null)));
        assertEquals(snapshotWith(null, chunkLayer, null), roundTrip(snapshotWith(null, chunkLayer, null)));
        assertTrue(encoded(snapshotWith(null, world, null)).length - base < grid.size() + 64,
                "A row-major World layer should cost about one byte per tile");

        var path = new ArrayList<Point>();
        for (int node = 0; node < InspectionLimits.MAX_PATH_NODES; node++) path.add(new Point(node + 0.5, 64, -node + 0.5));
        int pathBytes = encoded(new Snapshot(0, 0, "", "ok", "", List.of(mob(path)), List.of(), null)).length
                - encoded(new Snapshot(0, 0, "", "ok", "", List.of(mob(List.of())), List.of(), null)).length;
        assertTrue(pathBytes <= 4 * path.size(), "Block-centre path nodes should cost about 3 bytes, was " + pathBytes);
    }

    @Test
    void malformedRasterIsRejected() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeVarInt(2);
            buf.writeByte(1);
            buf.writeInt(0); buf.writeInt(64); buf.writeInt(0);
            buf.writeVarInt(0); // zero spacing
            buf.writeVarInt(1);
            buf.writeByte(0); buf.writeByte(0);
            assertThrows(DecoderException.class, () -> CompactCodec.readRaster(buf, 16,
                    (x, y, z, value) -> true, WorldTile::new));
        } finally {
            buf.release();
        }
    }

    @Test
    void unchangedOverlaysAreReferencedAndRestored() {
        var delta = new OverlayDelta();
        var assembler = new SnapshotAssembler();
        var first = busySnapshot();
        var sentFirst = transmit(first, delta, assembler);
        assertEquals(first, sentFirst.assembled);

        var second = busySnapshot();
        var sentSecond = transmit(second, delta, assembler);
        assertEquals(second, sentSecond.assembled, "Referenced overlays must be restored exactly");
        var noScan = new Snapshot(second.gameTick(), second.dayTime(), second.dimension(), second.status(),
                second.message(), second.mobs(), second.pois(), null, null, null);
        int withoutOverlays = encoded(noScan).length;
        // Radius varint plus three fingerprints are all that a held overlay costs.
        assertTrue(sentSecond.bytes <= withoutOverlays + 1 + 3 * Integer.BYTES,
                "Unchanged overlays shouldn't be re-encoded: " + sentFirst.bytes + " -> " + sentSecond.bytes
                        + " (mobs alone " + withoutOverlays + ")");
        assertFalse(assembler.takeResync());

        var changedWorld = second.withWorld(null);
        assertEquals(changedWorld, transmit(changedWorld, delta, assembler).assembled,
                "An overlay the server stops sending must disappear");
    }

    @Test
    void mismatchedReferenceHidesTheOverlayAndRequestsResend() {
        var delta = new OverlayDelta();
        var snapshot = busySnapshot();
        transmit(snapshot, delta, new SnapshotAssembler());
        // A receiver that never saw the first message, such as after a lost reset.
        var stranger = new SnapshotAssembler();
        var restored = transmit(snapshot, delta, stranger).assembled;
        assertNull(restored.scan());
        assertNull(restored.world());
        assertTrue(stranger.takeResync(), "The next query must ask for a full resend");
        assertFalse(stranger.takeResync(), "One resend request per failure");

        delta.reset();
        assertEquals(snapshot, transmit(snapshot, delta, stranger).assembled);
    }

    @Test
    void inMemoryDeliveryUsesTheSendersObjects() {
        var snapshot = busySnapshot();
        var delta = new OverlayDelta();
        delta.next(snapshot);
        var reuse = delta.next(snapshot);
        assertTrue(reuse.any());
        // An integrated server can hand over the payload object without encoding it.
        assertEquals(snapshot, new SnapshotAssembler().assemble(new SnapshotPayload(snapshot, reuse, 32)));
    }

    @Test
    void busyVillageSnapshotStaysSmall() {
        int bytes = encoded(busySnapshot()).length;
        assertTrue(bytes < 128 * 1024, "A full busy-village snapshot should stay well under 128 KiB, was " + bytes);
    }

    private record Sent(Snapshot assembled, int bytes) {}

    private static Sent transmit(Snapshot snapshot, OverlayDelta delta, SnapshotAssembler assembler) {
        var reuse = delta.next(snapshot);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeVarInt(32);
            SnapshotCodec.write(buf, snapshot, reuse);
            int bytes = buf.readableBytes();
            int radius = buf.readVarInt();
            var decoded = SnapshotCodec.readWire(buf);
            assertEquals(0, buf.readableBytes());
            return new Sent(assembler.assemble(new SnapshotPayload(decoded.snapshot(), decoded.reuse(), radius)), bytes);
        } finally {
            buf.release();
        }
    }

    private static Snapshot busySnapshot() {
        var mobs = new ArrayList<MobView>();
        for (int index = 0; index < InspectionLimits.MAX_MOBS; index++) {
            var path = new ArrayList<Point>();
            for (int node = 0; node < InspectionLimits.MAX_PATH_NODES; node++) {
                path.add(new Point(index + 0.5, 64 + (node % 3 == 0 ? 1 : 0), node + 0.5));
            }
            mobs.add(mob(path));
        }
        var tiles = new ArrayList<Tile>();
        for (int x = -24; x <= 24 && tiles.size() < InspectionLimits.MAX_TILES; x++) {
            for (int z = -24; z <= 24 && tiles.size() < InspectionLimits.MAX_TILES; z++) {
                if (x * x + z * z <= 24 * 24) tiles.add(new Tile(100 + x, 64 + (x & 1), 200 + z, (x ^ z) & 3));
            }
        }
        var scan = new AreaScan(MOB, new Point(100, 64, 200), 24, tiles, true, "ESTIMATED terrain.",
                "open_gates", true, true, tiles.size(), 0, 0);
        var grid = new ArrayList<WorldTile>();
        for (int z = -24; z <= 24; z++) {
            for (int x = -24; x <= 24; x++) grid.add(new WorldTile(x, 64, z, (x * z) & 3));
        }
        var world = new WorldOverlay(WorldLayer.HOSTILE_SPAWN, new Point(0, 64, 0), 24, grid, true, "Hostile spawn", 4, 77);
        var cells = new ArrayList<EnclosureCell>();
        for (int z = -24; z <= 24; z++) {
            for (int x = -24; x <= 24; x++) cells.add(new EnclosureCell(x, 64, z));
        }
        var horse = new EnclosureAnimal(new UUID(0, 9), 9, "Horse", "minecraft:horse", new Point(0.5, 64, 0.5), 0,
                new HorseView(22, 0.26, 0.72, true, true, 0, false));
        var enclosure = new EnclosureView(EnclosureStatus.CLOSED, new Point(0.5, 64, 0.5), cells,
                java.util.Collections.nCopies(InspectionLimits.MAX_ENCLOSURE_ANIMALS, horse),
                InspectionLimits.MAX_ENCLOSURE_ANIMALS, "", 3, 50);
        return new Snapshot(1000, 6000, "minecraft:overworld", "ok", "Live observations of loaded mobs.",
                mobs, List.of(), scan, world, enclosure);
    }

    private static MobView mob(List<Point> path) {
        return new MobView(MOB, 7, "Villager", "minecraft:farmer", new Point(0.5, 64, 0.5), "minecraft:work",
                0, 4, false, true, List.of(new Destination("home", "minecraft:overworld", 3, 64, 4)), path, 0,
                List.of(new ScheduleEntry(0, "minecraft:idle")), List.of("Note"), "minecraft:villager", "villager",
                "ground", "Walking", new Point(3.5, 64, 4.5), 20, 20, null, null, null, null, null, null, null);
    }

    private static Snapshot snapshotWith(AreaScan scan, WorldOverlay world, EnclosureView enclosure) {
        return new Snapshot(1, 1, "minecraft:overworld", "ok", "", List.of(), List.of(), scan, world, enclosure);
    }

    private static Snapshot roundTrip(Snapshot snapshot) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf, snapshot);
            var result = SnapshotCodec.read(buf);
            assertEquals(0, buf.readableBytes());
            return result;
        } finally {
            buf.release();
        }
    }

    private static byte[] encoded(Snapshot snapshot) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf, snapshot);
            var bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally {
            buf.release();
        }
    }
}
