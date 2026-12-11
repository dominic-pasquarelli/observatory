package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.Preference;
import dev.observatory.model.WanderData.Request;
import dev.observatory.model.WanderData.Rule;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Source;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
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

/** The wander check's wire format: round trips, bounds a peer can't exceed, and reuse once held. */
class WanderCodecTest {
    private static final Point START = new Point(-300, 64, 1200);
    private static final UUID COW = new UUID(3, 4);

    private static final Rule DRY = new Rule(Source.STROLL_DRY, Sampler.LAND, 10, 7, Preference.GRASS, 1);

    private static View view(List<Cell> cells, List<String> notes) {
        return view(DRY, new Rule(Source.VILLAGER_NEAR_PLACE, Sampler.LAND, 8, 6, Preference.NONE, 0.3F), cells, notes);
    }

    private static View view(Rule area, Rule next, List<Cell> cells, List<String> notes) {
        return new View(Status.READY, 7, 1234, COW, "minecraft:cow", area, next, START, 24, 100, 0.02F, 0.001F, 0.15F, 0,
                0.004F, 0.002F, 812, cells, cells.size(), notes);
    }

    @Test
    void aViewRoundTripsInTheSnapshot() {
        var cells = List.of(new Cell(-300, 64, 1201, WanderData.ODDS_SCALE, 12, 0, WanderData.CELL_WALKABLE),
                new Cell(-290, 71, 1190, 3, 0, 0, WanderData.CELL_UNREACHABLE),
                new Cell(-339, 20, 1239, 0, 900, 8, WanderData.CELL_REACH_UNKNOWN));
        View view = view(cells, List.of("Some draws land in chunks that aren't loaded; they count as no pick."));
        assertEquals(view, roundTrip(snapshot(view)).wander());
        View unsupported = View.unavailable(Status.UNSUPPORTED, COW, "minecraft:spider", START, "It climbs walls.");
        assertEquals(unsupported, roundTrip(snapshot(unsupported)).wander());
        View notDrawn = view(DRY, null, cells, List.of("Next pick not drawn: it is walking to its workstation."));
        assertEquals(notDrawn, roundTrip(snapshot(notDrawn)).wander());
    }

