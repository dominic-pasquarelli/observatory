package dev.observatory.palette.site;

import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.GradientSpan;
import dev.observatory.palette.WallPattern.Style;
import java.util.List;
import java.util.Objects;

/**
 * What a role is made of: one block, a texture mix, or a gradient across the site. Each becomes a
 * {@link BuildPlan} for a site's box, whose pattern says which of its blocks goes at each position,
 * so a mix shows the same patches here as in Variation and when built by hand.
 */
public sealed interface Material permits Material.Single, Material.Mix, Material.Gradient {
    /** The blocks the material can use. */
    List<Entry> entries();

    /** The material laid out over {@code box}. */
    BuildPlan plan(SiteBox box);

    /** A short description, such as "Mix of 4" or "Oak Planks". */
    String describe();

    /** One block everywhere. */
    record Single(Entry block) implements Material {
        public Single { Objects.requireNonNull(block, "block"); }

        @Override public List<Entry> entries() { return List.of(block); }

        @Override public BuildPlan plan(SiteBox box) {
            return BuildPlan.mix(block.block(), List.of(block), List.of(100), Style.SCATTER, 0, 0);
        }

        @Override public String describe() { return block.block(); }
    }

    /**
     * A texture mix as Variation makes it.
     *
     * @param shares each block's percent
     * @param style {@link Style#PATCHES}, {@link Style#FADE} or {@link Style#SCATTER}
     */
    record Mix(List<Entry> entries, List<Integer> shares, Style style, long seed, double fade) implements Material {
        public Mix {
            entries = List.copyOf(entries);
            shares = List.copyOf(shares);
            Objects.requireNonNull(style, "style");
            if (entries.isEmpty() || entries.size() != shares.size()) throw new IllegalArgumentException("One share per block");
            if (style == Style.BANDS || style == Style.BLEND) throw new IllegalArgumentException("A mix cannot use " + style);
        }

        @Override public BuildPlan plan(SiteBox box) { return BuildPlan.mix("Mix", entries, shares, style, seed, fade); }

        @Override public String describe() { return "Mix of " + entries.size(); }
    }

    /**
     * A gradient laid across the whole site along one axis, its first step at the low side, or at
     * the high side when {@code reversed}.
     *
     * @param style {@link Style#BANDS} or {@link Style#BLEND}
     */
    record Gradient(List<Entry> steps, Style style, long seed, SiteBox.Axis axis, boolean reversed) implements Material {
        public Gradient {
            steps = List.copyOf(steps);
            Objects.requireNonNull(style, "style");
            Objects.requireNonNull(axis, "axis");
            if (steps.isEmpty()) throw new IllegalArgumentException("A gradient needs a step");
            if (style != Style.BANDS && style != Style.BLEND) throw new IllegalArgumentException("A gradient cannot use " + style);
        }

        @Override public List<Entry> entries() { return steps; }

        @Override public BuildPlan plan(SiteBox box) {
            var low = new GradientSpan.Point(box.minX(), box.minY(), box.minZ());
            var high = switch (axis) {
                case X -> new GradientSpan.Point(box.maxX(), box.minY(), box.minZ());
                case Y -> new GradientSpan.Point(box.minX(), box.maxY(), box.minZ());
                case Z -> new GradientSpan.Point(box.minX(), box.minY(), box.maxZ());
            };
            GradientSpan span = low.equals(high) ? new GradientSpan.Thickness(low, GradientSpan.Direction.UP, 1)
                    : reversed ? new GradientSpan.Ends(high, low) : new GradientSpan.Ends(low, high);
            return BuildPlan.gradient("Gradient", steps, style, seed, span);
        }

        @Override public String describe() { return "Gradient of " + steps.size() + " along " + axis; }
    }
}
