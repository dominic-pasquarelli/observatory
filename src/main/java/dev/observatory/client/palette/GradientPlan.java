package dev.observatory.client.palette;

import dev.observatory.palette.Gradients;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Gradient mode's blocks: the suggested block for each step, and the steps the player pinned
 * to a block of their own choosing. Pins last until the number of stops or steps changes, because
 * step numbers then mean different colors.
 */
public final class GradientPlan {
    /** How many of the closest blocks a step offers to choose from. */
    public static final int CHOICES = 48;

    private record Inputs(SwatchIndex index, List<Integer> stops, int steps, SwatchFilter filter, boolean eachOnce,
            Map<Integer, String> pins) {}

    private final Runnable changed;
    private final Map<Integer, String> pins = new HashMap<>();
    /** Per step, the blocks Swap already showed, so pressing it again moves on. */
    private final Map<Integer, Set<String>> tried = new HashMap<>();
    private int stopCount = -1, stepCount = -1;
    private Inputs built;
    private Gradients.Result result = new Gradients.Result(List.of(), List.of(), false);

    GradientPlan(Runnable changed) { this.changed = changed; }

    /** Matches blocks again if anything changed. Does not count as a change. */
    public Gradients.Result refresh(SwatchIndex index, List<Integer> stops, int steps, SwatchFilter filter, boolean eachOnce) {
        if (stops.size() != stopCount || steps != stepCount) {
            pins.clear();
            tried.clear();
            stopCount = stops.size();
            stepCount = steps;
        }
        var inputs = new Inputs(index, List.copyOf(stops), steps, filter, eachOnce, Map.copyOf(pins));
        if (!inputs.equals(built)) {
            built = inputs;
            result = Gradients.match(index, stops, steps, filter, eachOnce, pins);
        }
        return result;
    }

    /** Matches again after a pin changed, so {@link #result()} is current as soon as the call returns. */
    private void pinsChanged() {
        refresh(built.index(), built.stops(), built.steps(), built.filter(), built.eachOnce());
        changed.run();
    }

    public Gradients.Result result() { return result; }

    /** True when the player chose this step's block, by swapping or by hand. */
    public boolean pinned(int step) { return pins.containsKey(step); }

    public int pinCount() { return pins.size(); }

    /**
     * The closest blocks to a step's ideal color, nearest first, for choosing one by hand. When each
     * block is used once, blocks of other steps are left out.
     */
    public List<Match> candidates(int step) {
        if (!valid(step)) return List.of();
        return Gradients.alternatives(built.index(), result.targets().get(step), built.filter(), CHOICES, others(step));
    }

    /** Pins the next closest block the step has not shown yet; false when there is no other block. */
    public boolean swap(int step) {
        if (!valid(step)) return false;
        String current = result.steps().get(step).swatch().block();
        var passed = tried.computeIfAbsent(step, key -> new HashSet<>());
        passed.add(current);
        var skip = new HashSet<>(others(step));
        skip.addAll(passed);
        var next = Gradients.alternatives(built.index(), result.targets().get(step), built.filter(), 1, skip);
        if (next.isEmpty() || passed.size() > CHOICES) {
            // Every nearby block was shown: start again from the closest.
            passed.clear();
            passed.add(current);
            skip = new HashSet<>(others(step));
            skip.add(current);
            next = Gradients.alternatives(built.index(), result.targets().get(step), built.filter(), 1, skip);
        }
        if (next.isEmpty()) return false;
        pins.put(step, next.getFirst().swatch().block());
        pinsChanged();
        return true;
    }

    /** Pins a block the player chose by hand; false when the catalog does not have it. */
    public boolean choose(int step, String block) {
        if (!valid(step) || built.index().find(block).isEmpty()) return false;
        pins.put(step, block);
        pinsChanged();
        return true;
    }

    /** Lets the step take the suggested block again; false when it was not pinned. */
    public boolean release(int step) {
        tried.remove(step);
        if (pins.remove(step) == null) return false;
        pinsChanged();
        return true;
    }

    private boolean valid(int step) { return built != null && step >= 0 && step < result.steps().size(); }

    private Set<String> others(int step) {
        if (!built.eachOnce()) return Set.of();
        var blocks = new HashSet<String>();
        for (int i = 0; i < result.steps().size(); i++) if (i != step) blocks.add(result.steps().get(i).swatch().block());
        return blocks;
    }
}
