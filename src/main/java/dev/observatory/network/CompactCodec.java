package dev.observatory.network;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Compact, lossless encodings for the large repeated parts of a snapshot.
 *
 * <p>Each format writes a mode byte and falls back to plain coordinates when its compact
 * form can't represent the data exactly, so unusual input costs size, never accuracy.
 */
final class CompactCodec {
    private static final int RELATIVE = 0;
    private static final int ABSOLUTE = 1;
    private static final int EXPLICIT = 0;
    private static final int RASTER = 1;
    private static final int FIXED_POINT = 0;
    private static final int DOUBLES = 1;
    /** Path nodes sit on block centres and edges; 1/16 block represents them exactly. */
    private static final double PATH_SCALE = 16.0;
    private static final int MAX_RASTER_STEP = 16;

    private CompactCodec() {}

    @FunctionalInterface
    interface CellFactory<T> {
        T create(int x, int y, int z, int value);
    }

    @FunctionalInterface
    interface WorldTileCheck {
        boolean valid(int x, int y, int z, int value);
    }

    /**
     * Cells near a known base, such as terrain tiles around their scan origin, as signed
     * byte offsets: 3 bytes instead of 12. A value byte follows each cell when present.
     */
    static <T> void writeCells(FriendlyByteBuf b, Point base, List<T> cells, int max,
            ToIntFunction<T> x, ToIntFunction<T> y, ToIntFunction<T> z, ToIntFunction<T> value) {
        if (cells.size() > max) throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(cells.size());
        if (cells.isEmpty()) return;
        int baseX = floor(base.x()), baseY = floor(base.y()), baseZ = floor(base.z());
        boolean relative = true;
        for (T cell : cells) {
            if (!fitsByte((long) x.applyAsInt(cell) - baseX) || !fitsByte((long) y.applyAsInt(cell) - baseY)
                    || !fitsByte((long) z.applyAsInt(cell) - baseZ)) {
                relative = false;
                break;
            }
        }
        b.writeByte(relative ? RELATIVE : ABSOLUTE);
        for (T cell : cells) {
            if (relative) {
                b.writeByte(x.applyAsInt(cell) - baseX);
                b.writeByte(y.applyAsInt(cell) - baseY);
                b.writeByte(z.applyAsInt(cell) - baseZ);
            } else {
                b.writeInt(x.applyAsInt(cell));
                b.writeInt(y.applyAsInt(cell));
                b.writeInt(z.applyAsInt(cell));
            }
            if (value != null) b.writeByte(value.applyAsInt(cell));
        }
    }

    static <T> List<T> readCells(FriendlyByteBuf b, Point base, int max, boolean withValue, CellFactory<T> factory) {
        int count = count(b, max);
        if (count == 0) return List.of();
        int mode = b.readUnsignedByte();
        if (mode != RELATIVE && mode != ABSOLUTE) throw new DecoderException("Invalid cell encoding");
        int baseX = floor(base.x()), baseY = floor(base.y()), baseZ = floor(base.z());
        var cells = new ArrayList<T>(count);
        for (int index = 0; index < count; index++) {
            int x, y, z;
            if (mode == RELATIVE) {
                x = baseX + b.readByte();
                y = baseY + b.readByte();
                z = baseZ + b.readByte();
            } else {
                x = b.readInt();
                y = b.readInt();
                z = b.readInt();
            }
            cells.add(factory.create(x, y, z, withValue ? b.readUnsignedByte() : 0));
        }
        return List.copyOf(cells);
    }

