package dev.observatory.server;

import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.server.pathing.Barriers;
import dev.observatory.server.pathing.WalkFlood;
import dev.observatory.server.pathing.WalkRules;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Explains the boundary of a closed walking area: each refused straight step becomes edge faces
 * on the body's footprint, labelled with why the rules refused it. Faces that look into another
 * part of the same area, such as a ledge inside the pen, are left out.
 */
final class PenEdges {
    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    /** How far below a face another part of the area may lie and still make that face internal. */
    private static final int LEDGE_DEPTH = 4;

    private final WalkRules rules;
    private final WalkFlood flood;
    private final boolean keepEdges;
    private final LongArrayList nodes;
    private final LongOpenHashSet cells = new LongOpenHashSet();
    private final LongOpenHashSet[] faces = {
            new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet()};
    private final int maxEdges;
    private final List<EnclosureEdge> edges = new ArrayList<>();
    private final Map<BarrierKind, Integer> counts = new EnumMap<>(BarrierKind.class);
    private int index;
    private boolean truncated;

    PenEdges(WalkRules rules, WalkFlood flood, boolean keepEdges, int maxEdges) {
        this.rules = rules;
        this.flood = flood;
        this.keepEdges = keepEdges;
        this.nodes = new LongArrayList(flood.nodes());
        this.maxEdges = maxEdges;
        int width = rules.width();
        for (long node : nodes) {
            int x = BlockPos.getX(node), y = BlockPos.getY(node), z = BlockPos.getZ(node);
            for (int dx = 0; dx < width; dx++) {
                for (int dz = 0; dz < width; dz++) cells.add(BlockPos.asLong(x + dx, y, z + dz));
            }
        }
    }

    /** Every block the walking body covers somewhere in the area. */
    LongOpenHashSet cells() { return cells; }
    boolean complete() { return index >= nodes.size(); }
    List<EnclosureEdge> edges() { return edges; }
    Map<BarrierKind, Integer> counts() { return counts; }
    boolean truncated() { return truncated; }

    void advance(long deadline, int maxSteps) {
        for (int steps = 0; index < nodes.size() && steps < maxSteps && System.nanoTime() < deadline; steps++) {
            long node = nodes.getLong(index++);
            for (Direction side : SIDES) {
                if (flood.opens(node, side)) continue;
                var faceCells = facing(node, side);
                if (faceCells.isEmpty()) continue;
                BarrierKind kind = Barriers.refused(rules, BlockPos.getX(node), BlockPos.getY(node), BlockPos.getZ(node), side);
                counts.merge(kind, 1, Integer::sum);
                if (!keepEdges) continue;
                for (long cell : faceCells) {
                    if (!faces[side.get2DDataValue()].add(cell)) continue;
                    if (edges.size() >= maxEdges) {
                        truncated = true;
                        continue;
                    }
                    edges.add(new EnclosureEdge(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell),
                            side.get2DDataValue(), kind));
                }
            }
        }
    }

    /** The footprint cells on one side of a node whose outward neighbor lies outside the area. */
    private LongArrayList facing(long node, Direction side) {
        int x = BlockPos.getX(node), y = BlockPos.getY(node), z = BlockPos.getZ(node);
        int width = rules.width();
        var result = new LongArrayList(width);
        for (int k = 0; k < width; k++) {
            int cx = switch (side) {
                case EAST -> x + width - 1;
                case WEST -> x;
                default -> x + k;
            };
            int cz = switch (side) {
                case SOUTH -> z + width - 1;
                case NORTH -> z;
                default -> z + k;
            };
            if (!inside(cx + side.getStepX(), y, cz + side.getStepZ())) result.add(BlockPos.asLong(cx, y, cz));
        }
        return result;
    }

    private boolean inside(int x, int y, int z) {
        for (int dy = -LEDGE_DEPTH; dy <= 1; dy++) if (cells.contains(BlockPos.asLong(x, y + dy, z))) return true;
        return false;
    }
}
