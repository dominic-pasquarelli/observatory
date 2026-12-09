package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.Trait;
import java.util.Objects;

/**
 * Which blocks may be suggested and which of their faces to compare. Only blocks with an item are
 * ever suggested, because a player cannot place the others.
 *
 * @param namespace only blocks from this mod, such as {@code minecraft}; null for every mod
 */
public record SwatchFilter(Face face, Pool pool, Texture texture, String namespace) {
    /**
     * Highest face variation that still counts as an even texture. In vanilla 1.21.1, concrete,
     * terracotta, wool, stone, sand, smooth stone and andesite sit below it; oak planks, bricks,
     * polished andesite, cobblestone, logs and ores sit above it.
     */
    public static final double EVEN_VARIATION = 0.06;
    public static final SwatchFilter DEFAULT = new SwatchFilter(Face.ALL, Pool.FULL_BLOCKS, Texture.ANY, null);

    public enum Pool {
        /** Opaque full cubes. */
        FULL_BLOCKS,
        /** Anything that fills its cell, including glass and leaves. */
        CUBES,
        /** Any block with an item, including slabs, stairs, plants and decorations. */
        PLACEABLE
    }

    public enum Texture { ANY, EVEN }

    public SwatchFilter {
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(texture, "texture");
        if (namespace != null && namespace.isBlank()) namespace = null;
    }

    public SwatchFilter withFace(Face value) { return new SwatchFilter(value, pool, texture, namespace); }
    public SwatchFilter withPool(Pool value) { return new SwatchFilter(face, value, texture, namespace); }
    public SwatchFilter withTexture(Texture value) { return new SwatchFilter(face, pool, value, namespace); }
    public SwatchFilter withNamespace(String value) { return new SwatchFilter(face, pool, texture, value); }

    public boolean accepts(BlockSwatch swatch) {
        if (!swatch.has(Trait.ITEM)) return false;
        boolean shape = switch (pool) {
            case FULL_BLOCKS -> swatch.has(Trait.FULL_BLOCK);
            case CUBES -> swatch.has(Trait.CUBE) || swatch.has(Trait.FULL_BLOCK);
            case PLACEABLE -> true;
        };
        if (!shape) return false;
        if (texture == Texture.EVEN && swatch.face(face).variation() > EVEN_VARIATION) return false;
        return namespace == null || namespace.equals(swatch.namespace());
    }
}
