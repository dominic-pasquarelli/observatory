package dev.observatory.palette;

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
    public enum Face { ALL, TOP, SIDES }

    /**
     * @param rgb the average color as {@code 0xRRGGBB}
     * @param variation how far the texture's pixels spread from that average; see
     *     {@link ColorAccumulator#variation()}
     */
    public record FaceColor(int rgb, double variation) {}

    public enum Trait {
        /** Opaque full cube, such as stone or planks. */
        FULL_BLOCK,
        /** Fills its whole cell, including see-through blocks such as glass and leaves. */
        CUBE,
        /** Has an item, so a player can hold and place it. */
        ITEM,
        /** Colored by the biome or another tint; shown with the game's default tint. */
        TINTED,
        /** Falls when unsupported, like sand and gravel. */
        FALLS,
        /** Gives off light. */
        LIGHT,
        /** Drawn by custom rendering; the color comes from its particle texture and may differ in the world. */
        APPROXIMATE
    }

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

    public String namespace() {
        int colon = block.indexOf(':');
        return colon < 0 ? "minecraft" : block.substring(0, colon);
    }
}
