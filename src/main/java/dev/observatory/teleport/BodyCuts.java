package dev.observatory.teleport;

import java.util.TreeSet;

/**
 * Where across one block column a body's fit test can change its answer, as increasing fractions of
 * the block. Between two cuts the same blocks and entities overlap the body, so testing each piece's
 * middle is exact for full blocks, fluids and entity boxes.
 *
 * <p>Full blocks change the result where an edge of the body crosses a block boundary: at the
 * fractions {@code half} and {@code 1 - half} past each whole block. Each entity box adds the two
 * places a body edge meets it. Partial block shapes such as slabs and fences can change the result
 * anywhere; {@link #fine} adds quarters to bound that error. A crowd that would need more than
 * {@link #MAX_CUTS} falls back to sixteenths. Pure arithmetic: no game classes.
 */
public final class BodyCuts {
    public static final int MAX_CUTS = 15;
    private static final int CROWD_STRIPS = 16;
    private static final double CUT_EPSILON = 1.0E-6;

    private final TreeSet<Double> found = new TreeSet<>();

    /**
     * @param half half the body's width
     * @param fine whether to add quarters for partial block shapes nearby
     */
    public BodyCuts(double half, boolean fine) {
        if (fine) for (int i = 1; i < 4; i++) found.add(i / 4.0);
        add(half - Math.floor(half));
        add(-half - Math.floor(-half));
    }

    /**
     * Adds the cuts of an entity box {@code [min, max]} on this axis, for a body of half width
     * {@code half} in the column starting at {@code block}.
     */
    public BodyCuts box(double min, double max, double half, int block) {
        add(min - half - block);
        add(max + half - block);
        return this;
    }

    private void add(double fraction) {
        if (fraction > CUT_EPSILON && fraction < 1 - CUT_EPSILON) found.add(fraction);
    }

    public double[] toArray() {
        if (found.size() > MAX_CUTS) {
            var even = new double[CROWD_STRIPS - 1];
            for (int i = 1; i < CROWD_STRIPS; i++) even[i - 1] = (double) i / CROWD_STRIPS;
            return even;
        }
        return found.stream().mapToDouble(Double::doubleValue).toArray();
    }
}
