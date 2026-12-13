package dev.observatory.network;

import dev.observatory.model.InspectionData.EndermanBlock;
import dev.observatory.model.InspectionData.EndermanView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Cell;
import dev.observatory.model.TeleportData.Kind;
import dev.observatory.model.TeleportData.Layer;
import dev.observatory.model.TeleportData.Request;
import dev.observatory.model.TeleportData.Status;
import dev.observatory.model.TeleportData.View;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.network.FriendlyByteBuf;

/**
 * The enderman teleport check and an enderman's details on the wire. Lists are bounded, enums and flags
 * range-checked, and every share must be a finite fraction, so a hostile peer can only cost bounded work.
 */
final class TeleportCodec {
    private TeleportCodec() {}

    static void writeRequest(FriendlyByteBuf b, Request request) {
        b.writeVarInt(request.requestId());
        b.writeBoolean(request.clear());
        if (request.clear()) return;
        if (request.mob() == null) throw new EncoderException("A teleport check needs a mob");
        b.writeUUID(request.mob());
    }

    static Request readRequest(FriendlyByteBuf b) {
        int requestId = SnapshotCodec.readRequestId(b);
        return b.readBoolean() ? Request.clearing(requestId) : Request.of(b.readUUID(), requestId);
    }

    static void write(FriendlyByteBuf b, View view) {
        b.writeByte(view.status().ordinal());
        b.writeVarInt(view.requestId());
        b.writeLong(view.sampledAt());
        b.writeBoolean(view.mob() != null);
        if (view.mob() != null) b.writeUUID(view.mob());
        SnapshotCodec.text(b, view.type());
        SnapshotCodec.point(b, view.start());
        if (view.progress() < 0 || view.progress() > 100) throw new EncoderException("Teleport progress out of range");
        b.writeByte(view.progress());
        writeLayer(b, view.start(), view.random(), Kind.RANDOM);
        writeLayer(b, view.start(), view.chase(), Kind.CHASE);
        if (view.notes().size() > InspectionLimits.MAX_TELEPORT_NOTES) throw new EncoderException("Too many teleport notes");
        b.writeVarInt(view.notes().size());
        for (String note : view.notes()) SnapshotCodec.text(b, note);
    }

    static View read(FriendlyByteBuf b) {
        Status status = enumValue(b.readUnsignedByte(), Status.values(), "teleport check status");
        int requestId = SnapshotCodec.readRequestId(b);
        long sampledAt = b.readLong();
        UUID mob = b.readBoolean() ? b.readUUID() : null;
        String type = SnapshotCodec.text(b);
        Point start = SnapshotCodec.point(b);
        int progress = b.readUnsignedByte();
        if (progress > 100) throw new DecoderException("Invalid teleport progress");
        Layer random = readLayer(b, start, Kind.RANDOM);
        Layer chase = readLayer(b, start, Kind.CHASE);
        int noteCount = b.readVarInt();
        if (noteCount < 0 || noteCount > InspectionLimits.MAX_TELEPORT_NOTES) throw new DecoderException("Too many teleport notes");
        var notes = new ArrayList<String>(noteCount);
        for (int i = 0; i < noteCount; i++) notes.add(SnapshotCodec.text(b));
        return new View(status, requestId, sampledAt, mob, type, start, progress, random, chase, notes);
    }

    private static int cap(Kind kind) {
        return kind == Kind.RANDOM ? InspectionLimits.MAX_TELEPORT_CELLS : InspectionLimits.MAX_CHASE_CELLS;
    }

