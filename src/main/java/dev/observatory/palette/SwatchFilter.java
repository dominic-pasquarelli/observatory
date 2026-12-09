package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.Trait;
import java.util.Objects;

/**
 * Which blocks may be suggested, how flagged blocks rank, and which of their faces to compare. Only
 * blocks with an item are ever suggested, because a player cannot place the others.
 *
 * @param namespace only blocks from this mod, such as {@code minecraft}; null for every mod
 * @param flags blocks the player marked as high effort
 * @param flagsOn false to suggest flagged blocks like any other, without forgetting the flags
 */
public record SwatchFilter(Face face, Pool pool, Texture texture, String namespace, EffortFlags flags, boolean flagsOn) {
    /**
     * Highest face variation that still counts as an even texture. In vanilla 1.21.1, concrete,
     * terracotta, wool, stone, sand, smooth stone and andesite sit below it; oak planks, bricks,
     * polished andesite, cobblestone, logs and ores sit above it.
     */
    public static final double EVEN_VARIATION = 0.06;
    public static final SwatchFilter DEFAULT = new SwatchFilter(Face.ALL, Pool.FULL_BLOCKS, Texture.ANY, null);
    /**
     * How much further away, as an OKLab distance (ΔE / 100), an avoided block ranks than it is. It
     * still appears when nothing unflagged is within about ΔE 10.
     */
    public static final double AVOID_PENALTY = 0.10;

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
        Objects.requireNonNull(flags, "flags");
        if (namespace != null && namespace.isBlank()) namespace = null;
    }

    /** A filter without effort flags. */
    public SwatchFilter(Face face, Pool pool, Texture texture, String namespace) {
        this(face, pool, texture, namespace, EffortFlags.NONE, true);
    }

    public SwatchFilter withFace(Face value) { return new SwatchFilter(value, pool, texture, namespace, flags, flagsOn); }
    public SwatchFilter withPool(Pool value) { return new SwatchFilter(face, value, texture, namespace, flags, flagsOn); }
    public SwatchFilter withTexture(Texture value) { return new SwatchFilter(face, pool, value, namespace, flags, flagsOn); }
    public SwatchFilter withNamespace(String value) { return new SwatchFilter(face, pool, texture, value, flags, flagsOn); }
    public SwatchFilter withFlags(EffortFlags value) { return new SwatchFilter(face, pool, texture, namespace, value, flagsOn); }
    public SwatchFilter withFlagsOn(boolean value) { return new SwatchFilter(face, pool, texture, namespace, flags, value); }

    /** The block's flag while flags are on; null otherwise. */
    public EffortFlags.Effort effort(BlockSwatch swatch) { return flagsOn ? flags.effort(swatch.block()) : null; }

    /** Added to a block's color distance when ranking it: {@link #AVOID_PENALTY} for avoided blocks. */
    public double penalty(BlockSwatch swatch) { return effort(swatch) == EffortFlags.Effort.AVOID ? AVOID_PENALTY : 0; }

    public boolean accepts(BlockSwatch swatch) {
        if (!swatch.has(Trait.ITEM) || effort(swatch) == EffortFlags.Effort.HIDE) return false;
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
