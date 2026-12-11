package dev.observatory.network;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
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
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;

/**
 * The village check on the wire: a request in the query, a view in the snapshot. Every list has
 * a fixed bound, every enum a range check and every index a bound, so a hostile peer can only
 * cost bounded work.
 */
final class VillageCodec {
    private static final int NO_PLACE = 0xFF;

    private VillageCodec() {}

    static void writeRequest(FriendlyByteBuf b, Request request) {
        b.writeVarInt(request.requestId());
        b.writeBoolean(request.clear());
        if (request.clear()) return;
        b.writeByte(request.scope().ordinal());
        if (request.scope() == Scope.VILLAGER) {
            if (request.villager() == null) throw new EncoderException("A villager check needs a villager");
            b.writeUUID(request.villager());
        } else {
            b.writeInt(request.x());
            b.writeInt(request.y());
            b.writeInt(request.z());
        }
    }

    static Request readRequest(FriendlyByteBuf b) {
        int requestId = SnapshotCodec.readRequestId(b);
        if (b.readBoolean()) return Request.clearing(requestId);
        Scope scope = enumValue(b.readUnsignedByte(), Scope.values(), "village check scope");
        if (scope == Scope.VILLAGER) return Request.villager(b.readUUID(), requestId);
        int x = b.readInt(), y = b.readInt(), z = b.readInt();
        return Request.bell(x, y, z, requestId);
    }

    static void write(FriendlyByteBuf b, View view) {
        b.writeByte(view.status().ordinal());
        b.writeByte(view.scope().ordinal());
        b.writeVarInt(view.requestId());
        b.writeLong(view.sampledAt());
        SnapshotCodec.point(b, view.anchor());
        b.writeVarInt(view.radius());
        b.writeByte(view.progress());
        SnapshotCodec.text(b, view.note());
        list(b, view.schedules(), InspectionLimits.MAX_VILLAGE_SCHEDULES);
        for (List<Span> schedule : view.schedules()) {
            list(b, schedule, InspectionLimits.MAX_VILLAGE_SPANS);
            for (Span span : schedule) {
                b.writeVarInt(span.tick());
                b.writeByte(span.activity().ordinal());
            }
        }
        // Places share a few type ids, so the ids go once in a table.
        var types = new LinkedHashMap<String, Integer>();
        for (Poi poi : view.pois()) types.putIfAbsent(poi.type(), types.size());
        list(b, List.copyOf(types.keySet()), InspectionLimits.MAX_VILLAGE_POI_TYPES);
        for (String type : types.keySet()) SnapshotCodec.text(b, type);
        CompactCodec.writeCells(b, view.anchor(), view.pois(), InspectionLimits.MAX_VILLAGE_POIS,
                Poi::x, Poi::y, Poi::z, poi -> poi.kind().ordinal());
        for (Poi poi : view.pois()) {
            b.writeByte(types.get(poi.type()));
            b.writeVarInt(poi.free());
            b.writeByte(poi.flags());
        }
        list(b, view.residents(), InspectionLimits.MAX_VILLAGE_RESIDENTS);
        for (Resident resident : view.residents()) {
            b.writeUUID(resident.id());
            SnapshotCodec.text(b, resident.name());
            SnapshotCodec.text(b, resident.profession());
            SnapshotCodec.point(b, resident.position());
            for (int place : new int[] {resident.home(), resident.job(), resident.meet()}) {
                if (place >= InspectionLimits.MAX_VILLAGE_POIS) throw new EncoderException("Village place out of range");
                b.writeVarInt(place + 1);
            }
            b.writeVarInt(resident.schedule() + 1);
            b.writeByte(resident.now().ordinal());
            b.writeByte(resident.flags());
        }
        list(b, view.routes(), InspectionLimits.MAX_VILLAGE_ROUTES);
        for (Route route : view.routes()) {
            b.writeByte(route.resident());
            b.writeByte(route.from() == null ? NO_PLACE : route.from().ordinal());
            b.writeByte(route.to().ordinal());
            b.writeByte(route.outcome().ordinal());
            b.writeVarInt(route.gap());
            b.writeVarInt(route.searches());
            CompactCodec.writeSteps(b, route.nodes(), InspectionLimits.MAX_VILLAGE_ROUTE_NODES);
        }
        CompactCodec.writeCells(b, view.anchor(), view.cells(), InspectionLimits.MAX_VILLAGE_CELLS,
                BlockPoint::x, BlockPoint::y, BlockPoint::z, null);
        CompactCodec.writeCells(b, view.anchor(), view.markers(), InspectionLimits.MAX_VILLAGE_MARKERS,
                Marker::x, Marker::y, Marker::z, marker -> marker.kind().ordinal());
        Stats stats = view.stats();
        for (int value : totals(stats)) {
            if (value < 0) throw new EncoderException("Negative village total");
            b.writeVarInt(value);
        }
        list(b, view.findings(), InspectionLimits.MAX_VILLAGE_FINDINGS);
        for (VillageData.Finding finding : view.findings()) {
            b.writeByte(finding.level().ordinal());
            SnapshotCodec.text(b, finding.text());
        }
        b.writeVarInt(view.walkCells());
        b.writeVarInt(view.unknownChunks());
    }

