package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.EndermanBlock;
import dev.observatory.model.InspectionData.EndermanView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Cell;
import dev.observatory.model.TeleportData.Kind;
import dev.observatory.model.TeleportData.Layer;
import dev.observatory.model.TeleportData.Request;
import dev.observatory.model.TeleportData.Status;
import dev.observatory.model.TeleportData.View;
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

/** The teleport check's wire format and an enderman's details: round trips, peer bounds, and reuse once held. */
class TeleportCodecTest {
    private static final Point START = new Point(-300.5, 64, 1200.25);
    private static final UUID ENDERMAN = new UUID(5, 6);

    private static Layer random(List<Cell> cells) {
        return new Layer(Kind.RANDOM, START, 32, -32, 64, null, false, 0.12F, 0.5F, 0.02F, 0.3F, 0.01F, 0.05F, 0.004F, 0.001F,
                cells, cells.size());
    }

    private static Layer landed(float share) {
        return new Layer(Kind.RANDOM, START, 32, -32, 64, null, false, share, 0, 0, 0, 0, 0, 0, 0, List.of(), 0);
    }

    private static Layer chase(List<Cell> cells) {
        return new Layer(Kind.CHASE, new Point(-290, 64, 1210), 4, -8, 16, "Steve", true, 0.6F, 0.1F, 0, 0.3F, 0, 0, 0.05F, 0.02F,
                cells, cells.size() + 3);
    }

    private static View view(Layer random, Layer chase, List<String> notes) {
        return new View(Status.READY, 7, 1234, ENDERMAN, "minecraft:enderman", START, 100, random, chase, notes);
    }

    private static EndermanView enderman() {
        return new EndermanView("minecraft:grass_block", true, true, true, 120, 0.8F, true, 0.0267F, false, 12.5F, true, false,
                true, 3.2F, "Steve", 18.25F, true, true, 0.08F,
                List.of(new EndermanBlock(-301, 63, 1199, "minecraft:dirt", 0.03F)),
                List.of(new EndermanBlock(-300, 64, 1201, "minecraft:air", 0.2F)));
    }

    @Test
    void aViewAndAnEndermansDetailsRoundTripInTheSnapshot() {
        var cells = List.of(new Cell(-330, 30, 1239, TeleportData.ODDS_SCALE, 0, 0),
                new Cell(-270, 95, 1161, 1, 900, TeleportData.CELL_FAILED_BLOCKED | TeleportData.CELL_FAILED_LIQUID));
        View view = view(random(cells), chase(cells.subList(0, 1)), List.of("Follows the vanilla rules."));
        var mob = mob().withEnderman(enderman());
        var snapshot = snapshot(view, List.of(mob));
        var decoded = roundTrip(snapshot);
        assertEquals(view, decoded.teleport());
        assertEquals(enderman(), decoded.mobs().get(0).enderman());
        View unsupported = View.unavailable(Status.UNSUPPORTED, ENDERMAN, "minecraft:zombie", START, "Only endermen teleport.");
        assertEquals(unsupported, roundTrip(snapshot(unsupported, List.of())).teleport());
        View scanning = new View(Status.SCANNING, 8, 0, ENDERMAN, "minecraft:enderman", START, 42, null, null, List.of());
        assertEquals(scanning, roundTrip(snapshot(scanning, List.of())).teleport());
    }

