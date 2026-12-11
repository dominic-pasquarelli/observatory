package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Finding;
import dev.observatory.model.VillageData.Marker;
import dev.observatory.model.VillageData.MarkerKind;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Request;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Span;
import dev.observatory.model.VillageData.Stats;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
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

/** Protocol 13: the village check request and result, their bounds, and reuse of a finished result. */
class VillageCodecTest {
    private static final Point ANCHOR = new Point(200.5, 70.5, -40.5);

    @Test
    void observedAreaAndPlannedPartsSurviveTheWire() {
        View view = view();
        View decoded = roundTrip(snapshot(view)).village();
        assertEquals(view, decoded);
        assertNull(decoded.routes().get(0).from(), "A route from where the villager stands keeps no origin place");
        assertEquals(Purpose.WORK, decoded.routes().get(2).from());
        assertEquals(-1, decoded.residents().get(1).job());
    }

    @Test
    void messagesAndProgressRoundTrip() {
        var routing = new View(Status.ROUTING, Scope.VILLAGER, ANCHOR, 48, 75, "Planning routes: 3 of 6.", 7, 900, List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), Stats.NONE, List.of(), 0, 0);
        assertEquals(routing, roundTrip(snapshot(routing)).village());
        var unavailable = View.message(Status.UNKNOWN, Scope.VILLAGE, ANCHOR, "Choose a bell.").withRequest(3, 10);
        assertEquals(unavailable, roundTrip(snapshot(unavailable)).village());
        assertNull(roundTrip(snapshot(null)).village());
    }

    @Test
    void outOfRangeValuesAreRejected() {
        View base = view();
        var strayPlace = new Resident(new UUID(1, 1), "", "minecraft:farmer", new Point(200, 70, -40), base.pois().size(), -1,
                -1, 0, Activity.WORK, 0);
        assertRejected(withResidents(base, List.of(strayPlace)));
        var straySchedule = new Resident(new UUID(1, 1), "", "minecraft:farmer", new Point(200, 70, -40), -1, -1, -1,
                base.schedules().size(), Activity.WORK, 0);
        assertRejected(withResidents(base, List.of(straySchedule)));
        var badFlags = new Resident(new UUID(1, 1), "", "minecraft:farmer", new Point(200, 70, -40), -1, -1, -1, 0,
                Activity.WORK, VillageData.RESIDENT_FLAGS + 1);
        assertRejected(withResidents(base, List.of(badFlags)));
        var backwards = List.of(List.of(new Span(2000, Activity.WORK), new Span(10, Activity.IDLE)));
        assertRejected(new View(base.status(), base.scope(), base.anchor(), base.radius(), 100, "", 1, 1, backwards,
                List.of(), List.of(), List.of(), List.of(), List.of(), Stats.NONE, List.of(), 0, 0));
        var outside = List.of(new BlockPoint(200 + 49, 70, -40));
        assertRejected(new View(base.status(), base.scope(), base.anchor(), 48, 100, "", 1, 1, List.of(), List.of(),
                List.of(), List.of(), outside, List.of(), Stats.NONE, List.of(), 1, 0));
        var tooHigh = List.of(new BlockPoint(200, 70 + InspectionLimits.VILLAGE_ABOVE + 1, -40));
        assertRejected(new View(base.status(), base.scope(), base.anchor(), 48, 100, "", 1, 1, List.of(), List.of(),
                List.of(), List.of(), tooHigh, List.of(), Stats.NONE, List.of(), 1, 0));
        assertRejected(new View(base.status(), base.scope(), base.anchor(), InspectionLimits.MAX_VILLAGE_RADIUS + 1, 100, "",
                1, 1, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), Stats.NONE, List.of(), 0, 0));
        assertRejected(new View(base.status(), base.scope(), base.anchor(), 48, 100, "", 1, 1, List.of(), List.of(),
                List.of(), List.of(), List.of(new BlockPoint(200, 70, -40)), List.of(), Stats.NONE, List.of(), 0, 0));
    }

    @Test
    void aRouteStepTooLongToSendIsRefusedBeforeSending() {
        var jump = new Route(0, null, Purpose.HOME, Outcome.REACHED, 0, 1,
                List.of(new BlockPoint(0, 64, 0), new BlockPoint(200, 64, 0)));
        View base = view();
        var view = new View(base.status(), base.scope(), base.anchor(), base.radius(), 100, "", 1, 1, base.schedules(),
                base.residents(), base.pois(), List.of(jump), List.of(), List.of(), Stats.NONE, List.of(), 0, 0);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertThrows(EncoderException.class, () -> VillageCodec.write(buf, view));
        } finally {
            buf.release();
        }
    }

    @Test
    void oversizedListsAreRejectedBeforeAllocating() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeByte(Status.READY.ordinal());
            buf.writeByte(Scope.VILLAGE.ordinal());
            buf.writeVarInt(1);
            buf.writeLong(0);
            SnapshotCodec.point(buf, ANCHOR);
            buf.writeVarInt(8);
            buf.writeByte(100);
            SnapshotCodec.text(buf, "");
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> VillageCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void requestsRoundTripInTheQuery() {
        var bell = Request.bell(200, 70, -40, 5);
        assertEquals(bell, roundTrip(new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, bell)).village());
        var villager = Request.villager(new UUID(7, 8), 6);
        var query = new QueryPayload(true, 32, new UUID(7, 8), ScanMode.NONE, null, null, null, villager);
        assertEquals(query, roundTrip(query));
        var clear = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, Request.clearing(7));
        assertEquals(clear, roundTrip(clear));
        var none = new QueryPayload(true, 32, null, ScanMode.NONE, null, null, null, null);
        assertEquals(none, roundTrip(none));
    }

    @Test
    void aFinishedCheckIsReferencedNotResent() {
        var delta = new OverlayDelta();
        var assembler = new SnapshotAssembler();
        var first = transmit(snapshot(view()), delta, assembler);
        var second = transmit(snapshot(view()), delta, assembler);
        assertEquals(first.assembled(), second.assembled(), "A referenced village check must be restored exactly");
        assertTrue(second.bytes() < first.bytes() / 2,
                "An unchanged village check shouldn't be re-encoded: " + first.bytes() + " -> " + second.bytes());
        assertFalse(assembler.takeResync());
        var stranger = new SnapshotAssembler();
        assertNull(transmit(snapshot(view()), delta, stranger).assembled().village(),
                "A receiver that never held the check must not show a stale one");
        assertTrue(stranger.takeResync());
    }

    @Test
    void worstCaseVillageCheckFitsThePayloadBudget() {
        View view = worstCase();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            VillageCodec.write(buf, view);
            int bytes = buf.readableBytes();
            assertTrue(bytes < 512 * 1024, "The largest village check should stay under 512 KiB, was " + bytes);
            assertEquals(view, VillageCodec.read(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    /** The largest village check the limits allow: every list full, long text, the longest legal steps. */
    static View worstCase() {
        int radius = InspectionLimits.MAX_VILLAGE_RADIUS;
        var cells = new ArrayList<BlockPoint>(InspectionLimits.MAX_VILLAGE_CELLS);
        for (int index = 0; index < InspectionLimits.MAX_VILLAGE_CELLS; index++) {
            int x = index % (2 * radius + 1) - radius, z = (index / (2 * radius + 1)) % (2 * radius + 1) - radius;
            cells.add(new BlockPoint(x, 64 + index % 20, z));
        }
        var steps = new ArrayList<BlockPoint>();
        for (int index = 0; index < InspectionLimits.MAX_VILLAGE_ROUTE_NODES; index++) {
            steps.add(new BlockPoint(1_000_000 + index * 127, 64, -1_000_000 - index * 128));
        }
        var route = new Route(InspectionLimits.MAX_VILLAGE_RESIDENTS - 1, Purpose.MEET, Purpose.HOME, Outcome.SHORT,
                Integer.MAX_VALUE, VillageRoutesLimit.SEARCHES, steps);
        var resident = new Resident(new UUID(-1, -1), "n".repeat(256), "p".repeat(256), new Point(-1e9, 1e9, 3.25),
                InspectionLimits.MAX_VILLAGE_POIS - 1, InspectionLimits.MAX_VILLAGE_POIS - 1, InspectionLimits.MAX_VILLAGE_POIS - 1,
                InspectionLimits.MAX_VILLAGE_SCHEDULES - 1, Activity.OTHER, VillageData.RESIDENT_FLAGS);
        var spans = new ArrayList<Span>();
        for (int index = 0; index < InspectionLimits.MAX_VILLAGE_SPANS; index++) spans.add(new Span(23000 + index, Activity.OTHER));
        var poi = new Poi(1_000_000, 64, -1_000_000, PoiKind.JOB, "t".repeat(256), 1024, VillageData.POI_FLAGS);
        var stats = new Stats(Integer.MAX_VALUE, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        return new View(Status.READY, Scope.VILLAGE, new Point(0.5, 64.5, 0.5), radius, 100, "n".repeat(256),
                Integer.MAX_VALUE, Long.MAX_VALUE, Collections.nCopies(InspectionLimits.MAX_VILLAGE_SCHEDULES, spans),
                Collections.nCopies(InspectionLimits.MAX_VILLAGE_RESIDENTS, resident),
                Collections.nCopies(InspectionLimits.MAX_VILLAGE_POIS, poi),
                Collections.nCopies(InspectionLimits.MAX_VILLAGE_ROUTES, route), cells,
                Collections.nCopies(InspectionLimits.MAX_VILLAGE_MARKERS, new Marker(-1_000_000, 64, 1_000_000, MarkerKind.EXIT)),
                stats, Collections.nCopies(InspectionLimits.MAX_VILLAGE_FINDINGS, new Finding(VillageData.Level.WARNING, "f".repeat(256))),
                InspectionLimits.MAX_VILLAGE_AREA, Integer.MAX_VALUE);
    }

    /** Search counts are bounded on the wire; the most a route may claim. */
    private static final class VillageRoutesLimit {
        static final int SEARCHES = 64;
    }

    static View view() {
        var adult = List.of(new Span(10, Activity.IDLE), new Span(2000, Activity.WORK), new Span(9000, Activity.MEET),
                new Span(11000, Activity.IDLE), new Span(12000, Activity.REST));
        var pois = List.of(
                new Poi(200, 70, -40, PoiKind.BELL, "minecraft:meeting", 30, VillageData.POI_CLICKED | VillageData.POI_CLAIMED_HERE),
                new Poi(205, 70, -35, PoiKind.BED, "minecraft:home", 0, VillageData.POI_CLAIMED_HERE),
                new Poi(190, 70, -44, PoiKind.JOB, "minecraft:farmer", 0, VillageData.POI_CLAIMED_HERE),
                new Poi(230, 71, -60, PoiKind.BED, "minecraft:home", 1, VillageData.POI_UNREACHED));
        var residents = List.of(
                new Resident(new UUID(5, 6), "", "minecraft:farmer", new Point(201.3, 70, -38.7), 1, 2, 0, 0, Activity.WORK, 0),
                new Resident(new UUID(5, 7), "Bob", "minecraft:none", new Point(180.5, 69, -50.5), -1, -1, 0, 0, Activity.IDLE,
                        VillageData.RESIDENT_SLEEPING | VillageData.RESIDENT_SELECTED));
        var routes = List.of(
                new Route(0, null, Purpose.HOME, Outcome.REACHED, 1, 1,
                        List.of(new BlockPoint(201, 70, -39), new BlockPoint(202, 70, -38), new BlockPoint(205, 71, -35))),
                new Route(0, null, Purpose.WORK, Outcome.SHORT, 5, 2, List.of(new BlockPoint(201, 70, -39),
                        new BlockPoint(195, 70, -42))),
                new Route(0, Purpose.WORK, Purpose.MEET, Outcome.TOO_FAR, 120, 0, List.of(new BlockPoint(195, 70, -42))));
        var cells = List.of(new BlockPoint(200, 70, -39), new BlockPoint(201, 70, -39), new BlockPoint(240, 46, -80));
        var markers = List.of(new Marker(248, 70, -40, MarkerKind.EXIT), new Marker(195, 70, -42, MarkerKind.SHORT_END));
        var stats = new Stats(2, 0, 0, 2, 1, 1, 0, 1, 1, 0, 1, 1, 0);
        var findings = List.of(new Finding(VillageData.Level.WARNING, "1 villager can't walk to its workstation."));
        return new View(Status.READY, Scope.VILLAGE, ANCHOR, 48, 100, "Village check: 2 villagers, 3 planned routes.", 9,
                123_456, List.of(adult), residents, pois, routes, cells, markers, stats, findings, 6_000, 2);
    }

    private static View withResidents(View base, List<Resident> residents) {
        return new View(base.status(), base.scope(), base.anchor(), base.radius(), base.progress(), base.note(),
                base.requestId(), base.sampledAt(), base.schedules(), residents, base.pois(), List.of(), base.cells(),
                base.markers(), base.stats(), base.findings(), base.walkCells(), base.unknownChunks());
    }

    private static void assertRejected(View view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            VillageCodec.write(buf, view);
            assertThrows(DecoderException.class, () -> VillageCodec.read(buf));
        } finally {
            buf.release();
        }
    }

    private static Snapshot snapshot(View village) {
        return new Snapshot(1, 6000, "minecraft:overworld", "ok", "", List.of(), List.of(), null, null, null, null, village);
    }

    private record Sent(Snapshot assembled, int bytes) {}

    private static Sent transmit(Snapshot snapshot, OverlayDelta delta, SnapshotAssembler assembler) {
        var payload = new SnapshotPayload(snapshot, delta.next(snapshot), 32);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            SnapshotPayload.CODEC.encode(buf, payload);
            int bytes = buf.readableBytes();
            return new Sent(assembler.assemble(SnapshotPayload.CODEC.decode(buf)), bytes);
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
