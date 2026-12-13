package dev.observatory.palette.site;

/**
 * A common pattern laid over a surface's field: which blocks take {@link Role#PATTERN} instead of
 * {@link Role#BASE}. {@code u} and {@code v} count blocks across the surface from the site's corner;
 * {@code scale} is the size of one square, stripe or brick.
 */
public enum Preset {
    NONE("Plain"),
    CHECKER("Checker"),
    STRIPES("Stripes"),
    DIAGONAL("Diagonal"),
    GRID("Grid"),
    BRICK("Brick"),
    HERRINGBONE("Herringbone");

    public static final int MAX_SCALE = 8;

    private final String label;

    Preset(String label) { this.label = label; }

    public String label() { return label; }

    /** True where the pattern's second color goes. */
    public boolean alternate(int u, int v, int scale) {
        int s = Math.max(1, Math.min(MAX_SCALE, scale));
        return switch (this) {
            case NONE -> false;
            case CHECKER -> ((Math.floorDiv(u, s) + Math.floorDiv(v, s)) & 1) == 1;
            case STRIPES -> (Math.floorDiv(u, s) & 1) == 1;
            case DIAGONAL -> (Math.floorDiv(u + v, s) & 1) == 1;
            // Lines one block wide around squares of s by s.
            case GRID -> Math.floorMod(u, s + 1) == s || Math.floorMod(v, s + 1) == s;
            case BRICK -> {
                // Running bond: bricks 2s long and s tall, each row shifted by half a brick.
                int row = Math.floorDiv(v, s);
                int brick = Math.floorDiv(u + (row & 1) * s, 2 * s);
                yield ((brick + row) & 1) == 1;
            }
            case HERRINGBONE -> {
                // Planks 2s long and s wide, laid alternately along u and v in a stepped zigzag.
                int band = Math.floorMod(u - v, 4 * s);
                yield band >= 2 * s;
            }
        };
    }
}
