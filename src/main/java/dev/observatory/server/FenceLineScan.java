package dev.observatory.server;

import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.model.InspectionData.EnclosureStatus;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The fence-line check used when no walking animal is available to supply movement rules: a
 * bounded flood on the fence's horizontal plane. Fences, walls, closed gates and full
 * collision blocks are barriers; everything else is passable.
 */
final class FenceLineScan {
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private enum Tile { PASSABLE, WALL, EDGE, UNKNOWN }

    record Result(EnclosureStatus status, Set<BlockPos> interior, List<EnclosureEdge> edges, String note) {}

    private final BlockPos anchor;
    @Nullable private final BlockPos preferredSeed;
    private final int radius;
    private final Map<BlockPos, Tile> tiles = new HashMap<>();
    private final Set<BlockPos> explored = new HashSet<>();
    private final ArrayDeque<BlockPos> seeds = new ArrayDeque<>();
    private final List<Component> closed = new ArrayList<>(2);
    @Nullable private Component current;
    private boolean unavailable;
    @Nullable private Result result;

    FenceLineScan(BlockPos anchor, int radius, @Nullable Direction face) {
        this.anchor = anchor;
        this.radius = radius;
        this.preferredSeed = face == null || face.getAxis().isVertical() ? null : anchor.relative(face);
        for (Direction direction : HORIZONTAL) seeds.addLast(anchor.relative(direction));
    }

    @Nullable Result result() { return result; }

    void advance(ServerLevel level, long deadline, int maxSteps) {
        var terrain = new WorldAreaScan.LoadedTerrain(level, null, 0);
        for (int remaining = maxSteps; remaining > 0 && result == null && System.nanoTime() < deadline; remaining--) {
            if (current == null) {
                if (seeds.isEmpty()) {
                    choose(terrain);
                    continue;
                }
                start(terrain, seeds.removeFirst());
            } else if (current.frontier.isEmpty()) {
                unavailable |= current.unknown;
                if (!current.edge && !current.unknown) closed.add(current);
                current = null;
            } else {
                BlockPos cell = current.frontier.removeFirst();
                for (Direction direction : HORIZONTAL) {
                    BlockPos adjacent = cell.relative(direction);
                    switch (tile(terrain, adjacent)) {
                        case PASSABLE -> add(current, adjacent);
                        case EDGE -> current.edge = true;
                        case UNKNOWN -> current.unknown = true;
                        case WALL -> { }
                    }
                }
                // A region reaching the scan edge can't be the pen; stop flooding the outside.
                if (current.edge) current.frontier.clear();
            }
        }
    }

    private void start(WorldAreaScan.LoadedTerrain terrain, BlockPos seed) {
        Tile state = tile(terrain, seed);
        if (state == Tile.UNKNOWN) unavailable = true;
        if (state != Tile.PASSABLE || explored.contains(seed)) return;
        current = new Component();
        add(current, seed);
    }

    private void add(Component component, BlockPos pos) {
        if (!explored.add(pos)) return;
        component.cells.add(pos);
        component.frontier.addLast(pos);
    }

    private Tile tile(WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (Math.abs(pos.getX() - anchor.getX()) > radius || Math.abs(pos.getZ() - anchor.getZ()) > radius) {
            return Tile.EDGE;
        }
        return tiles.computeIfAbsent(pos, key -> classify(terrain, key));
    }

    private static Tile classify(WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (!terrain.getWorldBorder().isWithinBounds(pos)) return Tile.UNKNOWN;
        terrain.beginSample();
        try {
            BlockState state = terrain.getBlockState(pos);
            if (terrain.hasMissingData()) return Tile.UNKNOWN;
            if (state.getBlock() instanceof FenceGateBlock) {
                return state.getValue(FenceGateBlock.OPEN) ? Tile.PASSABLE : Tile.WALL;
            }
            if (EnclosureScan.anchorBlock(state)) return Tile.WALL;
            // Full collision blocks can form a boundary. Partial blocks don't seal a column.
            boolean solid = Block.isShapeFullBlock(state.getCollisionShape(terrain, pos));
            if (terrain.hasMissingData()) return Tile.UNKNOWN;
            return solid ? Tile.WALL : Tile.PASSABLE;
        } catch (RuntimeException exception) {
            // Some modded shapes require a live Level. Preserve this edge as unknown.
            return Tile.UNKNOWN;
        }
    }

    private void choose(WorldAreaScan.LoadedTerrain terrain) {
        if (closed.isEmpty()) {
            result = unavailable
                    ? new Result(EnclosureStatus.UNKNOWN, Set.of(), List.of(),
                            "Some boundary terrain is unavailable. A closed area could not be verified.")
                    : new Result(EnclosureStatus.OPEN, Set.of(), List.of(),
                            "No closed area in range. Check for an open gate or gap.");
            return;
        }
        Component chosen = closed.size() == 1 ? closed.getFirst() : null;
        if (chosen == null) {
            for (Component side : closed) if (side.cells.contains(preferredSeed)) chosen = side;
        }
        if (chosen == null) {
            result = new Result(EnclosureStatus.AMBIGUOUS, Set.of(), List.of(),
                    "This boundary touches multiple pens. Click a face towards one pen or choose an outer fence.");
            return;
        }
        var edges = new ArrayList<EnclosureEdge>();
        for (BlockPos cell : chosen.cells) {
            for (Direction side : HORIZONTAL) {
                BlockPos next = cell.relative(side);
                if (chosen.cells.contains(next)) continue;
                BlockState state = terrain.getBlockState(next);
                boolean gate = state.getBlock() instanceof FenceGateBlock;
                edges.add(new EnclosureEdge(cell.getX(), cell.getY(), cell.getZ(), side.get2DDataValue(),
                        gate ? BarrierKind.GATE : BarrierKind.WALL));
            }
        }
        result = new Result(EnclosureStatus.CLOSED, chosen.cells, edges,
                "Fence line only: no walking animal was nearby to supply movement rules. "
                        + "Select one, or bring one near, and rescan to check what it would cross.");
    }

    private static final class Component {
        private final Set<BlockPos> cells = new LinkedHashSet<>();
        private final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
        private boolean edge;
        private boolean unknown;
    }
}