    private static void writeLayer(FriendlyByteBuf b, Point start, @Nullable Layer layer, Kind kind) {
        b.writeBoolean(layer != null);
        if (layer == null) return;
        if (layer.kind() != kind) throw new EncoderException("Teleport layer in the wrong place");
        SnapshotCodec.point(b, layer.centre());
        if (!(layer.half() > 0 && layer.half() <= 32) || layer.offsets() < 1 || layer.offsets() > 64
                || Math.abs(layer.firstOffset()) > 64) throw new EncoderException("Invalid teleport draw");
        b.writeFloat(layer.half());
        b.writeByte(layer.firstOffset());
        b.writeByte(layer.offsets());
        b.writeBoolean(layer.target() != null);
        if (layer.target() != null) SnapshotCodec.text(b, layer.target());
        b.writeBoolean(layer.hypothetical());
        for (float share : new float[] {layer.landed(), layer.noFloor(), layer.waterFloor(), layer.blocked(), layer.liquid(),
                layer.unknown(), layer.landedScale(), layer.failedScale()}) {
            if (!fraction(share)) throw new EncoderException("Teleport share out of range");
            b.writeFloat(share);
        }
        b.writeVarInt(layer.allCells());
        if (layer.cells().size() > cap(kind)) throw new EncoderException("Too many teleport cells");
        b.writeVarInt(layer.cells().size());
        int baseX = (int) Math.floor(start.x()), baseY = (int) Math.floor(start.y()), baseZ = (int) Math.floor(start.z());
        for (Cell cell : layer.cells()) {
            int dx = cell.x() - baseX, dy = cell.y() - baseY, dz = cell.z() - baseZ;
            if (Math.abs(dx) > InspectionLimits.TELEPORT_CELL_REACH || Math.abs(dz) > InspectionLimits.TELEPORT_CELL_REACH
                    || dy < Short.MIN_VALUE || dy > Short.MAX_VALUE) throw new EncoderException("Teleport cell out of reach");
            if ((cell.flags() & ~TeleportData.CELL_FLAGS) != 0) throw new EncoderException("Invalid teleport cell flags");
            b.writeByte(dx);
            b.writeByte(dz);
            b.writeShort(dy);
            b.writeByte(cell.flags());
            b.writeShort(cell.landed());
            b.writeShort(cell.failed());
        }
    }

    @Nullable
    private static Layer readLayer(FriendlyByteBuf b, Point start, Kind kind) {
        if (!b.readBoolean()) return null;
        Point centre = SnapshotCodec.point(b);
        float half = b.readFloat();
        int first = b.readByte(), offsets = b.readUnsignedByte();
        if (!(half > 0 && half <= 32) || offsets < 1 || offsets > 64 || Math.abs(first) > 64) {
            throw new DecoderException("Invalid teleport draw");
        }
        String target = b.readBoolean() ? SnapshotCodec.text(b) : null;
        boolean hypothetical = b.readBoolean();
        var shares = new float[8];
        for (int i = 0; i < shares.length; i++) {
            shares[i] = b.readFloat();
            if (!fraction(shares[i])) throw new DecoderException("Invalid teleport share");
        }
        int all = b.readVarInt();
        int count = b.readVarInt();
        if (all < 0 || count < 0 || count > cap(kind) || count > all) throw new DecoderException("Too many teleport cells");
        int baseX = (int) Math.floor(start.x()), baseY = (int) Math.floor(start.y()), baseZ = (int) Math.floor(start.z());
        var cells = new ArrayList<Cell>(count);
        for (int i = 0; i < count; i++) {
            int dx = b.readByte(), dz = b.readByte(), dy = b.readShort(), flags = b.readUnsignedByte();
            if (Math.abs(dx) > InspectionLimits.TELEPORT_CELL_REACH || Math.abs(dz) > InspectionLimits.TELEPORT_CELL_REACH) {
                throw new DecoderException("Teleport cell out of reach");
            }
            if ((flags & ~TeleportData.CELL_FLAGS) != 0) throw new DecoderException("Invalid teleport cell flags");
            cells.add(new Cell(baseX + dx, baseY + dy, baseZ + dz, b.readUnsignedShort(), b.readUnsignedShort(), flags));
        }
        return new Layer(kind, centre, half, first, offsets, target, hypothetical, shares[0], shares[1], shares[2], shares[3],
                shares[4], shares[5], shares[6], shares[7], cells, all);
    }

