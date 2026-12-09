package dev.observatory.palette;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The representative colors of one block, read from the textures of its default appearance.
 *
 * @param block registry ID such as {@code minecraft:oak_planks}
 * @param all every visible face, weighted by face area and opacity
 * @param top upward faces, or {@code all} when the model has none
 * @param sides horizontal faces, or {@code all} when the model has none
 */
public record BlockSwatch(String block, FaceColor all, FaceColor top, FaceColor sides, Set<Trait> traits) {
    public static final String VANILLA = "minecraft";

    /**
     * How otherwise equal blocks are ordered: infested blocks last, then vanilla blocks first, then
     * by block ID. Decorative mods add many blocks that reuse a vanilla texture, and infested blocks
     * copy their host's, so an exact tie should show the block every player has before its variants.
     */
    public static final Comparator<BlockSwatch> TIE_ORDER = Comparator
            .comparing((BlockSwatch swatch) -> swatch.has(Trait.INFESTED))
            .thenComparing(swatch -> !swatch.vanilla()).thenComparing(BlockSwatch::block);

    public enum Face { ALL, TOP, SIDES }

    /**
     * @param rgb the average color as {@code 0xRRGGBB}
     * @param variation how far the texture's pixels spread from that average; see
     *     {@link ColorAccumulator#variation()}
     * @param pattern how the texture is arranged; {@link TexturePattern#UNKNOWN} when not measured
     */
    public record FaceColor(int rgb, double variation, TexturePattern pattern) {
        public FaceColor {
            Objects.requireNonNull(pattern, "pattern");
        }

        /** A face whose pattern was not measured. */
        public FaceColor(int rgb, double variation) { this(rgb, variation, TexturePattern.UNKNOWN); }
    }

    public enum Trait {
        /** Opaque full cube, such as stone or planks. */
        FULL_BLOCK,
        /** Fills its whole cell, including see-through blocks such as glass and leaves. */
        CUBE,
        /** Has an item a player can hold and place; operator-only items such as command blocks don't count. */
        ITEM,
        /** Colored by the biome or another tint; shown with the game's default tint. */
        TINTED,
        /** Falls when unsupported, like sand and gravel. */
        FALLS,
        /** Gives off light. */
        LIGHT,
        /** Drawn by custom rendering; the color comes from its particle texture and may differ in the world. */
        APPROXIMATE,
        /** Tagged as an ore ({@code c:ores}). Left out of texture mixes, where its speckles read as noise. */
        ORE,
        /** Has a block entity, such as a chest, furnace, crafter or machine. */
        BLOCK_ENTITY,
        /** Faces a direction (a {@code facing} property), such as a piston, observer or glazed terracotta. */
        FACING,
        /** Hides a silverfish and looks exactly like its host block. */
        INFESTED,
        /** In the {@code mineable/pickaxe} tag; the tool traits stand in for a block's material. */
        PICKAXE,
        /** In the {@code mineable/axe} tag. */
        AXE,
        /** In the {@code mineable/shovel} tag. */
        SHOVEL,
        /** In the {@code mineable/hoe} tag. */
        HOE
    }

    /** The traits that name the tool a block is mined with. */
    public static final Set<Trait> TOOLS = Set.of(Trait.PICKAXE, Trait.AXE, Trait.SHOVEL, Trait.HOE);

    public BlockSwatch {
        Objects.requireNonNull(block, "block");
        Objects.requireNonNull(all, "all");
        Objects.requireNonNull(top, "top");
        Objects.requireNonNull(sides, "sides");
        traits = Set.copyOf(traits);
    }

    public FaceColor face(Face face) {
        return switch (face) {
            case ALL -> all;
            case TOP -> top;
            case SIDES -> sides;
        };
    }

    public int color(Face face) { return face(face).rgb(); }

    public boolean has(Trait trait) { return traits.contains(trait); }

    /** The tools this block is mined with: empty for blocks broken by hand or shears, such as wool or glass. */
    public Set<Trait> tools() {
        var tools = new HashSet<>(traits);
        tools.retainAll(TOOLS);
        return tools;
    }

    public String namespace() {
        int colon = block.indexOf(':');
        return colon < 0 ? VANILLA : block.substring(0, colon);
    }

    public boolean vanilla() { return VANILLA.equals(namespace()); }
}
