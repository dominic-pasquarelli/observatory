package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Texture mixes: a base block and a few blocks of nearly the same color, placed together so a wall
 * or floor looks weathered rather than flat. Unlike a gradient, a mix has no order; the blocks are
 * scattered, usually with the base most common. See {@link WallPattern} for laying them out.
 */
public final class Variation {
    public static final int MIN_BLOCKS = 2;
    public static final int MAX_BLOCKS = 12;
    public static final int DEFAULT_BLOCKS = 4;
    /** The most blocks {@link #candidates} lists. */
    public static final int MAX_CANDIDATES = 120;
    /**
     * How much more a change of hue or saturation counts than the same change of lightness. Natural
     * weathering mostly lightens and darkens a surface; a grey wall with brown or purple blocks in
     * it looks patched, not worn.
     */
    public static final double COLOR_WEIGHT = 3;

    /**
     * How far the other blocks may stray from the base, as an OKLab lightness difference (ΔE / 100).
     * Differences of hue and saturation count {@link #COLOR_WEIGHT} times as much.
     */
    public enum Spread {
        SUBTLE(0.05), MEDIUM(0.09), BOLD(0.15);

        private final double radius;

        Spread(double radius) { this.radius = radius; }

        public double radius() { return radius; }

        /** The radius as a ΔE, for display. */
        public double deltaE() { return radius * 100; }
    }

    /** Which blocks may join a mix, besides fitting its color. */
    public enum Material {
        /**
         * Only blocks mined with the same tool as the base (pickaxe, axe, shovel, hoe, or none for
         * blocks such as wool), so stone mixes with stone and wood with wood.
         */
        SAME,
        /** Any block whose color fits, such as gravel in a stone path. */
        ANY
    }

    /** Whether the blocks of a mix must also share the base's texture pattern. */
    public enum Look {
        /**
         * Only blocks whose texture is {@linkplain TexturePattern#alike alike}: about as busy, and
         * striped, tiled or plain in the same way, so a speckled stone wall does not gain bricks.
         * Blocks whose pattern could not be measured always count as alike.
         */
        SIMILAR,
        /** Any texture, as long as the color and material fit. */
        ANY
    }

    /** Everything besides the source, size and filter that decides which blocks join a mix. */
    public record Rules(Spread spread, Material material, Look look) {
        public static final Rules DEFAULT = new Rules(Spread.MEDIUM, Material.SAME, Look.SIMILAR);

        public Rules {
            Objects.requireNonNull(spread, "spread");
            Objects.requireNonNull(material, "material");
            Objects.requireNonNull(look, "look");
        }

        public Rules withSpread(Spread value) { return new Rules(value, material, look); }
        public Rules withMaterial(Material value) { return new Rules(spread, value, look); }
        public Rules withLook(Look value) { return new Rules(spread, material, value); }
    }

    /**
     * Traits a block may only bring into a mix whose base has them too: an ore's speckles read as
     * noise in a surface; chests, furnaces, crafters, machines, pistons and observers read as objects;
     * and an infested block would hide a silverfish in the build.
     */
    public static final Set<BlockSwatch.Trait> KEEP_OUT = Set.of(BlockSwatch.Trait.ORE, BlockSwatch.Trait.BLOCK_ENTITY,
            BlockSwatch.Trait.FACING, BlockSwatch.Trait.INFESTED);

    /**
     * @param members the base first, then the other blocks in the order they were chosen. The base's
     *     ΔE is measured from the requested color; every other block's from the base's color.
     * @param complete false when fewer blocks than asked for lie within the spread
     */
    public record Result(List<Match> members, boolean complete) {}

    private Variation() {}

    /**
     * Builds a mix around {@code source}: the source's own block when it names one, otherwise the
     * block nearest its color. Each further block is the one within the spread whose color is
     * furthest from every block already chosen, so the mix covers the spread evenly instead of
     * collecting near-copies of the base. Both the spread and "furthest" use {@link #difference},
     * so a mix varies mostly in lightness. Mods often add blocks with an identical texture; those
     * are never chosen together because they add nothing to the look. Every block must also
     * {@linkplain #fits fit} the base's material and look. A block the filter's flags avoid joins
     * only when no unflagged block fits.
     */
    public static Result suggest(SwatchIndex index, ColorChoice source, int count, Rules rules, SwatchFilter filter,
            Set<String> excluded) {
        return suggest(index, source, count, rules, filter, excluded, List.of());
    }