    static void writeEnderman(FriendlyByteBuf b, @Nullable EndermanView view) {
        b.writeBoolean(view != null);
        if (view == null) return;
        b.writeBoolean(view.carried() != null);
        if (view.carried() != null) SnapshotCodec.text(b, view.carried());
        b.writeBoolean(view.creepy());
        b.writeBoolean(view.staredAt());
        b.writeBoolean(view.day());
        b.writeVarInt(Math.max(0, view.daylightWaitTicks()));
        for (float share : new float[] {view.light(), view.daylightChance(), view.pickupChance()}) {
            if (!fraction(share)) throw new EncoderException("Enderman share out of range");
            b.writeFloat(share);
        }
        b.writeBoolean(view.sky());
        b.writeBoolean(view.wet());
        b.writeFloat(view.viewerDistance());
        b.writeBoolean(view.viewerLooking());
        b.writeBoolean(view.viewerMasked());
        b.writeBoolean(view.viewerSight());
        b.writeFloat(view.stareCone());
        b.writeBoolean(view.chaseTarget() != null);
        if (view.chaseTarget() != null) SnapshotCodec.text(b, view.chaseTarget());
        b.writeFloat(view.chaseDistance());
        b.writeBoolean(view.chasePlayer());
        b.writeBoolean(view.griefing());
        writeBlocks(b, view.holdable());
        writeBlocks(b, view.placeSpots());
    }

    @Nullable
    static EndermanView readEnderman(FriendlyByteBuf b) {
        if (!b.readBoolean()) return null;
        String carried = b.readBoolean() ? SnapshotCodec.text(b) : null;
        boolean creepy = b.readBoolean(), staredAt = b.readBoolean(), day = b.readBoolean();
        int wait = b.readVarInt();
        if (wait < 0) throw new DecoderException("Invalid daylight wait");
        float light = b.readFloat(), daylight = b.readFloat(), pickup = b.readFloat();
        if (!fraction(light) || !fraction(daylight) || !fraction(pickup)) throw new DecoderException("Invalid enderman share");
        boolean sky = b.readBoolean(), wet = b.readBoolean();
        float distance = b.readFloat();
        boolean looking = b.readBoolean(), masked = b.readBoolean(), sight = b.readBoolean();
        float cone = b.readFloat();
        String chase = b.readBoolean() ? SnapshotCodec.text(b) : null;
        float chaseDistance = b.readFloat();
        if (!Float.isFinite(distance) || !Float.isFinite(cone) || cone < 0 || cone > 180 || !Float.isFinite(chaseDistance)) {
            throw new DecoderException("Invalid enderman distances");
        }
        boolean chasePlayer = b.readBoolean(), griefing = b.readBoolean();
        return new EndermanView(carried, creepy, staredAt, day, wait, light, sky, daylight, wet, distance, looking, masked,
                sight, cone, chase, chaseDistance, chasePlayer, griefing, pickup, readBlocks(b), readBlocks(b));
    }

    private static void writeBlocks(FriendlyByteBuf b, List<EndermanBlock> blocks) {
        if (blocks.size() > InspectionLimits.MAX_ENDERMAN_BLOCKS) throw new EncoderException("Too many enderman blocks");
        b.writeVarInt(blocks.size());
        for (EndermanBlock block : blocks) {
            if (!fraction(block.chance())) throw new EncoderException("Enderman share out of range");
            b.writeInt(block.x());
            b.writeInt(block.y());
            b.writeInt(block.z());
            SnapshotCodec.text(b, block.block());
            b.writeFloat(block.chance());
        }
    }

    private static List<EndermanBlock> readBlocks(FriendlyByteBuf b) {
        int count = b.readVarInt();
        if (count < 0 || count > InspectionLimits.MAX_ENDERMAN_BLOCKS) throw new DecoderException("Too many enderman blocks");
        var blocks = new ArrayList<EndermanBlock>(count);
        for (int i = 0; i < count; i++) {
            int x = b.readInt(), y = b.readInt(), z = b.readInt();
            String block = SnapshotCodec.text(b);
            float chance = b.readFloat();
            if (!fraction(chance)) throw new DecoderException("Invalid enderman share");
            blocks.add(new EndermanBlock(x, y, z, block, chance));
        }
        return List.copyOf(blocks);
    }

    private static boolean fraction(float value) { return value >= 0 && value <= 1; }

    private static <E extends Enum<E>> E enumValue(int ordinal, E[] values, String what) {
        if (ordinal < 0 || ordinal >= values.length) throw new DecoderException("Invalid " + what);
        return values[ordinal];
    }
}
