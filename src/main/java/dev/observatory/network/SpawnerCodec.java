package dev.observatory.network;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.SpawnerData.Body;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Check;
import dev.observatory.model.SpawnerData.CountBasis;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.model.SpawnerData.Site;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;

/**
 * Wire form of a {@link Check}. Attempt blocks travel in raster order as four bytes each (kind, limit, fit and
 * rule); their positions follow from the spawner block and the cell radius, so a full 49 by 49 check at three
 * heights stays under 30 KiB. Every count, enum, share and odds value is range-checked on read.
 */
final class SpawnerCodec {
    private SpawnerCodec() {}

    static void write(FriendlyByteBuf b, Check check) {
        var block = check.block();
        b.writeInt(block.x());
        b.writeInt(block.y());
        b.writeInt(block.z());
        b.writeBoolean(check.clicked());
        b.writeByte(check.rules().ordinal());
        b.writeBoolean(check.extraData());
        b.writeVarInt(check.range());
        b.writeByte(check.countBasis().ordinal());
        b.writeBoolean(check.countBox() != null);
        if (check.countBox() != null) writeBounds(b, check.countBox());
        count(b, check.counted().size(), InspectionLimits.MAX_SPAWNER_BODIES);
        for (Body body : check.counted()) {
            b.writeFloat(body.minX());
            b.writeFloat(body.minY());
            b.writeFloat(body.minZ());
            b.writeFloat(body.maxX());
            b.writeFloat(body.maxY());
            b.writeFloat(body.maxZ());
        }
        int radius = check.cellRadius();
        if (radius < 0 || radius > InspectionLimits.MAX_WORLD_RADIUS) throw new EncoderException("Invalid spawner radius");
        b.writeVarInt(radius);
        b.writeVarInt(check.plannedCells());
        count(b, check.cells().size(), check.plannedCells());
        for (int index = 0; index < check.cells().size(); index++) {
            Cell cell = check.cells().get(index);
            if (!cell.equals(placed(cell, block, radius, index))) throw new EncoderException("Spawner cells out of order");
            b.writeByte(cell.kind().ordinal());
            b.writeByte(cell.limit().ordinal());
            b.writeByte(cell.fit());
            b.writeByte(cell.rule());
        }
        b.writeFloat(check.passOdds());
        b.writeFloat(check.fitOdds());
        b.writeFloat(check.unknownOdds());
        b.writeBoolean(check.lightSampled());
        count(b, check.sites().size(), InspectionLimits.MAX_SPAWNER_SITES);
        for (Site site : check.sites()) {
            b.writeInt(site.x());
            b.writeInt(site.y());
            b.writeInt(site.z());
            SnapshotCodec.text(b, site.entityId());
            b.writeVarInt(site.range());
            b.writeBoolean(site.active());
        }
        b.writeVarInt(check.sitesFound());
    }

