package dev.observatory.palette.site;

/**
 * The part a block plays in a site's style. A style guide gives each role a material; the plan's
 * rules decide which role each block takes, and painting can set it by hand.
 */
public enum Role {
    /** The main field of a surface. */
    BASE("Base"),
    /** The second color of a pattern preset, such as a checkerboard's other squares. */
    PATTERN("Pattern"),
    /** The edge of a surface, as many blocks wide as the guide's trim width. */
    TRIM("Trim"),
    /** A ring around kept blocks, such as a collar around a shaft through a floor. */
    ACCENT("Accent"),
    /** Only where painted by hand: inlays, lines, a ship's name. */
    DETAIL("Detail");

    private final String label;

    Role(String label) { this.label = label; }

    public String label() { return label; }

    /** The role whose material stands in when this one has none; null for {@link #BASE}. */
    public Role fallback() {
        return switch (this) {
            case BASE -> null;
            case PATTERN, TRIM -> BASE;
            case ACCENT -> TRIM;
            case DETAIL -> ACCENT;
        };
    }
}
