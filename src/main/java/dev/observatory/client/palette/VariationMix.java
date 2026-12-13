package dev.observatory.client.palette;

import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.Shares;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.Variation;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Rules;
import dev.observatory.palette.Variation.Spread;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The Variation mode's mix: which blocks, how much of each, which are locked, and which were
 * already shown and passed over.
 *
 * <p>A new source starts a new mix. Changing the filter or the {@linkplain Rules rules} suggests
 * the unlocked blocks again and keeps the base, the locked blocks and every share. Changing the
 * size adds or removes one block at a time, so the others stay as they are.
 */
public final class VariationMix {
    private record Inputs(SwatchIndex index, ColorChoice source, SwatchFilter filter, Rules rules) {}

    private final Runnable changed;
    private int count = Variation.DEFAULT_BLOCKS;
    private Rules rules = Rules.DEFAULT;
    private Inputs built;
    private List<Match> members = List.of();
    private List<Integer> shares = List.of();
    private boolean complete = true;
    private final Set<String> locked = new HashSet<>();
    /** Blocks this mix showed and the player passed over, so swaps and rerolls offer new looks. */
    private final Set<String> seen = new HashSet<>();

    VariationMix(Runnable changed) { this.changed = changed; }

    // Settings

    /** How many blocks the player asked for; {@link #members()} can hold fewer when too few fit. */
    public int count() { return count; }

