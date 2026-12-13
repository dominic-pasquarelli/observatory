package dev.observatory.palette.site;

/**
 * How a plan's blend changes across the site: the same everywhere, or growing from nothing at one
 * side of the box to the full blend at the other, so the style fades in across a floor or up a wall.
 */
public enum Ramp {
    EVEN("Even", null, false),
    EAST("Toward east", SiteBox.Axis.X, false),
    WEST("Toward west", SiteBox.Axis.X, true),
    UP("Upward", SiteBox.Axis.Y, false),
    DOWN("Downward", SiteBox.Axis.Y, true),
    SOUTH("Toward south", SiteBox.Axis.Z, false),
    NORTH("Toward north", SiteBox.Axis.Z, true);

    private final String label;
    private final SiteBox.Axis axis;
    private final boolean reversed;

    Ramp(String label, SiteBox.Axis axis, boolean reversed) {
        this.label = label;
        this.axis = axis;
        this.reversed = reversed;
    }

    public String label() { return label; }

    /** From 0 at the side the ramp starts on to 1 at the far side; 1 everywhere for {@link #EVEN}. */
    public double at(SiteBox box, int x, int y, int z) {
        if (axis == null) return 1;
        int size = box.size(axis);
        if (size <= 1) return 1;
        int offset = switch (axis) {
            case X -> x - box.minX();
            case Y -> y - box.minY();
            case Z -> z - box.minZ();
        };
        double t = offset / (double) (size - 1);
        return reversed ? 1 - t : t;
    }
}
