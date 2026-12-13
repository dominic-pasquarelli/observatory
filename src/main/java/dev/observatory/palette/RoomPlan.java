package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.ColorMath.OkLab;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Suggests wall, floor and ceiling mixes for a room that must contain certain blocks, such as
 * bookshelves or a row of barrels. The required blocks set the room's color; each surface gets a
 * target that sets them off (walls unlike them in lightness, the floor darker than the walls, the
 * ceiling lighter) and a {@linkplain Variation mix} around the block nearest that target. The
 * result also says roughly how many of each block the room's size needs.
 *
 * <p>This is a starting point for a build, not a rule of design: it compares average colors only.
 */
public final class RoomPlan {
    /** How many extra near blocks are read to find bases that suit a whole surface. */
    private static final int BASE_SEARCH = 24;
    public static final int MAX_REQUIRED = 8;
    public static final int MAX_COUNT = 999;
    public static final int MIN_SIDE = 2;
    public static final int MAX_SIDE = 48;
    public static final int MIN_HEIGHT = 2;
    public static final int MAX_HEIGHT = 24;
    public static final int MIN_BLOCKS = 1;
    public static final int MAX_BLOCKS = 4;
    /** The room color used until a required block is chosen: a mid grey-brown. */
    public static final int EMPTY_ANCHOR = 0x8A7F72;

    /** A surface of the room and the block face that shows on it. */
    public enum Surface {
        WALLS(Face.SIDES), FLOOR(Face.TOP),
        /** A ceiling shows a block's underside; its top face is the closest face that is read. */
        CEILING(Face.TOP);

        private final Face face;

        Surface(Face face) { this.face = face; }

        public Face face() { return face; }
    }

    /** How the surfaces' hues relate to the required blocks. */
    public enum Scheme {
        /** The same hue as the required blocks, less saturated, so they blend in. */
        MATCHING,
        /** Walls and ceiling in the opposite hue, so the required blocks stand out; the floor keeps their hue. */
        CONTRAST,
        /** Near-grey surfaces that only differ in lightness. */
        NEUTRAL
    }

    /** A block the room must contain and how many of it. */
    public record Required(BlockSwatch swatch, int count) {
        public Required {
            Objects.requireNonNull(swatch, "swatch");
            if (count < 1 || count > MAX_COUNT) throw new IllegalArgumentException("Count must be 1 to " + MAX_COUNT);
        }
    }

    /** The room's inside measurements in blocks. */
    public record Size(int width, int length, int height) {
        public static final Size DEFAULT = new Size(7, 9, 4);

        public Size {
            if (width < MIN_SIDE || width > MAX_SIDE || length < MIN_SIDE || length > MAX_SIDE) {
                throw new IllegalArgumentException("Width and length must be " + MIN_SIDE + " to " + MAX_SIDE);
            }
            if (height < MIN_HEIGHT || height > MAX_HEIGHT) {
                throw new IllegalArgumentException("Height must be " + MIN_HEIGHT + " to " + MAX_HEIGHT);
            }
        }

        /** Blocks that face into the room on a surface, before doors and windows are cut. */
        public int area(Surface surface) {
            return surface == Surface.WALLS ? 2 * (width + length) * height : width * length;
        }

