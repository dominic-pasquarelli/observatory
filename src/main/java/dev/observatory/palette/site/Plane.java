package dev.observatory.palette.site;

/**
 * Which way a site's surfaces face, for the rules that work across a surface: trim along its
 * edges and pattern presets. A floor or ceiling lies flat; a wall stands along X or along Z.
 */
public enum Plane {
    AUTO("Auto"),
    FLOOR("Floor"),
    WALL_X("Wall along X"),
    WALL_Z("Wall along Z");

    private final String label;

    Plane(String label) { this.label = label; }

    public String label() { return label; }

    /** The axis that points out of the surface; AUTO takes the box's thinnest side. */
    public SiteBox.Axis normal(SiteBox box) {
        return switch (this) {
            case AUTO -> box.thinnest();
            case FLOOR -> SiteBox.Axis.Y;
            case WALL_X -> SiteBox.Axis.Z;
            case WALL_Z -> SiteBox.Axis.X;
        };
    }

    /** Across-the-surface coordinate u, counted from the box's corner. */
    public static int u(SiteBox.Axis normal, SiteBox box, int x, int y, int z) {
        return normal == SiteBox.Axis.X ? z - box.minZ() : x - box.minX();
    }

    /** Across-the-surface coordinate v, counted from the box's corner. */
    public static int v(SiteBox.Axis normal, SiteBox box, int x, int y, int z) {
        return normal == SiteBox.Axis.Y ? z - box.minZ() : y - box.minY();
    }
}