    @Test
    void requestsRoundTripInTheQuery() {
        var check = new QueryPayload(true, 32, ENDERMAN, ScanMode.NONE, null, null, null, null, null, Request.of(ENDERMAN, 9));
        assertEquals(check, roundTrip(check));
        var clear = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null, null, Request.clearing(10));
        assertEquals(clear, roundTrip(clear));
        assertThrows(EncoderException.class, () -> roundTrip(
                new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null, null, new Request(null, 11, false))));
    }

    @Test
    void theWriterRefusesValuesOutsideTheBounds() {
        assertThrows(EncoderException.class, () -> write(view(landed(1.5F), null, List.of())));
        assertThrows(EncoderException.class, () -> write(view(landed(Float.NaN), null, List.of())));
        assertThrows(EncoderException.class, () -> write(view(random(List.of()), null,
                Collections.nCopies(InspectionLimits.MAX_TELEPORT_NOTES + 1, "n"))));
        assertThrows(EncoderException.class, () -> write(view(random(Collections.nCopies(InspectionLimits.MAX_TELEPORT_CELLS + 1,
                new Cell(-300, 64, 1200, 1, 0, 0))), null, List.of())));
        assertThrows(EncoderException.class, () -> write(view(null, chase(Collections.nCopies(InspectionLimits.MAX_CHASE_CELLS + 1,
                new Cell(-300, 64, 1200, 1, 0, 0))), List.of())));
        assertThrows(EncoderException.class, () -> write(view(random(List.of(new Cell(-301 + InspectionLimits.TELEPORT_CELL_REACH + 1,
                64, 1200, 1, 0, 0))), null, List.of())));
        assertThrows(EncoderException.class, () -> write(view(random(List.of(new Cell(-300, 64, 1200, 1, 0, 1 << 3))), null, List.of())));
        // A chase layer can't sit in the random slot.
        assertThrows(EncoderException.class, () -> write(view(chase(List.of()), null, List.of())));
    }

    @Test
    void theReaderRefusesWhatAHostilePeerCouldSend() {
        // A draw wider than any enderman's, written by hand past the writer's checks.
        assertRejected(buf -> {
            header(buf);
            buf.writeBoolean(true);
            SnapshotCodec.point(buf, START);
            buf.writeFloat(40);
            buf.writeByte(-32);
            buf.writeByte(64);
        });
        // A share over 1.
        assertRejected(buf -> {
            header(buf);
            buf.writeBoolean(true);
            SnapshotCodec.point(buf, START);
            buf.writeFloat(32);
            buf.writeByte(-32);
            buf.writeByte(64);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeFloat(2);
        });
        // More cells claimed than the layer's cap.
        assertRejected(buf -> {
            header(buf);
            buf.writeBoolean(true);
            SnapshotCodec.point(buf, START);
            buf.writeFloat(32);
            buf.writeByte(-32);
            buf.writeByte(64);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            for (int i = 0; i < 8; i++) buf.writeFloat(0);
            buf.writeVarInt(1_000_000);
            buf.writeVarInt(InspectionLimits.MAX_TELEPORT_CELLS + 1);
        });
        // An enderman holding more blocks than the list allows.
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var view = enderman();
            buf.writeBoolean(true);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeVarInt(0);
            for (int i = 0; i < 3; i++) buf.writeFloat(0);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeFloat(view.viewerDistance());
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeBoolean(false);
            buf.writeFloat(3);
            buf.writeBoolean(false);
            buf.writeFloat(0);
            buf.writeBoolean(false);
            buf.writeBoolean(true);
            buf.writeVarInt(InspectionLimits.MAX_ENDERMAN_BLOCKS + 1);
            assertThrows(DecoderException.class, () -> TeleportCodec.readEnderman(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void worstCaseCheckFitsThePayloadBudget() {
        View view = worstCase();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            TeleportCodec.write(buf, view);
            int bytes = buf.readableBytes();
            assertTrue(bytes < 64 * 1024, "The largest teleport check should stay under 64 KiB, was " + bytes);
            assertEquals(view, TeleportCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void aHeldViewIsReusedNotResent() {
        var delta = new OverlayDelta();
        var assembler = new SnapshotAssembler();
        View view = worstCase();
        int first = transmit(snapshot(view, List.of()), delta, assembler, view);
        int second = transmit(snapshot(view, List.of()), delta, assembler, view);
        assertTrue(second < first / 100, "A held teleport view is referenced, not resent: " + first + " then " + second);
    }

    private static View worstCase() {
        int reach = InspectionLimits.TELEPORT_CELL_REACH;
        int baseX = (int) Math.floor(START.x()), baseZ = (int) Math.floor(START.z());
        var cells = new ArrayList<Cell>();
        for (int i = 0; i < InspectionLimits.MAX_TELEPORT_CELLS; i++) {
            cells.add(new Cell(baseX - reach + i % (2 * reach + 1), 64 - 400 + i % 800, baseZ + reach - i / (2 * reach + 1) % (2 * reach + 1),
                    i % 65_536, 65_535 - i % 65_536, i % (TeleportData.CELL_FLAGS + 1)));
        }
        var notes = Collections.nCopies(InspectionLimits.MAX_TELEPORT_NOTES, "n".repeat(InspectionLimits.MAX_TEXT));
        return view(random(cells), chase(cells.subList(0, InspectionLimits.MAX_CHASE_CELLS)), notes);
    }

    private static void header(FriendlyByteBuf buf) {
        buf.writeByte(Status.READY.ordinal());
        buf.writeVarInt(1);
        buf.writeLong(0);
        buf.writeBoolean(false);
        SnapshotCodec.text(buf, "minecraft:enderman");
        SnapshotCodec.point(buf, START);
        buf.writeByte(100);
    }

    private static void assertRejected(java.util.function.Consumer<FriendlyByteBuf> writer) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            writer.accept(buf);
            assertThrows(DecoderException.class, () -> TeleportCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    private static MobView mob() {
        return new MobView(ENDERMAN, 9, "Enderman", "", START, "idle", 0, 0, false, false, List.of(), List.of(), 0, List.of(),
                List.of(), "minecraft:enderman", "hostile", "ground", "", null, 40, 40, null, null, null, null, null, null, null);
    }

    private static Snapshot snapshot(View teleport, List<MobView> mobs) {
        return new Snapshot(1, 6000, "minecraft:overworld", "ok", "", mobs, List.of(), null, null).withTeleport(teleport);
    }

    private static void write(View view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            TeleportCodec.write(buf, view);
        } finally {
            buf.release();
        }
    }

    private static int transmit(Snapshot snapshot, OverlayDelta delta, SnapshotAssembler assembler, View expected) {
        var payload = new SnapshotPayload(snapshot, delta.next(snapshot), 32);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            SnapshotPayload.CODEC.encode(buf, payload);
            int bytes = buf.readableBytes();
            assertEquals(expected, assembler.assemble(SnapshotPayload.CODEC.decode(buf)).teleport());
            return bytes;
        } finally {
            buf.release();
        }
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

    private static QueryPayload roundTrip(QueryPayload query) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            QueryPayload.CODEC.encode(buf, query);
            var result = QueryPayload.CODEC.decode(buf);
            assertEquals(0, buf.readableBytes());
            return result;
        } finally {
            buf.release();
        }
    }
}
