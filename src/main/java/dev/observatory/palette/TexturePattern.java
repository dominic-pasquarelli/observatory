package dev.observatory.palette;

/**
 * How a texture looks apart from its average color: how much it varies, how fine its detail is, and
 * whether it is arranged in rows, columns, diagonals or larger shapes. Two textures with close
 * patterns read as the same material in a wall even when their colors differ slightly; plain stone
 * and striped or gridded stone do not. Measured by {@link PatternSampler} on a grid of at most
 * {@link PatternSampler#GRID} cells, in OKLab lightness (0 to 1) unless noted.
 *
 * @param contrast spread of the cells' lightness
 * @param chroma spread of the cells' hue and saturation, such as moss on grey stone
 * @param detail mean lightness step between neighboring cells: high for fine grain such as gravel
 * @param rows spread of the rows' average lightness: high for planks and courses of bricks
 * @param columns spread of the columns' average lightness: high for log bark and vertical boards
 * @param diagonals spread along the stronger diagonal: high for diagonal stripes and herringbone
 * @param coarse spread of quarter-size blocks' lightness: high for large shapes such as carvings,
 *     tiles and bricks, low for even noise such as stone
 */
public record TexturePattern(double contrast, double chroma, double detail, double rows, double columns,
        double diagonals, double coarse) {
    /** A pattern that could not be measured; it counts as alike to every other pattern. */
    public static final TexturePattern UNKNOWN = new TexturePattern(Double.NaN, Double.NaN, Double.NaN, Double.NaN,
            Double.NaN, Double.NaN, Double.NaN);

    /**
     * The largest {@link #distance} at which two patterns count as alike. Measured on vanilla,
     * Chipped and Rechiseled 1.21.1 textures: stone is within it of andesite (0.037), Chipped's
     * sanded andesite and cobbled stone; it is further from polished tuff's tiles and a mossy carving
     * (both 0.060, which joined stone mixes at an earlier 0.06), stone bricks (0.100) and cobblestone
     * (0.110). Most textures between 0.055 and 0.06 of a plain base are tiles, scales or carvings.
     */
    public static final double ALIKE = 0.055;

    /** Arrangement (rows, columns, diagonals, coarse shapes) counts this many times as much as texture. */
    static final double ARRANGEMENT_WEIGHT = 2;

    public boolean known() { return !Double.isNaN(contrast); }

    /** Weighted distance between two patterns; NaN when either is unknown. */
    public double distance(TexturePattern other) {
        if (!known() || !other.known()) return Double.NaN;
        double sum = square(contrast - other.contrast) + square(chroma - other.chroma) + square(detail - other.detail)
                + square(ARRANGEMENT_WEIGHT * (rows - other.rows)) + square(ARRANGEMENT_WEIGHT * (columns - other.columns))
                + square(ARRANGEMENT_WEIGHT * (diagonals - other.diagonals))
                + square(ARRANGEMENT_WEIGHT * (coarse - other.coarse));
        return Math.sqrt(sum);
    }

    /** True when the patterns are within {@link #ALIKE}, or either could not be measured. */
    public boolean alike(TexturePattern other) {
        double distance = distance(other);
        return Double.isNaN(distance) || distance <= ALIKE;
    }

    private static double square(double value) { return value * value; }

    /** A weighted average of patterns, such as the faces of one block weighted by their area. */
    public static final class Accumulator {
        private double weight, contrast, chroma, detail, rows, columns, diagonals, coarse;

        public void add(TexturePattern pattern, double weight) {
            if (!pattern.known() || !(weight > 0)) return;
            this.weight += weight;
            contrast += pattern.contrast * weight;
            chroma += pattern.chroma * weight;
            detail += pattern.detail * weight;
            rows += pattern.rows * weight;
            columns += pattern.columns * weight;
            diagonals += pattern.diagonals * weight;
            coarse += pattern.coarse * weight;
        }

        public TexturePattern pattern() {
            if (weight <= 0) return UNKNOWN;
            return new TexturePattern(contrast / weight, chroma / weight, detail / weight, rows / weight,
                    columns / weight, diagonals / weight, coarse / weight);
        }
    }
}