    /**
     * World layer tiles. Scanners emit a row-major grid at one height, so the coordinates
     * are implied by the first tile, the spacing and the row width: one byte per tile.
     */
    static <T> void writeRaster(FriendlyByteBuf b, List<T> tiles, int max,
            ToIntFunction<T> x, ToIntFunction<T> y, ToIntFunction<T> z, ToIntFunction<T> value) {
        if (tiles.size() > max) throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(tiles.size());
        if (tiles.isEmpty()) return;
        T first = tiles.getFirst();
        int x0 = x.applyAsInt(first), y0 = y.applyAsInt(first), z0 = z.applyAsInt(first);
        int width = 1;
        while (width < tiles.size() && z.applyAsInt(tiles.get(width)) == z0) width++;
        int step = width > 1 ? x.applyAsInt(tiles.get(1)) - x0 : rowStep(tiles, z, z0);
        boolean raster = step >= 1 && step <= MAX_RASTER_STEP;
        for (int index = 0; raster && index < tiles.size(); index++) {
            T tile = tiles.get(index);
            raster = y.applyAsInt(tile) == y0
                    && x.applyAsInt(tile) == x0 + (long) (index % width) * step
                    && z.applyAsInt(tile) == z0 + (long) (index / width) * step;
        }
        b.writeByte(raster ? RASTER : EXPLICIT);
        if (raster) {
            b.writeInt(x0);
            b.writeInt(y0);
            b.writeInt(z0);
            b.writeVarInt(step);
            b.writeVarInt(width);
            for (T tile : tiles) b.writeByte(value.applyAsInt(tile));
        } else {
            for (T tile : tiles) {
                b.writeInt(x.applyAsInt(tile));
                b.writeInt(y.applyAsInt(tile));
                b.writeInt(z.applyAsInt(tile));
                b.writeByte(value.applyAsInt(tile));
            }
        }
    }

    static <T> List<T> readRaster(FriendlyByteBuf b, int max, WorldTileCheck check, CellFactory<T> factory) {
        int count = count(b, max);
        if (count == 0) return List.of();
        int mode = b.readUnsignedByte();
        var tiles = new ArrayList<T>(count);
        if (mode == RASTER) {
            int x0 = b.readInt(), y0 = b.readInt(), z0 = b.readInt();
            int step = b.readVarInt(), width = b.readVarInt();
            if (step < 1 || step > MAX_RASTER_STEP || width < 1 || width > count) {
                throw new DecoderException("Invalid world raster");
            }
            long rows = (count + width - 1) / width;
            long lastX = x0 + (long) (width - 1) * step, lastZ = z0 + (rows - 1) * step;
            if (lastX > Integer.MAX_VALUE || lastZ > Integer.MAX_VALUE) throw new DecoderException("Invalid world raster");
            for (int index = 0; index < count; index++) {
                int x = x0 + (index % width) * step, z = z0 + (index / width) * step;
                tiles.add(checked(check, factory, x, y0, z, b.readUnsignedByte()));
            }
        } else if (mode == EXPLICIT) {
            for (int index = 0; index < count; index++) {
                int x = b.readInt(), y = b.readInt(), z = b.readInt();
                tiles.add(checked(check, factory, x, y, z, b.readUnsignedByte()));
            }
        } else {
            throw new DecoderException("Invalid world tile encoding");
        }
        return List.copyOf(tiles);
    }

    /** Path nodes as zigzag varint deltas in 1/16 blocks, usually 3 bytes instead of 24. */
    static void writePath(FriendlyByteBuf b, List<Point> path, int max) {
        if (path.size() > max) throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(path.size());
        if (path.isEmpty()) return;
        boolean fixed = true;
        for (Point point : path) {
            if (!exact(point.x()) || !exact(point.y()) || !exact(point.z())) {
                fixed = false;
                break;
            }
        }
        b.writeByte(fixed ? FIXED_POINT : DOUBLES);
        long px = 0, py = 0, pz = 0;
        for (Point point : path) {
            if (fixed) {
                long x = Math.round(point.x() * PATH_SCALE), y = Math.round(point.y() * PATH_SCALE),
                        z = Math.round(point.z() * PATH_SCALE);
                b.writeVarLong(zigzag(x - px));
                b.writeVarLong(zigzag(y - py));
                b.writeVarLong(zigzag(z - pz));
                px = x;
                py = y;
                pz = z;
            } else {
                b.writeDouble(point.x());
                b.writeDouble(point.y());
                b.writeDouble(point.z());
            }
        }
    }