        public Size withWidth(int value) { return new Size(clampSide(value), length, height); }
        public Size withLength(int value) { return new Size(width, clampSide(value), height); }
        public Size withHeight(int value) { return new Size(width, length, Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, value))); }

        private static int clampSide(int value) { return Math.max(MIN_SIDE, Math.min(MAX_SIDE, value)); }
    }

    /**
     * @param target the ideal color for this surface
     * @param blocks the surface's mix, its base first; empty when no block passes the filter
     * @param shares percent of the surface for each block
     * @param counts blocks needed of each to cover {@code area}
     * @param complete false when fewer blocks than asked for fit a mix around the base
     */
    public record SurfacePlan(Surface surface, int target, List<Match> blocks, List<Integer> shares, int area,
            List<Integer> counts, boolean complete) {}

    /**
     * @param anchor the color the required blocks read as together, weighted by their counts
     * @param surfaces one plan per {@link Surface}, in declaration order
     */
    public record Result(int anchor, List<SurfacePlan> surfaces) {
        public SurfacePlan surface(Surface surface) { return surfaces.get(surface.ordinal()); }
    }

    private RoomPlan() {}

    /**
     * @param blocksPerSurface {@link #MIN_BLOCKS} to {@link #MAX_BLOCKS} blocks in each surface's mix
     * @param filter the pool, texture, mod and flag filters; each surface uses its own face instead of the filter's
     * @param skipped for each surface, how many of the closest bases to pass over, so a player can
     *     ask for the next suggestion; surfaces not named skip none
     */
    public static Result plan(SwatchIndex index, List<Required> required, Size size, Scheme scheme, int blocksPerSurface,
            Variation.Rules rules, SwatchFilter filter, Map<Surface, Integer> skipped) {
        if (required.size() > MAX_REQUIRED) throw new IllegalArgumentException("At most " + MAX_REQUIRED + " required blocks");
        if (blocksPerSurface < MIN_BLOCKS || blocksPerSurface > MAX_BLOCKS) {
            throw new IllegalArgumentException("A surface has " + MIN_BLOCKS + " to " + MAX_BLOCKS + " blocks");
        }
        int anchor = anchor(required);
        var used = new HashSet<String>();
        for (Required block : required) used.add(block.swatch().block());
        var surfaces = new ArrayList<SurfacePlan>();
        for (Surface surface : Surface.values()) {
            int target = target(anchor, surface, scheme);
            SwatchFilter faced = filter.withFace(surface.face());
            int skip = Math.max(0, skipped.getOrDefault(surface, 0));
            var bases = bases(index, target, faced, skip + 1, used);
            if (bases.isEmpty()) {
                surfaces.add(new SurfacePlan(surface, target, List.of(), List.of(), size.area(surface), List.of(), false));
                continue;
            }
            // Past the last candidate the suggestions start again.
            Match base = bases.get(skip % bases.size());
            List<Match> blocks = List.of(base);
            boolean complete = true;
            if (blocksPerSurface > 1) {
                var mix = mix(index, base, blocksPerSurface, rules, faced, used);
                var members = new ArrayList<>(mix.members());
                // The base's distance is from the surface's target, not from itself.
                members.set(0, base);
                blocks = List.copyOf(members);
                complete = mix.complete();
            }
            for (Match match : blocks) used.add(match.swatch().block());
            List<Integer> shares = Shares.starting(blocks.size());
            var counts = new ArrayList<Integer>();
            for (int count : WallPattern.shares(shares, size.area(surface))) counts.add(count);
            surfaces.add(new SurfacePlan(surface, target, blocks, shares, size.area(surface), List.copyOf(counts), complete));
        }
        return new Result(anchor, List.copyOf(surfaces));
    }

    /**
     * The closest blocks fit to cover a surface: ores, blocks with a front, machines and the like
     * are passed over, as they are for a mix, unless nothing else is near.
     */
    private static List<Match> bases(SwatchIndex index, int target, SwatchFilter faced, int wanted, Set<String> used) {
        var near = index.nearest(target, faced, wanted + BASE_SEARCH, used);
        var plain = near.stream().filter(match -> Collections.disjoint(match.swatch().traits(), Variation.KEEP_OUT)).limit(wanted).toList();
        return plain.isEmpty() ? near.stream().limit(wanted).toList() : plain;
    }

    /**
     * A mix around the base under the rules. When too few blocks fit, the rules are relaxed a step
     * at a time (any look, then a bold spread, then any material) so a surface gets its blocks
     * where the catalog has them at all. The fullest mix wins, the stricter one on a tie.
     */
    private static Variation.Result mix(SwatchIndex index, Match base, int count, Variation.Rules rules, SwatchFilter faced,
            Set<String> used) {
        var source = ColorChoice.block(base.swatch(), base.swatch().block());
        Variation.Rules anyLook = rules.withLook(Variation.Look.ANY);
        Variation.Rules bold = anyLook.withSpread(Variation.Spread.BOLD);
        Variation.Result best = null;
        for (Variation.Rules attempt : List.of(rules, anyLook, bold, bold.withMaterial(Variation.Material.ANY))) {
            var result = Variation.suggest(index, source, count, attempt, faced, used);
            if (best == null || result.members().size() > best.members().size()) best = result;
            if (best.complete()) break;
        }
        return best;
    }

    /** The color the required blocks read as together: their side faces averaged by count in linear light. */
    public static int anchor(List<Required> required) {
        if (required.isEmpty()) return EMPTY_ANCHOR;
        var accumulator = new ColorAccumulator();
        for (Required block : required) accumulator.add(block.swatch().color(Face.SIDES), block.count());
        return accumulator.rgb();
    }

    /**
     * The ideal color of a surface. Walls sit clearly lighter than dark required blocks and clearly
     * darker than light ones; the floor is darker than the walls and the ceiling lighter, the way
     * rooms usually read, and the floor also keeps away from the required blocks' lightness so
     * they do not sink into it.
     */
    public static int target(int anchor, Surface surface, Scheme scheme) {
        OkLab lab = ColorMath.toOkLab(anchor);
        double walls = lab.l() <= 0.62 ? Math.min(0.90, lab.l() + 0.22) : lab.l() - 0.24;
        double lightness = switch (surface) {
            case WALLS -> walls;
            case FLOOR -> Math.max(0.18, Math.min(walls - 0.18, lab.l() - 0.08));
            case CEILING -> Math.min(0.96, walls + 0.12);
        };
        double chroma = lab.chroma();
        double hue = lab.hue();
        switch (scheme) {
            case MATCHING -> chroma = switch (surface) {
                case WALLS -> Math.min(chroma * 0.6, 0.06);
                case FLOOR -> Math.min(chroma * 0.9, 0.09);
                case CEILING -> Math.min(chroma * 0.4, 0.04);
            };
            case CONTRAST -> {
                double strong = Math.min(Math.max(chroma, 0.04) * 0.8, 0.08);
                if (surface != Surface.FLOOR) hue += Math.PI;
                chroma = switch (surface) {
                    case WALLS -> strong;
                    case FLOOR -> Math.min(chroma * 0.9, 0.09);
                    case CEILING -> strong * 0.4;
                };
            }
            case NEUTRAL -> chroma = Math.min(chroma, 0.008);
        }
        return ColorMath.toRgb(OkLab.polar(lightness, chroma, hue));
    }

    /** Blocks used by the plan, surface by surface, without repeats. */
    public static List<String> blocks(Result result) {
        var seen = new HashSet<String>();
        var blocks = new ArrayList<String>();
        for (SurfacePlan surface : result.surfaces()) {
            for (Match match : surface.blocks()) if (seen.add(match.swatch().block())) blocks.add(match.swatch().block());
        }
        return List.copyOf(blocks);
    }
}
