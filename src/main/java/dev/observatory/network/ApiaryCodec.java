package dev.observatory.network;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Bee;
import dev.observatory.model.ApiaryData.Column;
import dev.observatory.model.ApiaryData.Hive;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Request;
import dev.observatory.model.ApiaryData.Stats;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;

/**
 * The bee check on the wire: a request in the query, a view in the snapshot. Every list has a
 * fixed bound and every enum a range check, so a hostile peer can only cost bounded work.
 */
final class ApiaryCodec {
    private ApiaryCodec() {}

    static void writeRequest(FriendlyByteBuf b, Request request) {
        b.writeVarInt(request.requestId());
        b.writeBoolean(request.clear());
        if (request.clear()) return;
        b.writeInt(request.x());
        b.writeInt(request.y());
        b.writeInt(request.z());
        b.writeBoolean(request.fillHives());
    }

    static Request readRequest(FriendlyByteBuf b) {
        int requestId = SnapshotCodec.readRequestId(b);
        if (b.readBoolean()) return Request.clearing(requestId);
        int x = b.readInt(), y = b.readInt(), z = b.readInt();
        return new Request(x, y, z, requestId, false, b.readBoolean());
    }

    static void write(FriendlyByteBuf b, View view) {
        b.writeByte(view.status().ordinal());
        b.writeVarInt(view.requestId());
        b.writeLong(view.sampledAt());
        SnapshotCodec.point(b, view.anchor());
        b.writeVarInt(view.radius());
        b.writeByte(view.progress());
        SnapshotCodec.text(b, view.note());
        list(b, view.hives(), InspectionLimits.MAX_APIARY_HIVES);
        for (Hive hive : view.hives()) {
            b.writeInt(hive.x());
            b.writeInt(hive.y());
            b.writeInt(hive.z());
            b.writeByte(hive.facing());
            b.writeByte(hive.inside());
            b.writeVarInt(hive.outside());
            b.writeByte(hive.honey());
            b.writeByte(hive.flags());
        }
        list(b, view.bees(), InspectionLimits.MAX_APIARY_BEES);
        for (Bee bee : view.bees()) {
            SnapshotCodec.point(b, bee.position());
            b.writeVarInt(bee.hive() + 1);
            b.writeByte(bee.health());
            b.writeByte(bee.flags());
        }
        CompactCodec.writeCells(b, view.anchor(), view.columns(), InspectionLimits.MAX_APIARY_COLUMNS,
                Column::x, Column::y, Column::z, Column::value);
        CompactCodec.writeCells(b, view.anchor(), view.markers(), InspectionLimits.MAX_APIARY_MARKERS,
                Marker::x, Marker::y, Marker::z, marker -> marker.kind().ordinal());
        for (Marker marker : view.markers()) {
            b.writeByte(marker.detail());
            b.writeVarInt(marker.count());
        }
        list(b, view.trails(), InspectionLimits.MAX_APIARY_TRAILS);
        for (List<BlockPoint> trail : view.trails()) {
            CompactCodec.writeCells(b, view.anchor(), trail, InspectionLimits.MAX_ROUTE_POINTS,
                    BlockPoint::x, BlockPoint::y, BlockPoint::z, null);
        }
        Stats stats = view.stats();
        for (int value : new int[] {stats.runs(), stats.days(), stats.bees(), stats.home(), stats.homeless(), stats.left(),
                stats.died(), stats.honey(), stats.pollinations(), stats.forgot(), stats.routeFailed(), stats.hiveFull(),
                stats.nightOutsidePermille(), stats.beyondForgetPermille()}) {
            if (value < 0) throw new EncoderException("Negative bee total");
            b.writeVarInt(value);
        }
        list(b, view.findings(), InspectionLimits.MAX_NOTES);
        for (ApiaryData.Finding finding : view.findings()) {
            b.writeBoolean(finding.modelled());
            SnapshotCodec.text(b, finding.text());
        }
        b.writeVarInt(view.reachCells());
        b.writeVarInt(view.unknownCells());
    }

