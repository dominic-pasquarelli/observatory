package dev.observatory.palette;

import dev.observatory.palette.ColorMath.OkLab;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Decides what to place from what the player carries, and which blocks are running low. A block is
 * low by how many more placements it lasts at its share of the plan, not by its own count, so an
 * accent that covers 5% of a wall is not called low just because the player carries few of it.
 */
public final class BuildStock {
    /** A block is low when it lasts fewer placements than this at its share. */
    public static final int LOW_PLACEMENTS = 64;

    private BuildStock() {}

    /**
     * What to place for one block.
     *
     * @param entry the plan entry to place, or -1 when the player carries none of the plan's blocks
     * @param substituted true when the wanted block ran out and the closest carried one stands in
     */
    public record Pick(int entry, boolean substituted) {
        public static final Pick NONE = new Pick(-1, false);
    }

    /**
     * The wanted entry if the player carries its block, otherwise the carried plan block closest to
     * its color; earlier entries win a tie.
     *
     * @param count how many of a block the player carries
     */
    public static Pick choose(BuildPlan plan, int wanted, ToIntFunction<String> count) {
        if (wanted < 0 || wanted >= plan.entries().size()) return Pick.NONE;
        if (count.applyAsInt(plan.entries().get(wanted).block()) > 0) return new Pick(wanted, false);
        OkLab target = ColorMath.toOkLab(plan.entries().get(wanted).rgb());
        int best = -1;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < plan.entries().size(); i++) {
            var entry = plan.entries().get(i);
            if (count.applyAsInt(entry.block()) <= 0) continue;
            double distance = ColorMath.toOkLab(entry.rgb()).distance(target);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best < 0 ? Pick.NONE : new Pick(best, true);
    }

    /**
     * How long one of the plan's blocks lasts.
     *
     * @param share its part of the plan, from 0 to 1
     * @param placements about how many more blocks of the whole plan can be placed before it runs out
     */
    public record Level(String block, int count, double share, int placements) {
        public boolean out() { return count <= 0; }

        public boolean low() { return placements < LOW_PLACEMENTS; }
    }

    /** Every different block of the plan, the one that runs out first at the top. */
    public static List<Level> levels(BuildPlan plan, ToIntFunction<String> count) {
        var levels = new ArrayList<Level>();
        for (Map.Entry<String, Double> share : plan.shares().entrySet()) {
            int carried = Math.max(0, count.applyAsInt(share.getKey()));
            int placements = share.getValue() <= 0 ? Integer.MAX_VALUE
                    : (int) Math.min(Integer.MAX_VALUE, Math.floor(carried / share.getValue()));
            levels.add(new Level(share.getKey(), carried, share.getValue(), placements));
        }
        levels.sort(Comparator.comparingInt(Level::placements));
        return List.copyOf(levels);
    }
}