    /**
     * Like {@link #suggest(SwatchIndex, ColorChoice, int, Rules, SwatchFilter, Set)}, but {@code kept}
     * blocks join the mix first, right after the base and in the order given, whether or not they
     * fit the rules: the player locked them. Blocks the index does not have, the base itself and
     * repeats are skipped. The remaining places are filled as usual, as far as possible from the
     * base and the kept blocks.
     */
    public static Result suggest(SwatchIndex index, ColorChoice source, int count, Rules rules, SwatchFilter filter,
            Set<String> excluded, List<String> kept) {
        validate(count);
        BlockSwatch base = source.swatch();
        Match baseMatch;
        if (base != null) {
            baseMatch = new Match(base, base.color(filter.face()), ColorMath.deltaE(source.rgb(), base.color(filter.face())));
        } else {
            var nearest = index.nearest(source.rgb(), filter, 1, excluded);
            if (nearest.isEmpty()) return new Result(List.of(), false);
            baseMatch = nearest.getFirst();
            base = baseMatch.swatch();
        }
        var members = new ArrayList<BlockSwatch>(count);
        members.add(base);
        var result = new ArrayList<Match>(count);
        result.add(baseMatch);
        int baseColor = base.color(filter.face());
        for (String block : kept) {
            if (members.size() >= count) break;
            BlockSwatch swatch = index.find(block).orElse(null);
            if (swatch == null || members.contains(swatch)) continue;
            members.add(swatch);
            result.add(new Match(swatch, swatch.color(filter.face()), ColorMath.deltaE(baseColor, swatch.color(filter.face()))));
        }
        while (members.size() < count) {
            Optional<Match> next = furthest(index, members, rules, filter, excluded, List.of());
            if (next.isEmpty()) break;
            members.add(next.get().swatch());
            result.add(next.get());
        }
        return new Result(List.copyOf(result), result.size() == count);
    }

    /**
     * A replacement for the block at {@code position}, chosen the same way as in {@link #suggest}
     * but ignoring the replaced block and every block with exactly its color, such as a mod's
     * connected-texture twin. Empty for the base (position 0) or when no other block fits. Add
     * swapped-out blocks to {@code excluded} so that repeated swaps keep offering new looks.
     */
    public static Optional<Match> replace(SwatchIndex index, List<BlockSwatch> members, int position, Rules rules,
            SwatchFilter filter, Set<String> excluded) {
        if (position <= 0 || position >= members.size()) return Optional.empty();
        var kept = new ArrayList<>(members);
        BlockSwatch replaced = kept.remove(position);
        var skip = new HashSet<>(excluded);
        skip.add(replaced.block());
        var tried = new ArrayList<OkLab>();
        for (String block : skip) index.find(block).ifPresent(swatch -> tried.add(ColorMath.toOkLab(swatch.color(filter.face()))));
        return furthest(index, kept, rules, filter, skip, tried);
    }

    /**
     * Every block that could stand in a mix around {@code base}: within the spread and fitting the
     * rules, nearest the base's color first, at most {@link #MAX_CANDIDATES}. Each match's ΔE is
     * its plain distance from the base. For choosing a block by hand instead of taking a suggestion.
     */
    public static List<Match> candidates(SwatchIndex index, BlockSwatch base, Rules rules, SwatchFilter filter,
            Set<String> excluded) {
        var face = filter.face();
        OkLab lab = ColorMath.toOkLab(base.color(face));
        var skip = new HashSet<>(excluded);
        skip.add(base.block());
        var result = new ArrayList<Match>();
        for (Match candidate : index.within(lab, filter, rules.spread().radius(), skip)) {
            if (!fits(base, candidate.swatch(), rules, face)) continue;
            if (difference(lab, ColorMath.toOkLab(candidate.shownColor())) > rules.spread().radius()) continue;
            result.add(candidate);
            if (result.size() >= MAX_CANDIDATES) break;
        }
        return List.copyOf(result);
    }

    /**
     * The order a mix's blocks are laid out in for {@code style}: {@link #fadeOrder} for fading patches,
     * otherwise lightest first, so each block's patches touch the next shade. Preview walls and
     * blocks built in the world use the same order, so they look alike.
     */
    public static List<Integer> wallOrder(List<Integer> colors, WallPattern.Style style) {
        if (style == WallPattern.Style.FADE) return fadeOrder(colors);
        var order = new ArrayList<Integer>(colors.size());
        for (int i = 0; i < colors.size(); i++) order.add(i);
        order.sort(java.util.Comparator.comparingDouble(i -> -ColorMath.toOkLab(colors.get(i)).l()));
        return List.copyOf(order);
    }

    /**
     * The order that lays a mix out as patches fading into the base, for {@link WallPattern.Style#FADE}:
     * blocks darker than the base first, the most different first; then the base (index 0 of
     * {@code colors}); then the lighter blocks, the most different last. Neighbors in this order
     * touch on the wall, so each patch has the most different block at its core and steps back
     * through the in-between shades to the base around it.
     *
     * @param colors the base's color first, then every other block's
     * @return positions into {@code colors}
     */
    public static List<Integer> fadeOrder(List<Integer> colors) {
        if (colors.isEmpty()) return List.of();
        OkLab base = ColorMath.toOkLab(colors.getFirst());
        double[] signed = new double[colors.size()];
        var order = new ArrayList<Integer>(colors.size());
        for (int i = 0; i < colors.size(); i++) {
            OkLab lab = ColorMath.toOkLab(colors.get(i));
            signed[i] = i == 0 ? 0 : (lab.l() < base.l() ? -1 : 1) * Math.max(difference(base, lab), 1e-9);
            order.add(i);
        }
        order.sort((first, second) -> {
            int compared = Double.compare(signed[first], signed[second]);
            return compared != 0 ? compared : Integer.compare(first, second);
        });
        return List.copyOf(order);
    }

