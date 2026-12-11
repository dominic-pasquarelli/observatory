package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Bee;
import dev.observatory.model.ApiaryData.Column;
import dev.observatory.model.ApiaryData.Finding;
import dev.observatory.model.ApiaryData.Hive;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Stats;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

/** Protocol 12: the bee check request and result, their bounds, and reuse of a finished result. */
class ApiaryCodecTest {
    private static final Point ANCHOR = new Point(-120.5, 70.5, 64.5);

    @Test
    void observedReachableAndModelledPartsSurviveTheWire() {
        View view = view();
        View decoded = roundTrip(snapshot(view)).apiary();
        assertEquals(view, decoded);
        assertTrue(decoded.findings().get(1).modelled(), "A modelled finding must stay marked as a model estimate");
        assertFalse(decoded.findings().get(0).modelled());
        assertEquals(ApiaryData.Harm.DROWNING.ordinal(), decoded.markers().get(2).detail());
    }

    @Test
    void messagesAndProgressCarryNoModelledParts() {
        var scanning = new View(Status.SCANNING, ANCHOR, 32, 42, "Reading the terrain: 42%.", 7, 900, List.of(), List.of(),
                List.of(), List.of(), List.of(), Stats.NONE, List.of(), 0, 0);
        assertEquals(scanning, roundTrip(snapshot(scanning)).apiary());
        var unsupported = View.message(Status.UNSUPPORTED, ANCHOR, "This hive comes from a mod.").withRequest(3, 10);
        assertEquals(unsupported, roundTrip(snapshot(unsupported)).apiary());
        assertNull(roundTrip(snapshot(null)).apiary());
    }

    @Test
    void outOfRangeValuesAreRejected() {
        View base = view();
        var badHive = new Hive(1, 64, 1, 4, 0, 0, 0, 0);
        assertRejected(with(base, List.of(badHive), base.bees(), base.markers(), base.stats(), base.radius()));
        var otherHive = new Hive(1, 64, 1, 0, 0, 0, 6, 0);
        assertRejected(with(base, List.of(otherHive), base.bees(), base.markers(), base.stats(), base.radius()));
        var strayBee = new Bee(new Point(0, 64, 0), base.hives().size(), 10, 0);
        assertRejected(with(base, base.hives(), List.of(strayBee), base.markers(), base.stats(), base.radius()));
        var flowerWithCause = new Marker(-118, 70, 66, MarkerKind.FLOWER, 1, 0);
        assertRejected(with(base, base.hives(), base.bees(), List.of(flowerWithCause), base.stats(), base.radius()));
        var unknownCause = new Marker(-118, 70, 66, MarkerKind.DEATH, ApiaryData.Harm.values().length, 1);
        assertRejected(with(base, base.hives(), base.bees(), List.of(unknownCause), base.stats(), base.radius()));
        var share = new Stats(1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1001, 0);
        assertRejected(with(base, base.hives(), base.bees(), base.markers(), share, base.radius()));
        assertRejected(with(base, base.hives(), base.bees(), base.markers(), base.stats(),
                InspectionLimits.MAX_APIARY_RADIUS + 1));
        var column = new View(Status.READY, ANCHOR, 8, 100, "", 1, 1, List.of(), List.of(),
                List.of(new Column(-120, 70, 64, ApiaryData.COLUMN_FLAGS + 1)), List.of(), List.of(), Stats.NONE,
                List.of(), 0, 0);
        assertRejected(column);
    }