    static View read(FriendlyByteBuf b) {
        Status status = enumValue(b.readUnsignedByte(), Status.values(), "bee check status");
        int requestId = SnapshotCodec.readRequestId(b);
        long sampledAt = b.readLong();
        Point anchor = SnapshotCodec.point(b);
        int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_APIARY_RADIUS) throw new DecoderException("Invalid bee check radius");
        int progress = b.readUnsignedByte();
        if (progress > 100) throw new DecoderException("Invalid bee check progress");
        String note = SnapshotCodec.text(b);
        int hiveCount = count(b, InspectionLimits.MAX_APIARY_HIVES);
        var hives = new ArrayList<Hive>(hiveCount);
        for (int index = 0; index < hiveCount; index++) {
            int x = b.readInt(), y = b.readInt(), z = b.readInt();
            int facing = b.readUnsignedByte(), inside = b.readUnsignedByte(), outside = b.readVarInt();
            int honey = b.readUnsignedByte(), flags = b.readUnsignedByte();
            if (facing > 3 || inside > 64 || outside < 0 || outside > InspectionLimits.MAX_APIARY_BEES || honey > 5
                    || (flags & ~ApiaryData.HIVE_FLAGS) != 0) {
                throw new DecoderException("Invalid hive");
            }
            hives.add(new Hive(x, y, z, facing, inside, outside, honey, flags));
        }
        int beeCount = count(b, InspectionLimits.MAX_APIARY_BEES);
        var bees = new ArrayList<Bee>(beeCount);
        for (int index = 0; index < beeCount; index++) {
            Point position = SnapshotCodec.point(b);
            int hive = b.readVarInt() - 1;
            int health = b.readUnsignedByte(), flags = b.readUnsignedByte();
            if (hive < -1 || hive >= hiveCount || (flags & ~ApiaryData.BEE_FLAGS) != 0) throw new DecoderException("Invalid bee");
            bees.add(new Bee(position, hive, health, flags));
        }
        var columns = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_APIARY_COLUMNS, true, (x, y, z, value) -> {
            if ((value & ~ApiaryData.COLUMN_FLAGS) != 0) throw new DecoderException("Invalid bee check column");
            return new Column(x, y, z, value);
        });
        var placed = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_APIARY_MARKERS, true,
                (x, y, z, value) -> new Marker(x, y, z, enumValue(value, MarkerKind.values(), "bee marker"), 0, 0));
        var markers = new ArrayList<Marker>(placed.size());
        for (Marker marker : placed) {
            int detail = b.readUnsignedByte();
            int count = b.readVarInt();
            int details = marker.kind() == MarkerKind.DEATH ? ApiaryData.Harm.values().length : 1;
            if (detail >= details || count < 0) throw new DecoderException("Invalid bee marker");
            markers.add(new Marker(marker.x(), marker.y(), marker.z(), marker.kind(), detail, count));
        }
        int trailCount = count(b, InspectionLimits.MAX_APIARY_TRAILS);
        var trails = new ArrayList<List<BlockPoint>>(trailCount);
        for (int index = 0; index < trailCount; index++) {
            trails.add(CompactCodec.readCells(b, anchor, InspectionLimits.MAX_ROUTE_POINTS, false,
                    (x, y, z, value) -> new BlockPoint(x, y, z)));
        }
        int[] totals = new int[14];
        for (int index = 0; index < totals.length; index++) {
            totals[index] = b.readVarInt();
            if (totals[index] < 0) throw new DecoderException("Invalid bee total");
        }
        if (totals[12] > 1000 || totals[13] > 1000) throw new DecoderException("Invalid bee share");
        var stats = new Stats(totals[0], totals[1], totals[2], totals[3], totals[4], totals[5], totals[6], totals[7],
                totals[8], totals[9], totals[10], totals[11], totals[12], totals[13]);
        int findingCount = count(b, InspectionLimits.MAX_NOTES);
        var findings = new ArrayList<ApiaryData.Finding>(findingCount);
        for (int index = 0; index < findingCount; index++) {
            boolean modelled = b.readBoolean();
            findings.add(new ApiaryData.Finding(modelled, SnapshotCodec.text(b)));
        }
        int reach = b.readVarInt(), unknown = b.readVarInt();
        if (reach < 0 || unknown < 0) throw new DecoderException("Invalid bee check counts");
        return new View(status, anchor, radius, progress, note, requestId, sampledAt, hives, bees, columns, markers, trails,
                stats, findings, reach, unknown);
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