    public void setCount(int value) {
        int clamped = Math.max(Variation.MIN_BLOCKS, Math.min(Variation.MAX_BLOCKS, value));
        if (clamped == count) return;
        count = clamped;
        if (built != null && !members.isEmpty()) resize();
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

    // The mix

    /** Suggests the blocks again if anything they depend on changed. Does not count as a change. */
    public void refresh(SwatchIndex index, ColorChoice source, SwatchFilter filter) {
        var inputs = new Inputs(index, source, filter, rules);
        if (inputs.equals(built)) return;
        boolean sameMix = built != null && built.index() == index && built.source().equals(source) && !members.isEmpty();
        built = inputs;
        seen.clear();
        if (index.size() == 0) {
            members = List.of();
            shares = List.of();
            complete = true;
            locked.clear();
            return;
        }
        if (sameMix) {
            suggestAround(Set.of());
            return;
        }
        locked.clear();
        var result = Variation.suggest(index, source, count, rules, filter, Set.of());
        members = result.members();
        complete = result.complete();
        shares = Shares.starting(members.size());
    }

    /** The base first, then the other blocks. */
    public List<Match> members() { return members; }

    /** Percent of the wall for each member, in the same order; they add up to 100. */
    public List<Integer> shares() { return shares; }

    /** False when fewer blocks than asked for fit the spread. */
    public boolean complete() { return complete; }

    public int position(String block) {
        for (int i = 0; i < members.size(); i++) if (members.get(i).swatch().block().equals(block)) return i;
        return -1;
    }

    /** Percent of the wall the block at {@code position} covers. */
    public int percent(int position) { return position < 0 || position >= shares.size() ? 0 : shares.get(position); }

    // Shares

    /** Gives one block an exact share; the others keep their proportions. */
    public void setShare(int position, int percent) {
        if (position < 0 || position >= shares.size()) return;
        applyShares(Shares.set(shares, position, percent));
    }

    /** Moves share from one block to another and leaves the rest alone. */
    public void moveShare(int from, int to, int amount) {
        if (from < 0 || to < 0 || from >= shares.size() || to >= shares.size()) return;
        applyShares(Shares.move(shares, from, to, amount));
    }

    private void applyShares(List<Integer> next) {
        if (next.equals(shares)) return;
        shares = next;
        changed.run();
    }

    // Locks

    /** A locked block stays through rerolls and through filter and rule changes. The base never changes either. */
    public boolean locked(String block) { return locked.contains(block); }

    public Set<String> lockedBlocks() { return Set.copyOf(locked); }

    /** Locks or unlocks a member other than the base; false for the base or a block not in the mix. */
    public boolean setLocked(int position, boolean value) {
        if (position <= 0 || position >= members.size()) return false;
        String block = members.get(position).swatch().block();
        if (value ? !locked.add(block) : !locked.remove(block)) return false;
        changed.run();
        return true;
    }

    // Changing blocks

    /**
     * Replaces every unlocked block except the base with blocks this mix has not shown yet, keeping
     * each place's share. Once every fitting block has been shown, the suggestions start again.
     * False when no other blocks fit, so nothing changed.
     */
    public boolean reroll() {
        if (built == null || members.size() < 2) return false;
        var before = blocks();
        var passed = new HashSet<>(seen);
        for (int i = 1; i < before.size(); i++) if (!locked.contains(before.get(i))) passed.add(before.get(i));
        int unlocked = (int) before.stream().skip(1).filter(block -> !locked.contains(block)).count();
        if (unlocked == 0) return false;
        var saved = new Saved();
        suggestAround(passed);
        if (members.size() < before.size()) {
            // Every alternative has been shown: start again, passing over only the current blocks.
            saved.restore();
            passed.clear();
            for (int i = 1; i < before.size(); i++) if (!locked.contains(before.get(i))) passed.add(before.get(i));
            suggestAround(passed);
            if (members.size() < before.size()) {
                saved.restore();
                return false;
            }
            seen.clear();
        }
        for (int i = 1; i < before.size(); i++) if (!locked.contains(before.get(i))) seen.add(before.get(i));
        changed.run();
        return !blocks().equals(before);
    }

    /** Replaces the block at {@code position} with another that fits; false for the base, a locked block or when none is left. */
    public boolean swap(int position) {
        if (built == null || position <= 0 || position >= members.size()) return false;
        var swatches = members.stream().map(Match::swatch).toList();
        if (locked.contains(swatches.get(position).block())) return false;
        var replacement = Variation.replace(built.index(), swatches, position, built.rules(), built.filter(), seen);
        if (replacement.isEmpty() && !seen.isEmpty()) {
            // Every alternative was tried: start the rotation again.
            seen.clear();
            replacement = Variation.replace(built.index(), swatches, position, built.rules(), built.filter(), seen);
        }
        if (replacement.isEmpty()) return false;
        seen.add(swatches.get(position).block());
        put(position, replacement.get().swatch());
        changed.run();
        return true;
    }

    /** The blocks that could take the place at {@code position}, nearest the base first; none for the base. */
    public List<Match> candidates(int position) {
        if (built == null || position <= 0 || position >= members.size()) return List.of();
        var others = new HashSet<>(blocks());
        others.remove(members.get(position).swatch().block());
        return Variation.candidates(built.index(), members.getFirst().swatch(), built.rules(), built.filter(), others);
    }

    /**
     * Puts a block the player chose by hand at {@code position} and locks it. False for the base, an
     * unknown block or one already in the mix.
     */
    public boolean choose(int position, String block) {
        if (built == null || position <= 0 || position >= members.size() || position(block) >= 0) return false;
        BlockSwatch swatch = built.index().find(block).orElse(null);
        if (swatch == null) return false;
        locked.remove(members.get(position).swatch().block());
        put(position, swatch);
        locked.add(block);
        changed.run();
        return true;
    }

    /** Takes a block other than the base out of the mix and hands its share to the others. */
    public boolean remove(int position) {
        if (position <= 0 || position >= members.size() || members.size() <= Variation.MIN_BLOCKS) return false;
        drop(position);
        count = members.size();
        complete = true;
        changed.run();
        return true;
    }

    // Internals

    private List<String> blocks() { return members.stream().map(match -> match.swatch().block()).toList(); }

    private void put(int position, BlockSwatch swatch) {
        int base = members.getFirst().shownColor();
        int shown = swatch.color(built.filter().face());
        var next = new ArrayList<>(members);
        next.set(position, new Match(swatch, shown, ColorMath.deltaE(base, shown)));
        members = List.copyOf(next);
    }

    private void drop(int position) {
        locked.remove(members.get(position).swatch().block());
        var next = new ArrayList<>(members);
        next.remove(position);
        members = List.copyOf(next);
        shares = Shares.remove(shares, position);
    }

    /** Adds or removes blocks one at a time until the mix has {@link #count} of them, or no more fit. */
    private void resize() {
        while (members.size() > count) {
            // The last unlocked block goes first; locked ones only when nothing else is left.
            int position = members.size() - 1;
            for (int i = members.size() - 1; i > 0; i--) {
                if (!locked.contains(members.get(i).swatch().block())) {
                    position = i;
                    break;
                }
            }
            drop(position);
        }
        complete = true;
        while (members.size() < count) {
            var kept = blocks().subList(1, members.size());
            var result = Variation.suggest(built.index(), built.source(), members.size() + 1, built.rules(), built.filter(), seen, kept);
            if (result.members().size() <= members.size()) {
                complete = false;
                return;
            }
            var next = new ArrayList<>(members);
            next.add(result.members().getLast());
            members = List.copyOf(next);
            shares = Shares.add(shares);
        }
    }

    /**
     * Suggests the unlocked places again, never a block in {@code passed}. The base and the locked
     * blocks keep their places and every place keeps its share; places nothing fits are dropped.
     */
    private void suggestAround(Set<String> passed) {
        var before = blocks();
        var kept = before.stream().skip(1).filter(locked::contains).toList();
        var result = Variation.suggest(built.index(), built.source(), count, built.rules(), built.filter(), passed, kept);
        if (result.members().isEmpty()) {
            members = List.of();
            shares = List.of();
            complete = false;
            locked.clear();
            return;
        }
        var fresh = new ArrayList<>(result.members().subList(Math.min(result.members().size(), 1 + kept.size()), result.members().size()));
        var lockedMatches = new HashMap<String, Match>();
        for (Match match : result.members()) lockedMatches.put(match.swatch().block(), match);
        var next = new ArrayList<Match>();
        var nextShares = new ArrayList<Integer>();
        next.add(result.members().getFirst());
        nextShares.add(shares.isEmpty() ? 2 : shares.getFirst());
        boolean sameBase = !before.isEmpty() && before.getFirst().equals(result.members().getFirst().swatch().block());
        for (int i = 1; i < before.size() && sameBase; i++) {
            Match match = locked.contains(before.get(i)) ? lockedMatches.get(before.get(i)) : fresh.isEmpty() ? null : fresh.removeFirst();
            if (match == null) continue;
            next.add(match);
            nextShares.add(shares.get(i));
        }
        // Places the mix did not have before, such as after a rule was loosened, get an even part.
        int even = Math.max(1, Shares.TOTAL / Math.max(1, count + 1));
        for (Match match : fresh) {
            if (next.size() >= count) break;
            next.add(match);
            nextShares.add(even);
        }
        members = List.copyOf(next);
        shares = Shares.ofParts(nextShares);
        locked.retainAll(blocks());
        complete = members.size() >= count;
    }

    /** The mix as it was, for undoing a suggestion that came out smaller. */
    private final class Saved {
        private final List<Match> savedMembers = members;
        private final List<Integer> savedShares = shares;
        private final boolean savedComplete = complete;
        private final Set<String> savedLocked = new HashSet<>(locked);

        void restore() {
            members = savedMembers;
            shares = savedShares;
            complete = savedComplete;
            locked.clear();
            locked.addAll(savedLocked);
        }
    }
}
