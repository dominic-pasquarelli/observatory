package dev.observatory.network;

import dev.observatory.model.InspectionData.Point;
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
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.network.FriendlyByteBuf;

/**
 * The wander check on the wire: a request in the query, a view in the snapshot. Lists are
 * bounded, enums and flags range-checked and every chance must be a finite fraction, so a
 * hostile peer can only cost bounded work.
 */
final class WanderCodec {
    private WanderCodec() {}

    static void writeRequest(FriendlyByteBuf b, Request request) {
        b.writeVarInt(request.requestId());
        b.writeBoolean(request.clear());
        if (request.clear()) return;
        if (request.mob() == null) throw new EncoderException("A wander check needs a mob");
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
        writeRule(b, view.area());
        writeRule(b, view.next());
        for (float chance : new float[] {view.nextScale(), view.nextNone(), view.nextUnreachable(),
                view.nextUnknown(), view.pullScale(), view.pullNone()}) {
            if (!fraction(chance)) throw new EncoderException("Wander chance out of range");
            b.writeFloat(chance);
        }
        SnapshotCodec.point(b, view.start());
        b.writeVarInt(view.radius());
        b.writeByte(view.progress());
        b.writeVarInt(view.starts());
        b.writeVarInt(view.allCells());
        if (view.cells().size() > InspectionLimits.MAX_WANDER_CELLS) throw new EncoderException("Too many wander cells");
        b.writeVarInt(view.cells().size());
        int baseX = (int) Math.floor(view.start().x()), baseY = (int) Math.floor(view.start().y());
        int baseZ = (int) Math.floor(view.start().z());
        for (Cell cell : view.cells()) {
            // Across, a cell lies within reach of the mob; up, a draw inside a cliff can climb far.
            int dx = cell.x() - baseX, dy = cell.y() - baseY, dz = cell.z() - baseZ;
            if (Math.abs(dx) > InspectionLimits.WANDER_CELL_REACH || Math.abs(dz) > InspectionLimits.WANDER_CELL_REACH
                    || dy < Short.MIN_VALUE || dy > Short.MAX_VALUE) throw new EncoderException("Wander cell out of reach");
            b.writeByte(dx);
            b.writeByte(dz);
            b.writeShort(dy);
            b.writeByte(cell.flags());
            b.writeShort(cell.next());
            b.writeShort(cell.pull());
            b.writeByte(cell.cost());
        }
        if (view.notes().size() > InspectionLimits.MAX_WANDER_NOTES) throw new EncoderException("Too many wander notes");
        b.writeVarInt(view.notes().size());
        for (String note : view.notes()) SnapshotCodec.text(b, note);
    }

    static View read(FriendlyByteBuf b) {
        Status status = enumValue(b.readUnsignedByte(), Status.values(), "wander check status");
        int requestId = SnapshotCodec.readRequestId(b);
        long sampledAt = b.readLong();
        UUID mob = b.readBoolean() ? b.readUUID() : null;
        String type = SnapshotCodec.text(b);
        Rule area = readRule(b);
        Rule next = readRule(b);
        var chances = new float[6];
        for (int i = 0; i < chances.length; i++) {
            chances[i] = b.readFloat();
            if (!fraction(chances[i])) throw new DecoderException("Invalid wander chance");
        }
        Point start = SnapshotCodec.point(b);
        int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_WANDER_RADIUS) throw new DecoderException("Invalid wander radius");
        int progress = b.readUnsignedByte();
        if (progress > 100) throw new DecoderException("Invalid wander progress");
        int starts = b.readVarInt();
        int allCells = b.readVarInt();
        if (starts < 0 || starts > InspectionLimits.MAX_WANDER_AREA || allCells < 0) throw new DecoderException("Invalid wander totals");
        int count = b.readVarInt();
        if (count < 0 || count > InspectionLimits.MAX_WANDER_CELLS) throw new DecoderException("Too many wander cells");
        int baseX = (int) Math.floor(start.x()), baseY = (int) Math.floor(start.y()), baseZ = (int) Math.floor(start.z());
        var cells = new ArrayList<Cell>(count);
        for (int i = 0; i < count; i++) {
            int dx = b.readByte(), dz = b.readByte(), dy = b.readShort(), flags = b.readUnsignedByte();
            if (Math.abs(dx) > InspectionLimits.WANDER_CELL_REACH || Math.abs(dz) > InspectionLimits.WANDER_CELL_REACH) {
                throw new DecoderException("Wander cell out of reach");
            }
            if ((flags & ~WanderData.CELL_FLAGS) != 0) throw new DecoderException("Invalid wander cell flags");
            cells.add(new Cell(baseX + dx, baseY + dy, baseZ + dz, b.readUnsignedShort(), b.readUnsignedShort(),
                    b.readUnsignedByte(), flags));
        }
        int noteCount = b.readVarInt();
        if (noteCount < 0 || noteCount > InspectionLimits.MAX_WANDER_NOTES) throw new DecoderException("Too many wander notes");
        var notes = new ArrayList<String>(noteCount);
        for (int i = 0; i < noteCount; i++) notes.add(SnapshotCodec.text(b));
        return new View(status, requestId, sampledAt, mob, type, area, next, start, radius, progress, chances[0], chances[1],
                chances[2], chances[3], chances[4], chances[5], starts, List.copyOf(cells), allCells, notes);
    }

    private static void writeRule(FriendlyByteBuf b, @Nullable Rule rule) {
        b.writeBoolean(rule != null);
        if (rule == null) return;
        if (rule.horizontal() < 0 || rule.horizontal() > InspectionLimits.MAX_WANDER_HORIZONTAL || rule.vertical() < 0
                || rule.vertical() > InspectionLimits.MAX_WANDER_VERTICAL) throw new EncoderException("Invalid wander box");
        if (!fraction(rule.share())) throw new EncoderException("Wander share out of range");
        b.writeByte(rule.source().ordinal());
        b.writeByte(rule.sampler().ordinal());
        b.writeByte(rule.horizontal());
        b.writeByte(rule.vertical());
        b.writeByte(rule.preference().ordinal());
        b.writeFloat(rule.share());
    }

    @Nullable
    private static Rule readRule(FriendlyByteBuf b) {
        if (!b.readBoolean()) return null;
        Source source = enumValue(b.readUnsignedByte(), Source.values(), "wander source");
        Sampler sampler = enumValue(b.readUnsignedByte(), Sampler.values(), "wander sampler");
        int horizontal = b.readUnsignedByte(), vertical = b.readUnsignedByte();
        if (horizontal > InspectionLimits.MAX_WANDER_HORIZONTAL || vertical > InspectionLimits.MAX_WANDER_VERTICAL) {
            throw new DecoderException("Invalid wander box");
        }
        Preference preference = enumValue(b.readUnsignedByte(), Preference.values(), "wander preference");
        float share = b.readFloat();
        if (!fraction(share)) throw new DecoderException("Invalid wander share");
        return new Rule(source, sampler, horizontal, vertical, preference, share);
    }

    private static boolean fraction(float value) { return value >= 0 && value <= 1; }

    private static <E extends Enum<E>> E enumValue(int ordinal, E[] values, String what) {
        if (ordinal < 0 || ordinal >= values.length) throw new DecoderException("Invalid " + what);
        return values[ordinal];
    }
}
