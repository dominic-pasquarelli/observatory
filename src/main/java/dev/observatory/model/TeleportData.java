package dev.observatory.model;

import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * The teleport check for one selected enderman, as sent to a viewer. See docs/ENDERMEN.md and ADR 0034.
 *
 * <p>An enderman teleports by drawing a random point and coming down onto the first floor under it.
 * The check works out, from the blocks as they stand, the exact share of draws that lands in each block
 * and the share that fails for each reason. It keeps two draws apart:
 * <ul>
 *   <li><b>Random</b>: the teleport after damage, in daylight, when wet, or when stared at up close. Up
 *       to 32 blocks across and 32 up or down from where it stood.</li>
 *   <li><b>Chase</b>: the teleport toward a target more than 16 blocks away. Up to 4 blocks across around
 *       a point 16 blocks toward the target. With no target it is worked out toward the viewer, as a
 *       what-if.</li>
 * </ul>
 * Odds are for one teleport try. They don't say how often it tries.
 */
public final class TeleportData {
    private TeleportData() {}

    public enum Status { SCANNING, READY, UNKNOWN, UNSUPPORTED }

    public enum Kind { RANDOM, CHASE }

    /** Check a selected enderman, or clear the result. */
    public record Request(@Nullable UUID mob, int requestId, boolean clear) {
        public static Request clearing(int requestId) { return new Request(null, requestId, true); }
        public static Request of(UUID mob, int requestId) { return new Request(mob, requestId, false); }
    }

    /** Some draws come down here but the body would overlap a block, a solid entity or the world border. */
    public static final int CELL_FAILED_BLOCKED = 1;
    /** Some draws come down here but the body would touch a fluid. */
    public static final int CELL_FAILED_LIQUID = 1 << 1;
    public static final int CELL_FLAGS = (1 << 2) - 1;
    /** The largest scaled odds value; see {@link Layer#landed(Cell)}. */
    public static final int ODDS_SCALE = 65_535;
    /** Tries a projectile hit makes before it gives up. */
    public static final int PROJECTILE_TRIES = 64;

    /**
     * A block where draws come down. {@code landed} and {@code failed} are odds scaled to {@link #ODDS_SCALE}
     * of the layer's largest of each.
     */
    public record Cell(int x, int y, int z, int landed, int failed, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    /**
     * One kind of teleport.
     *
     * @param centre the middle of the drawn square, at the base height
     * @param half how far the square reaches each way
     * @param firstOffset the lowest whole-block height offset; {@code offsets} of them, each equally likely
     * @param target what a chase teleport heads toward, or null
     * @param hypothetical true for a chase toward the viewer by an enderman with no target
     * @param landed the share of one try's draws that lands
     * @param noFloor the share with no floor under it before the bottom of the world
     * @param waterFloor the share whose first floor holds water
     * @param blocked the share whose body would overlap a block, a solid entity or the world border
     * @param liquid the share whose body would touch a fluid
     * @param unknown the share that reaches chunks that aren't loaded, or deeper than the check follows
     * @param landedScale the largest cell's landed share, which {@link #ODDS_SCALE} stands for
     * @param failedScale the largest cell's failed share
     * @param cells blocks with a share, highest first when cut short
     * @param allCells every such block, even past the cells sent
     */
    public record Layer(Kind kind, Point centre, float half, int firstOffset, int offsets, @Nullable String target,
            boolean hypothetical, float landed, float noFloor, float waterFloor, float blocked, float liquid, float unknown,
            float landedScale, float failedScale, List<Cell> cells, int allCells) {
        public Layer { cells = List.copyOf(cells); }

        public double landed(Cell cell) { return cell.landed() / (double) ODDS_SCALE * landedScale; }
        public double failed(Cell cell) { return cell.failed() / (double) ODDS_SCALE * failedScale; }

        /** The chance that {@link #PROJECTILE_TRIES} tries all fail, counting unknown draws as failures. */
        public double projectileMisses() { return Math.pow(Math.max(0, 1 - landed), PROJECTILE_TRIES); }

        /** The same, counting unknown draws as landings: the lower bound. */
        public double projectileMissesAtLeast() {
            return Math.pow(Math.max(0, 1 - Math.min(1, landed + unknown)), PROJECTILE_TRIES);
        }
    }

    /**
     * @param start where the enderman stood when checked
     * @param progress percent done while scanning
     * @param random the random teleport, or null while scanning or when unavailable
     * @param chase the chase teleport, or null when there is nothing to chase
     * @param notes plain-language notes on limits and anything left unknown
     */
    public record View(Status status, int requestId, long sampledAt, @Nullable UUID mob, String type, Point start,
            int progress, @Nullable Layer random, @Nullable Layer chase, List<String> notes) {
        public View { notes = List.copyOf(notes); }

        public static View unavailable(Status status, @Nullable UUID mob, String type, Point start, String note) {
            return new View(status, 0, 0, mob, type, start, 0, null, null, List.of(note));
        }

        public View withRequest(int requestId, long sampledAt) {
            return new View(status, requestId, sampledAt, mob, type, start, progress, random, chase, notes);
        }

        public @Nullable Layer layer(Kind kind) { return kind == Kind.RANDOM ? random : chase; }
    }

    /** Scales a share to the cell range against the largest one. */
    public static int scaled(double share, double largest) {
        if (!(largest > 0) || !(share > 0)) return 0;
        return (int) Math.min(ODDS_SCALE, Math.max(1, Math.round(share / largest * ODDS_SCALE)));
    }
}