    @Test
    void oversizedListsAreRejectedBeforeAllocating() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeByte(Status.READY.ordinal());
            buf.writeVarInt(1);
            buf.writeLong(0);
            SnapshotCodec.point(buf, ANCHOR);
            buf.writeVarInt(8);
            buf.writeByte(100);
            SnapshotCodec.text(buf, "");
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> ApiaryCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void requestsRoundTripInTheQuery() {
        var pick = new ApiaryData.Request(-120, 70, 64, 5, false, true);
        var query = new QueryPayload(true, 32, new UUID(1, 2), ScanMode.NONE, null, null, pick, null, null, true);
        assertEquals(query, roundTrip(query));
        var clear = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, ApiaryData.Request.clearing(6), null, null, false);
        assertEquals(clear, roundTrip(clear));
        var none = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null, null, false);
        assertEquals(none, roundTrip(none));
    }

    @Test
    void aFinishedCheckIsReferencedNotResent() {
        var delta = new OverlayDelta();
        var assembler = new SnapshotAssembler();
        var first = snapshot(view());
        var sentFirst = transmit(first, delta, assembler);
        assertEquals(first, sentFirst.assembled());
        var sentSecond = transmit(snapshot(view()), delta, assembler);
        assertEquals(first, sentSecond.assembled(), "A referenced bee check must be restored exactly");
        assertTrue(sentSecond.bytes() < sentFirst.bytes() / 2,
                "An unchanged bee check shouldn't be re-encoded: " + sentFirst.bytes() + " -> " + sentSecond.bytes());
        assertFalse(assembler.takeResync());

        var stranger = new SnapshotAssembler();
        assertNull(transmit(snapshot(view()), delta, stranger).assembled().apiary(),
                "A receiver that never held the check must not show a stale one");
        assertTrue(stranger.takeResync());

        var cleared = transmit(snapshot(null), delta, assembler).assembled();
        assertNull(cleared.apiary(), "A check the server stops sending must disappear");
    }

    @Test
    void worstCaseBeeCheckFitsThePayloadBudget() {
        View view = worstCase();
        assertEquals(InspectionLimits.MAX_APIARY_COLUMNS, view.columns().size());
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ApiaryCodec.write(buf, view);
            int bytes = buf.readableBytes();
            assertTrue(bytes < 192 * 1024, "The largest bee check should stay under 192 KiB, was " + bytes);
            assertEquals(view, ApiaryCodec.read(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    /** The largest bee check the limits allow, with far points that force the wide cell encoding. */
    static View worstCase() {
        var columns = new ArrayList<Column>();
        int radius = InspectionLimits.MAX_APIARY_RADIUS;
        for (int z = -radius; z <= radius; z++) {
            for (int x = -radius; x <= radius; x++) {
                columns.add(new Column(x, 64, z, ApiaryData.COLUMN_FLAGS & ~ApiaryData.COLUMN_UNKNOWN));
            }
        }
        var markers = Collections.nCopies(InspectionLimits.MAX_APIARY_MARKERS,
                new Marker(1_000_000, 64, -1_000_000, MarkerKind.DEATH, 5, Integer.MAX_VALUE));
        var trail = Collections.nCopies(InspectionLimits.MAX_ROUTE_POINTS, new BlockPoint(-1_000_000, 64, 1_000_000));
        var hives = Collections.nCopies(InspectionLimits.MAX_APIARY_HIVES,
                new Hive(1_000_000, 64, 1_000_000, 3, 64, InspectionLimits.MAX_APIARY_BEES, 5, ApiaryData.HIVE_FLAGS));
        var bees = Collections.nCopies(InspectionLimits.MAX_APIARY_BEES,
                new Bee(new Point(1.25, 64.5, -3.75), InspectionLimits.MAX_APIARY_HIVES - 1, 10, ApiaryData.BEE_FLAGS));
        var findings = Collections.nCopies(InspectionLimits.MAX_NOTES, new Finding(true, "f".repeat(256)));
        var stats = new Stats(Integer.MAX_VALUE, 3, 48, 1, 2, 3, 4, 5, 6, 7, 8, 9, 1000, 1000);
        return new View(Status.READY, new Point(0.5, 64.5, 0.5), radius, 100, "n".repeat(256), Integer.MAX_VALUE,
                Long.MAX_VALUE, hives, bees, columns, markers, Collections.nCopies(InspectionLimits.MAX_APIARY_TRAILS, trail),
                stats, findings, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    static View view() {
        var hives = List.of(
                new Hive(-121, 70, 64, 2, 2, 1, 3, ApiaryData.HIVE_CLICKED),
                new Hive(-110, 69, 70, 0, 0, 0, 0, ApiaryData.HIVE_NEST | ApiaryData.HIVE_FRONT_BLOCKED));
        var bees = List.of(
                new Bee(new Point(-119.25, 71.0, 62.75), 0, 10, ApiaryData.BEE_NECTAR),
                new Bee(new Point(-100.5, 72.5, 80.5), -1, 4, ApiaryData.BEE_STUNG));
        var columns = List.of(
                new Column(-121, 69, 63, ApiaryData.COLUMN_REACHABLE | 15),
                new Column(-120, 69, 63, ApiaryData.COLUMN_REACHABLE),
                new Column(-80, 70, 100, ApiaryData.COLUMN_UNKNOWN));
        var markers = List.of(
                new Marker(-118, 70, 66, MarkerKind.FLOWER, 0, 37),
                new Marker(-116, 70, 66, MarkerKind.WITHER_ROSE, 0, 0),
                new Marker(-112, 68, 70, MarkerKind.DEATH, ApiaryData.Harm.DROWNING.ordinal(), 3),
                new Marker(-90, 75, 60, MarkerKind.LOST, 0, 12));
        var trails = List.of(List.of(new BlockPoint(-121, 71, 63), new BlockPoint(-118, 72, 65), new BlockPoint(-90, 75, 60)));
        var stats = new Stats(8, 3, 3, 20, 2, 1, 1, 14, 160, 12, 0, 2, 35, 120);
        var findings = List.of(new Finding(false, "1 wither rose can be reached."),
                new Finding(true, "Bees forgot their hive 12 times."));
        return new View(Status.READY, ANCHOR, 32, 100, "Model: 8 runs of 3 days, 3 bees each", 9, 123_456, hives, bees,
                columns, markers, trails, stats, findings, 21_000, 300);
    }

    private static View with(View base, List<Hive> hives, List<Bee> bees, List<Marker> markers, Stats stats, int radius) {
        return new View(base.status(), base.anchor(), radius, base.progress(), base.note(), base.requestId(),
                base.sampledAt(), hives, bees, base.columns(), markers, base.trails(), stats, base.findings(),
                base.reachCells(), base.unknownCells());
    }

    private static void assertRejected(View view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ApiaryCodec.write(buf, view);
            assertThrows(DecoderException.class, () -> ApiaryCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    private static Snapshot snapshot(View apiary) {
        return new Snapshot(1, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null, null, null, apiary);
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
}
