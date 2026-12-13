package dev.observatory.palette;

/**
 * Which entry of a build plan belongs at a block in the world. Build mode asks only this, so a mix,
 * a gradient and a site plan are built the same way. The answer depends only on the block's
 * coordinates, so blocks can be placed in any order and a build can be continued later.
 */
public interface BlockPattern {
    /** How many entries the pattern chooses between. */
    int entries();

    /**
     * The entry for the block at these coordinates, or -1 when the pattern wants nothing there: a
     * gradient without a span, or a spot a site plan leaves alone.
     */
    int at(int x, int y, int z);

    /** False while the pattern can't answer anywhere yet, as for a gradient whose start is not set. */
    boolean ready();

    /** True for a gradient, whose span build mode lets the player set. */
    default boolean gradient() { return false; }

    /**
     * True when the pattern names exactly which blocks to redo, as a site plan does, so instant
     * replace refills a broken block only where the pattern wants one.
     */
    default boolean bounded() { return false; }
}
