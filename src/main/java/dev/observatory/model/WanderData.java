package dev.observatory.model;

import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * The wander check for one selected mob, as sent to a viewer. See docs/WANDER_ODDS.md and
 * ADR 0026.
 *
 * <p>Minecraft picks a random wander target by drawing up to ten random points in a box around
 * the mob, keeping the best by the mob's own score. Points inside solid ground move up to the
 * surface first, so a spot with deep ground under it catches more draws than a spot on a thin
 * ledge. The view keeps three answers apart:
 * <ul>
 *   <li><b>Next pick</b>: each spot's exact chance of being the mob's next random wander target,
 *       from where it stood when checked. A chance, not a prediction of one walk.</li>
 *   <li><b>Area pull</b>: the same chance averaged over every standing spot the mob can walk to
 *       in the checked box, as if it could be anywhere there. It shows which spots draw wanders,
 *       not how long the mob stays anywhere.</li>
 *   <li><b>Path cost</b>: the extra cost the mob's route search adds for each standing spot,
 *       such as water, danger next to fire or a closed door. It steers routes, not picks.</li>
 * </ul>
 */
public final class WanderData {
    private WanderData() {}

    public enum Status { SCANNING, READY, UNKNOWN, UNSUPPORTED }

    /**
     * How a drawn point becomes a target. LAND: a point inside solid blocks moves up to the
     * surface (LandRandomPos). EXACT: only points that already are a standing spot count
     * (DefaultRandomPos).
     */
    public enum Sampler { LAND, EXACT }

    /**
     * The vanilla wander behavior the odds follow. VILLAGER_IDLE: a villager's free-time stroll
     * inside a village. VILLAGER_NEAR_PLACE: a villager's stroll near its workstation or the
     * meeting bell, in a smaller box. STROLL: the plain random stroll goal. STROLL_DRY: the
     * stroll that avoids water. GOLEM: an iron golem's stroll anywhere, one of its several
     * kinds of pick.
     */
    public enum Source { VILLAGER_IDLE, VILLAGER_NEAR_PLACE, STROLL, STROLL_DRY, GOLEM }

    /**
     * What the mob's own score prefers among its ten draws. NONE: every spot scores the same,
     * so the first usable draw wins. GRASS and MYCELIUM: that floor first, then brighter spots.
     * DARK and LIGHT: by light level. NYLIUM: crimson nylium, away from repellents. INFESTABLE:
     * stone a silverfish can hide in.
     */
    public enum Preference { NONE, GRASS, MYCELIUM, DARK, LIGHT, NYLIUM, INFESTABLE }

    /** Check a selected mob, or clear the result. */
    public record Request(@Nullable UUID mob, int requestId, boolean clear) {
        public static Request clearing(int requestId) { return new Request(null, requestId, true); }
        public static Request of(UUID mob, int requestId) { return new Request(mob, requestId, false); }
    }

    /** The mob can't walk to this spot from where it stood: a pick here ends short of it. */
    public static final int CELL_UNREACHABLE = 1;
    /** Whether the mob can walk here is unknown: it lies past the checked box or in unloaded chunks. */
    public static final int CELL_REACH_UNKNOWN = 1 << 1;
    /** A standing spot the mob can walk to in the box: a start for the area pull. */
    public static final int CELL_WALKABLE = 1 << 2;
    public static final int CELL_FLAGS = (1 << 3) - 1;
    /** The largest scaled odds value; a cell's odds are {@code value / ODDS_SCALE * the view's scale}. */
    public static final int ODDS_SCALE = 65_535;

    /**
     * A spot with a chance of being picked, or a walkable spot. {@code next} and {@code pull}
     * are odds scaled to {@link #ODDS_SCALE} of the view's largest. {@code cost} is the route
     * search's extra cost for standing here, rounded up, from 0 to 255.
     */
    public record Cell(int x, int y, int z, int next, int pull, int cost, int flags) {
        public boolean has(int flag) { return (flags & flag) != 0; }
    }

    /**
     * The vanilla wander rule one answer follows.
     *
     * @param horizontal the draw box's reach across, in blocks either way
     * @param vertical the draw box's reach up and down
     * @param share the least fraction of the mob's wander picks this rule makes: 1 unless the
     *     mob also picks targets another way, as an iron golem heads for villagers and workstations
     */
    public record Rule(Source source, Sampler sampler, int horizontal, int vertical, Preference preference, float share) {}

    /**
     * @param type the mob's entity type id
     * @param area the rule the area pull follows, or null when nothing was checked
     * @param next the rule the next pick follows from where the mob stood, or null when the next
     *     pick couldn't be drawn; the notes say why
     * @param start the block the mob stood in when checked; next-pick odds are from here
     * @param radius the checked box's horizontal radius around the start
     * @param progress percent done while scanning
     * @param nextScale the largest next-pick chance, which {@link #ODDS_SCALE} stands for
     * @param nextNone the chance the next pick finds nothing in its ten draws and the mob stays
     * @param nextUnreachable the chance the next pick is a spot it can't walk to
     * @param nextUnknown the share of single draws that land in unloaded chunks; they count as
     *     draws that find nothing, so the odds near unloaded ground are uncertain
     * @param pullScale the largest area-pull chance
     * @param pullNone the area's average chance of no pick
     * @param starts standing spots averaged for the area pull
     * @param cells spots with a chance or a cost, at most {@link InspectionLimits#MAX_WANDER_CELLS}
     * @param allCells every such spot, even past the cells sent
     * @param notes plain-language notes on limits and anything left unknown
     */
    public record View(Status status, int requestId, long sampledAt, @Nullable UUID mob, String type, @Nullable Rule area,
            @Nullable Rule next, Point start, int radius, int progress, float nextScale, float nextNone,
            float nextUnreachable, float nextUnknown, float pullScale, float pullNone, int starts, List<Cell> cells,
            int allCells, List<String> notes) {
        public View {
            cells = List.copyOf(cells);
            notes = List.copyOf(notes);
        }

        public static View unavailable(Status status, @Nullable UUID mob, String type, Point start, String note) {
            return new View(status, 0, 0, mob, type, null, null, start, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), 0,
                    List.of(note));
        }

        public View withRequest(int requestId, long sampledAt) {
            return new View(status, requestId, sampledAt, mob, type, area, next, start, radius, progress, nextScale,
                    nextNone, nextUnreachable, nextUnknown, pullScale, pullNone, starts, cells, allCells, notes);
        }

        public double next(Cell cell) { return cell.next() / (double) ODDS_SCALE * nextScale; }
        public double pull(Cell cell) { return cell.pull() / (double) ODDS_SCALE * pullScale; }
    }

    /** Scales a chance to the cell range against the largest one. */
    public static int scaled(double chance, double largest) {
        if (!(largest > 0) || !(chance > 0)) return 0;
        return (int) Math.min(ODDS_SCALE, Math.max(1, Math.round(chance / largest * ODDS_SCALE)));
    }
}