    static View read(FriendlyByteBuf b) {
        Status status = enumValue(b.readUnsignedByte(), Status.values(), "village check status");
        Scope scope = enumValue(b.readUnsignedByte(), Scope.values(), "village check scope");
        int requestId = SnapshotCodec.readRequestId(b);
        long sampledAt = b.readLong();
        Point anchor = SnapshotCodec.point(b);
        int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_VILLAGE_RADIUS) throw new DecoderException("Invalid village check radius");
        int progress = b.readUnsignedByte();
        if (progress > 100) throw new DecoderException("Invalid village check progress");
        String note = SnapshotCodec.text(b);
        int scheduleCount = count(b, InspectionLimits.MAX_VILLAGE_SCHEDULES);
        var schedules = new ArrayList<List<Span>>(scheduleCount);
        for (int index = 0; index < scheduleCount; index++) {
            int spanCount = count(b, InspectionLimits.MAX_VILLAGE_SPANS);
            var spans = new ArrayList<Span>(spanCount);
            int last = -1;
            for (int span = 0; span < spanCount; span++) {
                int tick = b.readVarInt();
                if (tick <= last || tick >= 24000) throw new DecoderException("Invalid villager schedule");
                last = tick;
                spans.add(new Span(tick, enumValue(b.readUnsignedByte(), Activity.values(), "villager activity")));
            }
            schedules.add(spans);
        }
        int typeCount = count(b, InspectionLimits.MAX_VILLAGE_POI_TYPES);
        var types = new ArrayList<String>(typeCount);
        for (int index = 0; index < typeCount; index++) types.add(SnapshotCodec.text(b));
        var placed = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_VILLAGE_POIS, true,
                (x, y, z, value) -> new Poi(x, y, z, enumValue(value, PoiKind.values(), "village place"), "", 0, 0));
        var pois = new ArrayList<Poi>(placed.size());
        for (Poi poi : placed) {
            int type = b.readUnsignedByte();
            if (type >= typeCount) throw new DecoderException("Invalid village place type");
            int free = b.readVarInt();
            int flags = b.readUnsignedByte();
            if (free < 0 || free > 1024 || (flags & ~VillageData.POI_FLAGS) != 0) throw new DecoderException("Invalid village place");
            pois.add(new Poi(poi.x(), poi.y(), poi.z(), poi.kind(), types.get(type), free, flags));
        }
        int residentCount = count(b, InspectionLimits.MAX_VILLAGE_RESIDENTS);
        var residents = new ArrayList<Resident>(residentCount);
        for (int index = 0; index < residentCount; index++) {
            var id = b.readUUID();
            String name = SnapshotCodec.text(b), profession = SnapshotCodec.text(b);
            Point position = SnapshotCodec.point(b);
            int[] places = new int[3];
            for (int place = 0; place < places.length; place++) {
                places[place] = b.readVarInt() - 1;
                if (places[place] < -1 || places[place] >= pois.size()) throw new DecoderException("Invalid villager place");
            }
            int schedule = b.readVarInt() - 1;
            Activity now = enumValue(b.readUnsignedByte(), Activity.values(), "villager activity");
            int flags = b.readUnsignedByte();
            if (schedule < -1 || schedule >= scheduleCount || (flags & ~VillageData.RESIDENT_FLAGS) != 0) {
                throw new DecoderException("Invalid villager");
            }
            residents.add(new Resident(id, name, profession, position, places[0], places[1], places[2], schedule, now, flags));
        }
        int routeCount = count(b, InspectionLimits.MAX_VILLAGE_ROUTES);
        var routes = new ArrayList<Route>(routeCount);
        for (int index = 0; index < routeCount; index++) {
            int resident = b.readUnsignedByte();
            int from = b.readUnsignedByte();
            Purpose to = enumValue(b.readUnsignedByte(), Purpose.values(), "route purpose");
            Outcome outcome = enumValue(b.readUnsignedByte(), Outcome.values(), "route outcome");
            int gap = b.readVarInt(), searches = b.readVarInt();
            if (resident >= residentCount || gap < 0 || searches < 0 || searches > 64) throw new DecoderException("Invalid route");
            var nodes = CompactCodec.readSteps(b, InspectionLimits.MAX_VILLAGE_ROUTE_NODES);
            routes.add(new Route(resident, from == NO_PLACE ? null : enumValue(from, Purpose.values(), "route purpose"), to,
                    outcome, gap, searches, nodes));
        }
        // Standing spots lie in the checked box, so they always take the short encoding.
        int anchorX = (int) Math.floor(anchor.x()), anchorY = (int) Math.floor(anchor.y()), anchorZ = (int) Math.floor(anchor.z());
        var cells = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_VILLAGE_CELLS, false, (x, y, z, value) -> {
            if (Math.abs((long) x - anchorX) > radius || Math.abs((long) z - anchorZ) > radius
                    || (long) y - anchorY < -InspectionLimits.VILLAGE_BELOW || (long) y - anchorY > InspectionLimits.VILLAGE_ABOVE) {
                throw new DecoderException("Walk area cell outside the checked box");
            }
            return new BlockPoint(x, y, z);
        });
        var markers = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_VILLAGE_MARKERS, true,
                (x, y, z, value) -> new Marker(x, y, z, enumValue(value, MarkerKind.values(), "village marker")));
        int[] totals = new int[totals(Stats.NONE).length];
        for (int index = 0; index < totals.length; index++) {
            totals[index] = b.readVarInt();
            if (totals[index] < 0) throw new DecoderException("Invalid village total");
        }
        var stats = new Stats(totals[0], totals[1], totals[2], totals[3], totals[4], totals[5], totals[6], totals[7],
                totals[8], totals[9], totals[10], totals[11], totals[12]);
        int findingCount = count(b, InspectionLimits.MAX_VILLAGE_FINDINGS);
        var findings = new ArrayList<VillageData.Finding>(findingCount);
        for (int index = 0; index < findingCount; index++) {
            VillageData.Level level = enumValue(b.readUnsignedByte(), VillageData.Level.values(), "finding level");
            findings.add(new VillageData.Finding(level, SnapshotCodec.text(b)));
        }
        int walkCells = b.readVarInt(), unknownChunks = b.readVarInt();
        if (walkCells < cells.size() || walkCells > InspectionLimits.MAX_VILLAGE_AREA || unknownChunks < 0) {
            throw new DecoderException("Invalid village check counts");
        }
        return new View(status, scope, anchor, radius, progress, note, requestId, sampledAt, schedules, residents, pois,
                routes, cells, markers, stats, findings, walkCells, unknownChunks);
    }

    private static int[] totals(Stats stats) {
        return new int[] {stats.villagers(), stats.babies(), stats.unsupported(), stats.beds(), stats.freeBeds(), stats.jobs(),
                stats.freeJobs(), stats.bells(), stats.reached(), stats.close(), stats.fellShort(), stats.tooFar(),
                stats.unknown()};
    }

    private static void list(FriendlyByteBuf b, List<?> values, int max) {
        if (values.size() > max) throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(values.size());
    }

    private static int count(FriendlyByteBuf b, int max) {
        int count = b.readVarInt();
        if (count < 0 || count > max) throw new DecoderException("Snapshot list exceeds protocol limit");
        return count;
    }

    private static <E extends Enum<E>> E enumValue(int ordinal, E[] values, String what) {
        if (ordinal < 0 || ordinal >= values.length) throw new DecoderException("Invalid " + what);
        return values[ordinal];
    }
}