    @Test
    void requestsRoundTripInTheQuery() {
        var check = new QueryPayload(true, 32, COW, ScanMode.NONE, null, null, null, null, Request.of(COW, 9));
        assertEquals(check, roundTrip(check));
        var clear = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null, Request.clearing(10));
        assertEquals(clear, roundTrip(clear));
        assertThrows(EncoderException.class, () -> roundTrip(
                new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null, new Request(null, 11, false))));
    }

    @Test
    void outOfRangeValuesAreRejected() {
        assertThrows(EncoderException.class, () -> write(share(1.5F)));
        assertThrows(EncoderException.class, () -> write(share(Float.NaN)));
        assertThrows(EncoderException.class, () -> write(view(List.of(), Collections.nCopies(InspectionLimits.MAX_WANDER_NOTES + 1, "n"))));
        assertThrows(EncoderException.class, () -> write(view(
                Collections.nCopies(InspectionLimits.MAX_WANDER_CELLS + 1, new Cell(-300, 64, 1200, 1, 1, 0, 0)), List.of())));
        assertThrows(EncoderException.class, () -> write(view(List.of(new Cell(-300 + InspectionLimits.WANDER_CELL_REACH + 1, 64,
                1200, 1, 1, 0, 0)), List.of())));
        // Flags and a box no vanilla mob uses, as a hostile peer could send them.
        assertRejected(view(List.of(new Cell(-300, 64, 1200, 1, 1, 0, 1 << 6)), List.of()));
        assertRejected(view(new Rule(Source.STROLL, Sampler.EXACT, 40, 7, Preference.NONE, 1), null, List.of(), List.of()));
        assertRejected(view(DRY, new Rule(Source.STROLL, Sampler.EXACT, 10, 7, Preference.NONE, 2), List.of(), List.of()));
    }

    @Test
    void worstCaseWanderCheckFitsThePayloadBudget() {
        View view = worstCase();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            WanderCodec.write(buf, view);
            int bytes = buf.readableBytes();
            assertTrue(bytes < 80 * 1024, "The largest wander check should stay under 80 KiB, was " + bytes);
            assertEquals(view, WanderCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void aHeldViewIsReusedNotResent() {
        var delta = new OverlayDelta();
        var assembler = new SnapshotAssembler();
        View view = worstCase();
        int first = transmit(snapshot(view), delta, assembler, view);
        int second = transmit(snapshot(view), delta, assembler, view);
        assertTrue(second < first / 100, "A held wander view is referenced, not resent: " + first + " then " + second);
    }

    /** Every cell at its farthest, with every note at full length. */
    static View worstCase() {
        var cells = new ArrayList<Cell>(InspectionLimits.MAX_WANDER_CELLS);
        int reach = InspectionLimits.WANDER_CELL_REACH;
        for (int i = 0; i < InspectionLimits.MAX_WANDER_CELLS; i++) {
            cells.add(new Cell(-300 - reach + i % (2 * reach + 1), 64 - 300 + i % 600, 1200 + reach - i / (2 * reach + 1) % (2 * reach + 1),
                    i % 65_536, 65_535 - i % 65_536, i % 256, i % (WanderData.CELL_FLAGS + 1)));
        }
        var notes = Collections.nCopies(InspectionLimits.MAX_WANDER_NOTES, "n".repeat(InspectionLimits.MAX_TEXT));
        return view(cells, notes);
    }

    private static View share(float share) {
        return view(new Rule(Source.STROLL, Sampler.EXACT, 10, 7, Preference.NONE, share), null, List.of(), List.of());
    }

    private static void write(View view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            WanderCodec.write(buf, view);
        } finally {
            buf.release();
        }
    }

    private static void assertRejected(View view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            // Written byte by byte as a peer might, bypassing the writer's own checks.
            buf.writeByte(view.status().ordinal());
            buf.writeVarInt(view.requestId());
            buf.writeLong(view.sampledAt());
            buf.writeBoolean(true);
            buf.writeUUID(view.mob());
            SnapshotCodec.text(buf, view.type());
            for (Rule rule : new Rule[] {view.area(), view.next()}) {
                buf.writeBoolean(rule != null);
                if (rule == null) continue;
                buf.writeByte(rule.source().ordinal());
                buf.writeByte(rule.sampler().ordinal());
                buf.writeByte(rule.horizontal());
                buf.writeByte(rule.vertical());
                buf.writeByte(rule.preference().ordinal());
                buf.writeFloat(rule.share());
            }
            for (int i = 0; i < 6; i++) buf.writeFloat(0);
            SnapshotCodec.point(buf, view.start());
            buf.writeVarInt(view.radius());
            buf.writeByte(view.progress());
            buf.writeVarInt(view.starts());
            buf.writeVarInt(view.allCells());
            buf.writeVarInt(view.cells().size());
            for (Cell cell : view.cells()) {
                buf.writeByte(cell.x() - (int) view.start().x());
                buf.writeByte(cell.z() - (int) view.start().z());
                buf.writeShort(cell.y() - (int) view.start().y());
                buf.writeByte(cell.flags());
                buf.writeShort(cell.next());
                buf.writeShort(cell.pull());
                buf.writeByte(cell.cost());
            }
            buf.writeVarInt(0);
            assertThrows(DecoderException.class, () -> WanderCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    private static Snapshot snapshot(View wander) {
        return new Snapshot(1, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null, null, null, null, null, wander);
    }

    private static int transmit(Snapshot snapshot, OverlayDelta delta, SnapshotAssembler assembler, View expected) {
        var payload = new SnapshotPayload(snapshot, delta.next(snapshot), 32);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            SnapshotPayload.CODEC.encode(buf, payload);
            int bytes = buf.readableBytes();
            assertEquals(expected, assembler.assemble(SnapshotPayload.CODEC.decode(buf)).wander());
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