    /**
     * Whether {@code candidate} may join a mix around {@code base} regardless of color: it has no
     * {@link #KEEP_OUT} trait the base lacks, and for {@link Material#SAME} it shares a tool with
     * the base, or neither needs one.
     */
    public static boolean fits(BlockSwatch base, BlockSwatch candidate, Material material) {
        for (BlockSwatch.Trait trait : KEEP_OUT) if (candidate.has(trait) && !base.has(trait)) return false;
        if (material == Material.ANY) return true;
        var baseTools = base.tools();
        var candidateTools = candidate.tools();
        if (baseTools.isEmpty() || candidateTools.isEmpty()) return baseTools.isEmpty() && candidateTools.isEmpty();
        return !Collections.disjoint(baseTools, candidateTools);
    }

    /**
     * Whether {@code candidate} may join a mix around {@code base} regardless of color: it
     * {@linkplain #fits(BlockSwatch, BlockSwatch, Material) fits the material}, and for
     * {@link Look#SIMILAR} its texture on {@code face} is alike the base's.
     */
    public static boolean fits(BlockSwatch base, BlockSwatch candidate, Rules rules, Face face) {
        if (!fits(base, candidate, rules.material())) return false;
        return rules.look() == Look.ANY || base.face(face).pattern().alike(candidate.face(face).pattern());
    }

    /** Colors closer than this to a tried block count as the same look. */
    private static final double SAME_LOOK = 1e-6;

    private static Optional<Match> furthest(SwatchIndex index, List<BlockSwatch> chosen, Rules rules, SwatchFilter filter,
            Set<String> excluded, List<OkLab> tried) {
        var face = filter.face();
        double radius = rules.spread().radius();
        OkLab base = ColorMath.toOkLab(chosen.getFirst().color(face));
        var skip = new HashSet<>(excluded);
        var chosenLabs = new ArrayList<OkLab>(chosen.size());
        for (BlockSwatch swatch : chosen) {
            skip.add(swatch.block());
            chosenLabs.add(ColorMath.toOkLab(swatch.color(face)));
        }
        // Index 0 is the best unflagged block, 1 the best avoided one.
        Match[] best = new Match[2];
        double[] bestScore = new double[2];
        // within() lists ties in BlockSwatch.TIE_ORDER, and only a strictly better score replaces
        // the best so far, so the vanilla block wins among blocks with the same texture. Plain
        // distance is never more than difference(), so the plain radius holds every block that fits.
        // With large decorative mods, hundreds of blocks can sit within ΔE 2 of the base; a capped
        // nearest() list would never reach the edge of the spread.
        for (Match candidate : index.within(base, filter, radius, skip)) {
            if (!fits(chosen.getFirst(), candidate.swatch(), rules, face)) continue;
            OkLab lab = ColorMath.toOkLab(candidate.shownColor());
            if (difference(base, lab) > radius || looksLikeAny(lab, tried)) continue;
            double score = Double.MAX_VALUE;
            for (OkLab other : chosenLabs) score = Math.min(score, difference(lab, other));
            int tier = filter.penalty(candidate.swatch()) > 0 ? 1 : 0;
            if (score > bestScore[tier] + 1e-9) {
                best[tier] = candidate;
                bestScore[tier] = score;
            }
        }
        return Optional.ofNullable(best[0] != null ? best[0] : best[1]);
    }

    private static boolean looksLikeAny(OkLab lab, List<OkLab> others) {
        for (OkLab other : others) if (difference(lab, other) < SAME_LOOK) return true;
        return false;
    }

    /**
     * How different two colors look in a mix: OKLab distance with the hue and saturation axes
     * scaled by {@link #COLOR_WEIGHT}.
     */
    public static double difference(OkLab first, OkLab second) {
        double dl = first.l() - second.l();
        double da = (first.a() - second.a()) * COLOR_WEIGHT, db = (first.b() - second.b()) * COLOR_WEIGHT;
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    /** The starting weights: the base twice as common as each other block. */
    public static List<Integer> defaultWeights(int count) {
        validate(count);
        var weights = new ArrayList<Integer>(count);
        weights.add(2);
        for (int i = 1; i < count; i++) weights.add(1);
        return List.copyOf(weights);
    }

    /**
     * The color the mix reads as from a distance: the weighted average in linear light, like the
     * average of a texture's pixels.
     */
    public static int average(List<Integer> colors, List<Integer> weights) {
        if (colors.size() != weights.size() || colors.isEmpty()) {
            throw new IllegalArgumentException("Need one weight per color");
        }
        var accumulator = new ColorAccumulator();
        for (int i = 0; i < colors.size(); i++) accumulator.add(colors.get(i), weights.get(i));
        return accumulator.rgb();
    }

    private static void validate(int count) {
        if (count < MIN_BLOCKS || count > MAX_BLOCKS) {
            throw new IllegalArgumentException("A mix has " + MIN_BLOCKS + " to " + MAX_BLOCKS + " blocks");
        }
    }
}