    static List<Point> readPath(FriendlyByteBuf b, int max) {
        int count = count(b, max);
        if (count == 0) return List.of();
        int mode = b.readUnsignedByte();
        if (mode != FIXED_POINT && mode != DOUBLES) throw new DecoderException("Invalid path encoding");
        var path = new ArrayList<Point>(count);
        long px = 0, py = 0, pz = 0;
        for (int index = 0; index < count; index++) {
            double x, y, z;
            if (mode == FIXED_POINT) {
                px += unzigzag(b.readVarLong());
                py += unzigzag(b.readVarLong());
                pz += unzigzag(b.readVarLong());
                x = px / PATH_SCALE;
                y = py / PATH_SCALE;
                z = pz / PATH_SCALE;
            } else {
                x = b.readDouble();
                y = b.readDouble();
                z = b.readDouble();
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new DecoderException("Nonfinite position");
            }
            path.add(new Point(x, y, z));
        }
        return List.copyOf(path);
    }

    /**
     * A walked route of block positions: the first in full, then each step as three signed
     * bytes. Walking moves a block or a short fall at a time, so a step never needs more; one
     * that does can't be sent.
     */
    static void writeSteps(FriendlyByteBuf b, List<BlockPoint> route, int max) {
        if (route.size() > max) throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(route.size());
        if (route.isEmpty()) return;
        BlockPoint previous = route.getFirst();
        b.writeInt(previous.x());
        b.writeInt(previous.y());
        b.writeInt(previous.z());
        for (int index = 1; index < route.size(); index++) {
            BlockPoint next = route.get(index);
            long dx = (long) next.x() - previous.x(), dy = (long) next.y() - previous.y(), dz = (long) next.z() - previous.z();
            if (!fitsByte(dx) || !fitsByte(dy) || !fitsByte(dz)) throw new EncoderException("Route step too long to send");
            b.writeByte((int) dx);
            b.writeByte((int) dy);
            b.writeByte((int) dz);
            previous = next;
        }
    }

    static List<BlockPoint> readSteps(FriendlyByteBuf b, int max) {
        int count = count(b, max);
        if (count == 0) return List.of();
        var route = new ArrayList<BlockPoint>(count);
        long x = b.readInt(), y = b.readInt(), z = b.readInt();
        route.add(new BlockPoint((int) x, (int) y, (int) z));
        for (int index = 1; index < count; index++) {
            x += b.readByte();
            y += b.readByte();
            z += b.readByte();
            if (x != (int) x || y != (int) y || z != (int) z) throw new DecoderException("Route leaves the world");
            route.add(new BlockPoint((int) x, (int) y, (int) z));
        }
        return List.copyOf(route);
    }

    private static <T> int rowStep(List<T> tiles, ToIntFunction<T> z, int z0) {
        // A single-column raster: take the spacing from the second row.
        return tiles.size() > 1 ? z.applyAsInt(tiles.get(1)) - z0 : 1;
    }

    private static <T> T checked(WorldTileCheck check, CellFactory<T> factory, int x, int y, int z, int value) {
        if (!check.valid(x, y, z, value)) throw new DecoderException("Invalid world overlay tile");
        return factory.create(x, y, z, value);
    }

    private static int count(FriendlyByteBuf b, int max) {
        int count = b.readVarInt();
        if (count < 0 || count > max) throw new DecoderException("Snapshot list exceeds protocol limit");
        return count;
    }

    private static boolean exact(double value) {
        double scaled = value * PATH_SCALE;
        return Double.isFinite(scaled) && Math.abs(scaled) < (double) (1L << 52) && scaled == Math.rint(scaled);
    }

    private static boolean fitsByte(long value) { return value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE; }
    private static int floor(double value) { return (int) Math.floor(value); }
    private static long zigzag(long value) { return (value << 1) ^ (value >> 63); }
    private static long unzigzag(long value) { return (value >>> 1) ^ -(value & 1); }
}
