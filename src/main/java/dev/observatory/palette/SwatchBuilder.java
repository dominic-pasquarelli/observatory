package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.FaceColor;
import dev.observatory.palette.BlockSwatch.Trait;
import java.util.Set;

/** Combines a block's textured faces into one {@link BlockSwatch}. */
public final class SwatchBuilder {
    public enum Side { UP, DOWN, HORIZONTAL }

    private final ColorAccumulator all = new ColorAccumulator();
    private final ColorAccumulator top = new ColorAccumulator();
    private final ColorAccumulator sides = new ColorAccumulator();

    /**
     * Adds one face. Its weight is its area times its opaque fraction, so a mostly transparent
     * overlay on top of a full face counts for only the part it paints.
     *
     * @param area the face's area in any consistent unit, such as square blocks
     */
    public void add(Side side, SpriteSampler.Sample sample, double area) {
        if (sample.samples() == 0 || !(area > 0)) return;
        double scale = area / sample.samples();
        all.addAll(sample.color(), scale);
        if (side == Side.UP) top.addAll(sample.color(), scale);
        else if (side == Side.HORIZONTAL) sides.addAll(sample.color(), scale);
    }

    public boolean isEmpty() { return all.isEmpty(); }

    /** Returns null when no face had an opaque pixel. */
    public BlockSwatch build(String block, Set<Trait> traits) {
        if (all.isEmpty()) return null;
        var whole = face(all);
        return new BlockSwatch(block, whole, top.isEmpty() ? whole : face(top), sides.isEmpty() ? whole : face(sides), traits);
    }

    private static FaceColor face(ColorAccumulator color) { return new FaceColor(color.rgb(), color.variation()); }
}
