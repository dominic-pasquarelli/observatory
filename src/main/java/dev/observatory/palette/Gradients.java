package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
        List<Integer> targets = ramp(stops, steps);
        var labs = targets.stream().map(ColorMath::toOkLab).toList();
        if (eachOnce) {
            // Some optimal assignment gives every step one of its `steps` nearest blocks: a step
            // assigned anything further away would have a nearer unused block to switch to.
            var columns = new LinkedHashMap<String, BlockSwatch>();
            var candidates = new ArrayList<List<Match>>(steps);
            for (OkLab target : labs) {
                var nearest = index.nearest(target, filter, steps + SPARE_CANDIDATES, Set.of());
                candidates.add(nearest);
                for (Match match : nearest) columns.putIfAbsent(match.swatch().block(), match.swatch());
            }
            if (columns.size() >= steps) {
                var blocks = new ArrayList<>(columns.values());
                double[][] cost = new double[steps][blocks.size()];
                // Costs rank avoided blocks further away, as nearest() does, so both agree on which
                // blocks are candidates; the result reports the true ΔE.
                for (int i = 0; i < steps; i++) {
                    for (int j = 0; j < blocks.size(); j++) {
                        BlockSwatch block = blocks.get(j);
                        double rank = labs.get(i).distance(ColorMath.toOkLab(block.color(filter.face()))) + filter.penalty(block);
                        cost[i][j] = rank * rank;
                    }
                }
                int[] chosen = Assignment.solve(cost);
                var result = new ArrayList<Match>(steps);
                for (int i = 0; i < steps; i++) {
                    BlockSwatch swatch = blocks.get(chosen[i]);
                    int shown = swatch.color(filter.face());
                    result.add(new Match(swatch, shown, labs.get(i).distance(ColorMath.toOkLab(shown)) * 100));
                }
                return new Result(targets, List.copyOf(result), true);
            }
        }
        var result = new ArrayList<Match>(steps);
        for (OkLab target : labs) {
            var nearest = index.nearest(target, filter, 1, Set.of());
            if (nearest.isEmpty()) return new Result(targets, List.of(), false);
            result.add(nearest.getFirst());
        }
        return new Result(targets, List.copyOf(result), false);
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
