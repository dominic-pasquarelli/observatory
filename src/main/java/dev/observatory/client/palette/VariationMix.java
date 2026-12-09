package dev.observatory.client.palette;

import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.Variation;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Rules;
import dev.observatory.palette.Variation.Spread;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The Variation mode's mix: which blocks, how much of each, and which blocks were swapped out.
 * The blocks are suggested again whenever the source, filter, size or {@linkplain Rules rules} change;
 * swaps and weights last until then.
 */
public final class VariationMix {
    private record Inputs(SwatchIndex index, ColorChoice source, SwatchFilter filter, int count, Rules rules) {}

    private final Runnable changed;
    private int count = Variation.DEFAULT_BLOCKS;
    private Rules rules = Rules.DEFAULT;
    private Inputs built;
    private List<Match> members = List.of();
    private List<Integer> weights = List.of();
    private boolean complete = true;
    private final Set<String> swappedOut = new HashSet<>();

    VariationMix(Runnable changed) { this.changed = changed; }

    public int count() { return count; }

    public void setCount(int value) {
        int clamped = Math.max(Variation.MIN_BLOCKS, Math.min(Variation.MAX_BLOCKS, value));
        if (clamped == count) return;
        count = clamped;
        changed.run();
    }

    public Rules rules() { return rules; }
    public Spread spread() { return rules.spread(); }
    public Material material() { return rules.material(); }
    public Look look() { return rules.look(); }

    public void setSpread(Spread value) { setRules(rules.withSpread(value)); }
    public void setMaterial(Material value) { setRules(rules.withMaterial(value)); }
    public void setLook(Look value) { setRules(rules.withLook(value)); }

    public void setRules(Rules value) {
        if (rules.equals(Objects.requireNonNull(value, "rules"))) return;
        rules = value;
        changed.run();
    }

    /** Suggests the blocks again if anything they depend on changed. Does not count as a change. */
    public void refresh(SwatchIndex index, ColorChoice source, SwatchFilter filter) {
        var inputs = new Inputs(index, source, filter, count, rules);
        if (inputs.equals(built)) return;
        built = inputs;
        swappedOut.clear();
        if (index.size() == 0) {
            members = List.of();
            weights = List.of();
            complete = true;
            return;
        }
        var result = Variation.suggest(index, source, count, rules, filter, Set.of());
        members = result.members();
        complete = result.complete();
        // A mix of one, when nothing else fits the spread, still gets the base's weight.
        var defaults = Variation.defaultWeights(Math.max(Variation.MIN_BLOCKS, members.size()));
        weights = List.copyOf(defaults.subList(0, members.size()));
    }

    /** The base first, then the other blocks. */
    public List<Match> members() { return members; }

    public List<Integer> weights() { return weights; }

    /** False when fewer blocks than asked for fit the spread. */
    public boolean complete() { return complete; }

    public int position(String block) {
        for (int i = 0; i < members.size(); i++) if (members.get(i).swatch().block().equals(block)) return i;
        return -1;
    }

    /** Percent of the wall the block at {@code position} covers. */
    public int percent(int position) {
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        return total == 0 ? 0 : Math.round(100f * weights.get(position) / total);
    }

    public boolean canChangeWeight(int position, int delta) {
        if (position < 0 || position >= weights.size()) return false;
        int next = weights.get(position) + delta;
        return next >= 1 && next <= Variation.MAX_WEIGHT;
    }

    public void changeWeight(int position, int delta) {
        if (!canChangeWeight(position, delta)) return;
        var next = new ArrayList<>(weights);
        next.set(position, next.get(position) + delta);
        weights = List.copyOf(next);
        changed.run();
    }

    /** Replaces the block at {@code position} with another that fits; false for the base or when none is left. */
    public boolean swap(int position) {
        if (built == null || position <= 0 || position >= members.size()) return false;
        var blocks = members.stream().map(Match::swatch).toList();
        var replacement = Variation.replace(built.index(), blocks, position, built.rules(), built.filter(), swappedOut);
        if (replacement.isEmpty() && !swappedOut.isEmpty()) {
            // Every alternative was tried: start the rotation again.
            swappedOut.clear();
            replacement = Variation.replace(built.index(), blocks, position, built.rules(), built.filter(), swappedOut);
        }
        if (replacement.isEmpty()) return false;
        swappedOut.add(blocks.get(position).block());
        BlockSwatch base = blocks.getFirst();
        Match found = replacement.get();
        var next = new ArrayList<>(members);
        next.set(position, new Match(found.swatch(), found.shownColor(),
                ColorMath.deltaE(base.color(built.filter().face()), found.shownColor())));
        members = List.copyOf(next);
        changed.run();
        return true;
    }
}