    static Check read(FriendlyByteBuf b) {
        var block = new BlockPoint(b.readInt(), b.readInt(), b.readInt());
        boolean clicked = b.readBoolean();
        Rules rules = Rules.values()[ordinal(b, Rules.values().length, "rules")];
        boolean extraData = b.readBoolean();
        int range = b.readVarInt();
        if (range < -1) throw new DecoderException("Invalid spawner player range");
        CountBasis basis = CountBasis.values()[ordinal(b, CountBasis.values().length, "count basis")];
        BlockBounds countBox = b.readBoolean() ? readBounds(b) : null;
        int bodies = readCount(b, InspectionLimits.MAX_SPAWNER_BODIES);
        var counted = new ArrayList<Body>(bodies);
        for (int i = 0; i < bodies; i++) {
            var body = new Body(finite(b), finite(b), finite(b), finite(b), finite(b), finite(b));
            if (body.minX() > body.maxX() || body.minY() > body.maxY() || body.minZ() > body.maxZ()) {
                throw new DecoderException("Invalid counted mob box");
            }
            counted.add(body);
        }
        int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_WORLD_RADIUS) throw new DecoderException("Invalid spawner radius");
        int planned = b.readVarInt();
        if (planned != 0 && planned != Check.planned(radius)) throw new DecoderException("Invalid spawner cell plan");
        int size = readCount(b, planned);
        var cells = new ArrayList<Cell>(size);
        Kind[] kinds = Kind.values();
        for (int index = 0; index < size; index++) {
            Kind kind = kinds[ordinal(b, kinds.length, "cell")];
            Kind limit = kinds[ordinal(b, kinds.length, "cell limit")];
            cells.add(placed(new Cell(0, 0, 0, kind, limit, b.readUnsignedByte(), b.readUnsignedByte()), block, radius, index));
        }
        float pass = odds(b), fit = odds(b), unknown = odds(b);
        boolean lightSampled = b.readBoolean();
        int siteCount = readCount(b, InspectionLimits.MAX_SPAWNER_SITES);
        var sites = new ArrayList<Site>(siteCount);
        for (int i = 0; i < siteCount; i++) {
            int x = b.readInt(), y = b.readInt(), z = b.readInt();
            String id = SnapshotCodec.text(b);
            int siteRange = b.readVarInt();
            if (siteRange < -1) throw new DecoderException("Invalid spawner site range");
            sites.add(new Site(x, y, z, id, siteRange, b.readBoolean()));
        }
        int found = b.readVarInt();
        if (found < siteCount) throw new DecoderException("Invalid spawner site total");
        return new Check(block, clicked, rules, extraData, range, basis, countBox, counted, radius, cells, planned,
                pass, fit, unknown, lightSampled, sites, found);
    }

    /** The cell at {@code index} of the raster: feet height first, then rows by Z, then columns by X. */
    static Cell placed(Cell cell, BlockPoint block, int radius, int index) {
        int width = 2 * radius + 1;
        int plane = width * width;
        int y = block.y() - 1 + index / plane;
        int z = block.z() - radius + index % plane / width;
        int x = block.x() - radius + index % width;
        return new Cell(x, y, z, cell.kind(), cell.limit(), cell.fit(), cell.rule());
    }

    private static void writeBounds(FriendlyByteBuf b, BlockBounds bounds) {
        b.writeInt(bounds.minX());
        b.writeInt(bounds.minY());
        b.writeInt(bounds.minZ());
        b.writeInt(bounds.maxX());
        b.writeInt(bounds.maxY());
        b.writeInt(bounds.maxZ());
    }

    private static BlockBounds readBounds(FriendlyByteBuf b) {
        var bounds = new BlockBounds(b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt());
        if (bounds.minX() > bounds.maxX() || bounds.minY() > bounds.maxY() || bounds.minZ() > bounds.maxZ()) {
            throw new DecoderException("Invalid spawner count box");
        }
        return bounds;
    }

    private static void count(FriendlyByteBuf b, int size, int max) {
        if (size > max) throw new EncoderException("Spawner list exceeds protocol limit");
        b.writeVarInt(size);
    }

    private static int readCount(FriendlyByteBuf b, int max) {
        int size = b.readVarInt();
        if (size < 0 || size > max) throw new DecoderException("Spawner list exceeds protocol limit");
        return size;
    }

    private static int ordinal(FriendlyByteBuf b, int values, String what) {
        int ordinal = b.readUnsignedByte();
        if (ordinal >= values) throw new DecoderException("Invalid spawner " + what);
        return ordinal;
    }

    private static float finite(FriendlyByteBuf b) {
        float value = b.readFloat();
        if (!Float.isFinite(value)) throw new DecoderException("Invalid spawner coordinate");
        return value;
    }

    /** -1 for unknown, else a share in 0..1. */
    private static float odds(FriendlyByteBuf b) {
        float value = b.readFloat();
        if (value != -1 && !(value >= 0 && value <= 1)) throw new DecoderException("Invalid spawner odds");
        return value;
    }
}
