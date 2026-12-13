package dev.observatory.palette;

import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A mix, gradient or site plan taken from the palette to build with: its blocks, how much of a
 * surface each covers, and the {@link BlockPattern} that says which belongs at each block.
 * Immutable; a later change in the palette needs a new plan.
 *
 * @param name what the player is building with, such as "Mix for Stone"
 * @param entries the blocks in pattern order; a gradient may repeat a block over several steps
 * @param weights each entry's share, in any unit
 */
public record BuildPlan(String name, List<Entry> entries, List<Integer> weights, BlockPattern pattern) {
    /** One block of the plan and the color it stands for. */
    public record Entry(String block, int rgb) {
        public Entry { Objects.requireNonNull(block, "block"); }
    }

    public BuildPlan {
        Objects.requireNonNull(name, "name");
        entries = List.copyOf(entries);
        weights = List.copyOf(weights);
        Objects.requireNonNull(pattern, "pattern");
        if (entries.isEmpty() || entries.size() != weights.size() || entries.size() != pattern.entries()) {
            throw new IllegalArgumentException("One weight and one pattern entry per block");
        }
    }

    /**
     * A texture mix, laid out the way its preview wall lays it out.
     *
     * @param entries base first, as Variation lists them
     * @param shares each entry's percent
     * @param style {@link Style#PATCHES}, {@link Style#FADE} or {@link Style#SCATTER}
     */
    public static BuildPlan mix(String name, List<Entry> entries, List<Integer> shares, Style style, long seed, double fade) {
        if (entries.size() != shares.size()) throw new IllegalArgumentException("One share per block");
        var ordered = new ArrayList<Entry>();
        var weights = new ArrayList<Integer>();
        for (int i : Variation.wallOrder(entries.stream().map(Entry::rgb).toList(), style)) {
            ordered.add(entries.get(i));
            weights.add(shares.get(i));
        }
        return new BuildPlan(name, ordered, weights, WorldPattern.mix(weights, style, seed, fade));
    }

    /**
     * A gradient, one entry per step from the first stop to the last.
     *
     * @param style {@link Style#BLEND} or {@link Style#BANDS}
     * @param span where it lies, or null until its start is set
     */
    public static BuildPlan gradient(String name, List<Entry> steps, Style style, long seed, GradientSpan span) {
        var weights = new ArrayList<Integer>();
        for (int i = 0; i < steps.size(); i++) weights.add(1);
        return new BuildPlan(name, steps, weights, WorldPattern.gradient(steps.size(), style, seed, span));
    }

    /** The same gradient laid along another span; a mix is returned unchanged. */
    public BuildPlan withSpan(GradientSpan span) {
        if (!(pattern instanceof WorldPattern world) || !world.gradient()) return this;
        return new BuildPlan(name, entries, weights, WorldPattern.gradient(entries.size(), world.style(), world.seed(), span));
    }

    /** The entry wanted at these coordinates, or -1 while a gradient has no span or a site plan leaves the spot alone. */
    public int wanted(int x, int y, int z) { return pattern.at(x, y, z); }

    /** True when the plan names exactly which blocks to redo, as a site plan does. */
    public boolean bounded() { return pattern.bounded(); }

    /** Each different block's part of the whole, from 0 to 1, in pattern order. */
    public Map<String, Double> shares() {
        double total = weights.stream().mapToInt(Integer::intValue).sum();
        var shares = new LinkedHashMap<String, Double>();
        for (int i = 0; i < entries.size(); i++) shares.merge(entries.get(i).block(), weights.get(i) / total, Double::sum);
        return shares;
    }
}
