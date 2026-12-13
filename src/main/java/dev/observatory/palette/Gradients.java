package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Even-looking color ramps through two or more stops, and the blocks closest to each step. */
public final class Gradients {
    public static final int MIN_STOPS = 2;
    public static final int MAX_STOPS = 6;
    public static final int MAX_STEPS = 32;
    /** Spare candidates per step beyond the step count; see {@link #match}. */
    private static final int SPARE_CANDIDATES = 8;

    private Gradients() {}

    /**
     * @param targets the ideal color of each step
     * @param steps the chosen block for each step, in order
     * @param eachOnce true when no block repeats; false when repeats were asked for, or when too few
     *     blocks pass the filter to fill every step with a different one
     */
    public record Result(List<Integer> targets, List<Match> steps, boolean eachOnce) {}

    /**
     * Colors evenly spaced through the stops, which are themselves evenly spaced. The first and last
     * steps are the first and last stops exactly. Interpolation is in OKLab, so a ramp from blue to
     * yellow passes through grey-green rather than the muddy midpoint of plain RGB mixing.
     */
    public static List<Integer> ramp(List<Integer> stops, int steps) {
        validate(stops, steps);
        var colors = new ArrayList<OkLab>(stops.size());
        for (int stop : stops) colors.add(ColorMath.toOkLab(stop));
        var result = new ArrayList<Integer>(steps);
        int segments = stops.size() - 1;
        for (int i = 0; i < steps; i++) {
            if (i == 0) result.add(stops.getFirst() & 0xFFFFFF);
            else if (i == steps - 1) result.add(stops.getLast() & 0xFFFFFF);
            else {
                double position = i * (double) segments / (steps - 1);
                int segment = Math.min(segments - 1, (int) Math.floor(position));
                result.add(ColorMath.toRgb(colors.get(segment).mix(colors.get(segment + 1), position - segment)));
            }
        }
        return List.copyOf(result);
    }

    /**
     * True when a step falls exactly on every stop. Otherwise the ramp still passes through each
     * middle stop's color, but between two steps.
     */
    public static boolean landsOnEveryStop(int stopCount, int steps) {
        return stopCount >= MIN_STOPS && steps >= stopCount && (steps - 1) % (stopCount - 1) == 0;
    }

    /**
     * Picks a block for every step. With {@code eachOnce}, the choice minimizes the total squared
     * color error over all steps while using each block at most once, so an early step cannot take
     * the only good match for a later one.
     */
    public static Result match(SwatchIndex index, List<Integer> stops, int steps, SwatchFilter filter, boolean eachOnce) {
        return match(index, stops, steps, filter, eachOnce, Map.of());
    }

    /**
     * Like {@link #match(SwatchIndex, List, int, SwatchFilter, boolean)}, but the steps in
     * {@code pinned} keep the block named for them, whatever the filter says: the player chose it.
     * With {@code eachOnce}, the other steps avoid the pinned blocks. A pin for a step that does not
     * exist, or a block the index does not have, is ignored.
     *
     * @param pinned step number from 0, to block ID
     */
    public static Result match(SwatchIndex index, List<Integer> stops, int steps, SwatchFilter filter, boolean eachOnce,
            Map<Integer, String> pinned) {
        List<Integer> targets = ramp(stops, steps);
        var labs = targets.stream().map(ColorMath::toOkLab).toList();
        Match[] chosen = new Match[steps];
        var taken = new HashSet<String>();
        for (var pin : pinned.entrySet()) {
            int step = pin.getKey();
            if (step < 0 || step >= steps) continue;
            BlockSwatch swatch = index.find(pin.getValue()).orElse(null);
            if (swatch == null) continue;
            chosen[step] = at(swatch, filter, labs.get(step));
            taken.add(swatch.block());
        }
        var open = new ArrayList<Integer>();
        for (int i = 0; i < steps; i++) if (chosen[i] == null) open.add(i);
        boolean once = eachOnce && assignOnce(index, labs, open, filter, taken, chosen);
        if (!once) {
            for (int step : open) {
                var nearest = index.nearest(labs.get(step), filter, 1, Set.of());
                if (nearest.isEmpty()) return new Result(targets, List.of(), false);
                chosen[step] = nearest.getFirst();
            }
        }
        return new Result(targets, List.of(chosen), once && distinct(chosen));
    }

    /**
     * The blocks closest to one step's ideal color, nearest first, for swapping or choosing that
     * step's block by hand. {@code excluded} leaves out blocks other steps already use.
     */
    public static List<Match> alternatives(SwatchIndex index, int target, SwatchFilter filter, int limit, Set<String> excluded) {
        return index.nearest(target, filter, limit, excluded);
    }

    /** Fills the open steps with different blocks, none of them {@code taken}; false when too few blocks pass the filter. */
    private static boolean assignOnce(SwatchIndex index, List<OkLab> labs, List<Integer> open, SwatchFilter filter,
            Set<String> taken, Match[] chosen) {
        if (open.isEmpty()) return true;
        // Some optimal assignment gives every step one of its nearest blocks: a step assigned
        // anything further away would have a nearer unused block to switch to.
        var columns = new LinkedHashMap<String, BlockSwatch>();
        for (int step : open) {
            for (Match match : index.nearest(labs.get(step), filter, open.size() + SPARE_CANDIDATES, taken)) {
                columns.putIfAbsent(match.swatch().block(), match.swatch());
            }
        }
        if (columns.size() < open.size()) return false;
        var blocks = new ArrayList<>(columns.values());
        double[][] cost = new double[open.size()][blocks.size()];
        // Costs rank avoided blocks further away, as nearest() does, so both agree on which
        // blocks are candidates; the result reports the true ΔE.
        for (int i = 0; i < open.size(); i++) {
            OkLab target = labs.get(open.get(i));
            for (int j = 0; j < blocks.size(); j++) {
                BlockSwatch block = blocks.get(j);
                double rank = target.distance(ColorMath.toOkLab(block.color(filter.face()))) + filter.penalty(block);
                cost[i][j] = rank * rank;
            }
        }
        int[] assigned = Assignment.solve(cost);
        for (int i = 0; i < open.size(); i++) chosen[open.get(i)] = at(blocks.get(assigned[i]), filter, labs.get(open.get(i)));
        return true;
    }

    private static Match at(BlockSwatch swatch, SwatchFilter filter, OkLab target) {
        int shown = swatch.color(filter.face());
        return new Match(swatch, shown, target.distance(ColorMath.toOkLab(shown)) * 100);
    }

    /** False when two pinned steps name the same block. */
    private static boolean distinct(Match[] chosen) {
        var seen = new HashSet<String>();
        for (Match match : chosen) if (!seen.add(match.swatch().block())) return false;
        return true;
    }

    private static void validate(List<Integer> stops, int steps) {
        if (stops.size() < MIN_STOPS || stops.size() > MAX_STOPS) {
            throw new IllegalArgumentException("A gradient needs " + MIN_STOPS + " to " + MAX_STOPS + " stops");
        }
        if (steps < stops.size() || steps > MAX_STEPS) {
            throw new IllegalArgumentException("Steps must be between the stop count and " + MAX_STEPS);
        }
    }
}
