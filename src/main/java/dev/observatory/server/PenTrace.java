package dev.observatory.server;

import dev.observatory.server.pathing.WalkFlood;
import dev.observatory.server.pathing.WalkRules;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.pathfinder.Node;

/**
 * Floods one species' walking rules from each side of a boundary block and decides which side,
 * if any, is the pen. Every standable side gets its own flood, so an open pen can show the
 * route that leaves from the inside rather than one that starts outside.
 */
final class PenTrace {
    private static final Direction[] ORDER = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    /** CLOSED here means a bounded area; the edge pass decides whether it is physically closed. */
    enum Kind { CLOSED, OPEN, UNKNOWN, AMBIGUOUS, NO_GROUND }

    record Choice(Kind kind, @Nullable WalkFlood flood, @Nullable Side side) {}

    static final class Side {
        final Direction direction;
        @Nullable final Node start;
        @Nullable WalkFlood flood;

        Side(Direction direction, @Nullable Node start) {
            this.direction = direction;
            this.start = start;
        }
    }

    private final WalkRules rules;
    private final WalkFlood.Bounds bounds;
    private final int maxNodes;
    @Nullable private final Direction preferred;
    private final List<Side> sides = new ArrayList<>(4);
    private int next;

    PenTrace(WalkRules rules, BlockPos anchor, @Nullable Direction preferred, WalkFlood.Bounds bounds, int maxNodes) {
        this.rules = rules;
        this.bounds = bounds;
        this.maxNodes = maxNodes;
        this.preferred = preferred == null || preferred.getAxis().isVertical() ? null : preferred;
        if (this.preferred != null) sides.add(new Side(this.preferred, start(rules, anchor, this.preferred)));
        for (Direction direction : ORDER) {
            if (direction != this.preferred) sides.add(new Side(direction, start(rules, anchor, direction)));
        }
    }

    WalkRules rules() { return rules; }
    boolean complete() { return next >= sides.size(); }

    void advance(long deadline, int maxSteps) {
        while (next < sides.size() && System.nanoTime() < deadline) {
            Side side = sides.get(next);
            if (side.flood == null) {
                if (side.start == null || sameClosedArea(side.start)) {
                    next++;
                    continue;
                }
                side.flood = new WalkFlood(rules, side.start, bounds, maxNodes);
            }
            side.flood.advance(deadline, maxSteps);
            if (!side.flood.complete()) return;
            next++;
        }
    }

    /** A side already inside a fully explored area adds nothing new. */
    private boolean sameClosedArea(Node start) {
        long position = WalkFlood.key(start);
        for (Side side : sides) {
            if (side.flood != null && side.flood.complete() && side.flood.outcome() != WalkFlood.Outcome.ESCAPED
                    && side.flood.contains(position)) return true;
        }
        return false;
    }

    Choice choose() {
        var closed = new ArrayList<Side>();
        Side escaped = null;
        boolean crossing = false;
        double detour = -1;
        boolean unknown = false, ground = false;
        for (Side side : sides) {
            if (side.start != null) ground = true;
            if (side.flood == null) continue;
            switch (side.flood.outcome()) {
                case CLOSED -> closed.add(side);
                case ESCAPED -> {
                    // The inside of an open pen has to get through or over the boundary: prefer a way
                    // out with such a step. Between equals, prefer the way out that is longest for its
                    // start's distance to the scan edge, which had to search for an opening.
                    boolean crosses = EscapeRoute.of(rules, side.flood.escapeRoute()).crosses();
                    double ratio = side.flood.escapeRoute().size() / (double) edgeDistance(side.start);
                    if (crosses && !crossing || crosses == crossing && ratio > detour) {
                        crossing = crosses;
                        detour = ratio;
                        escaped = side;
                    }
                }
                case UNKNOWN, TOO_LARGE -> unknown = true;
                case RUNNING -> { }
            }
        }
        if (closed.size() == 1) return new Choice(Kind.CLOSED, closed.getFirst().flood, closed.getFirst());
        if (closed.size() > 1) {
            for (Side side : closed) {
                if (side.direction == preferred) return new Choice(Kind.CLOSED, side.flood, side);
            }
            return new Choice(Kind.AMBIGUOUS, null, null);
        }
        if (escaped != null) return new Choice(Kind.OPEN, escaped.flood, escaped);
        if (unknown) {
            for (Side side : sides) {
                if (side.flood != null && side.flood.outcome() != WalkFlood.Outcome.CLOSED) {
                    return new Choice(Kind.UNKNOWN, side.flood, side);
                }
            }
        }
        return new Choice(ground ? Kind.UNKNOWN : Kind.NO_GROUND, null, null);
    }

    private int edgeDistance(Node start) {
        int offset = Math.max(Math.abs(start.x - bounds.centerX()), Math.abs(start.z - bounds.centerZ()));
        return Math.max(1, bounds.radius() - offset + 1);
    }

    /**
     * A standable footprint beside the anchor on one side, searched from one block above the
     * anchor down to the deepest safe fall, as a path would start there.
     */
    @Nullable
    static Node start(WalkRules rules, BlockPos anchor, Direction side) {
        int width = rules.width();
        int baseX = anchor.getX() + side.getStepX(), baseZ = anchor.getZ() + side.getStepZ();
        // The footprint must cover the block beside the anchor without overlapping the anchor's column.
        int cornerX = side == Direction.WEST ? baseX - (width - 1) : baseX;
        int cornerZ = side == Direction.NORTH ? baseZ - (width - 1) : baseZ;
        boolean slideX = side.getAxis() == Direction.Axis.Z;
        int lowest = anchor.getY() - rules.maxFall() - 1;
        for (int y = anchor.getY() + 1; y >= lowest; y--) {
            for (int offset = 0; offset < width; offset++) {
                int x = slideX ? cornerX - offset : cornerX;
                int z = slideX ? cornerZ : cornerZ - offset;
                if (rules.standable(x, y, z)) return rules.start(x, y, z);
            }
        }
        return null;
    }

    /** A standable footprint where a resident stands, as the engine starts that mob's paths. */
    @Nullable
    static Node startAt(WalkRules rules, BlockPos feet) {
        for (int dy : new int[] {0, 1, -1}) {
            if (rules.standable(feet.getX(), feet.getY() + dy, feet.getZ())) {
                return rules.start(feet.getX(), feet.getY() + dy, feet.getZ());
            }
        }
        return null;
    }
}
