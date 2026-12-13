package dev.observatory.palette.site;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.jetbrains.annotations.Nullable;

/**
 * A style guide: a material for each role, and the rules that hand out roles. Saved by name as a
 * style pack, the same guide can style every part of a build, such as each deck and wall of a ship.
 *
 * @param trim how many blocks wide the trim along a surface's edges is, 0 for none
 * @param ring how far the accent around kept blocks reaches, 0 for none
 * @param preset the pattern laid over the field
 * @param scale the preset's square, stripe or brick size
 * @param swap true to turn the preset a quarter turn: stripes run the other way
 */
public record StyleGuide(String name, Map<Role, Material> materials, int trim, int ring, Preset preset, int scale, boolean swap) {
    public static final int MAX_TRIM = 4;
    public static final int MAX_RING = 4;
    public static final int MAX_NAME = 48;

    public StyleGuide {
        name = name == null || name.isBlank() ? "Style" : name.strip();
        if (name.length() > MAX_NAME) name = name.substring(0, MAX_NAME);
        var copy = new EnumMap<Role, Material>(Role.class);
        copy.putAll(materials);
        materials = Collections.unmodifiableMap(copy);
        trim = Math.clamp(trim, 0, MAX_TRIM);
        ring = Math.clamp(ring, 0, MAX_RING);
        Objects.requireNonNull(preset, "preset");
        scale = Math.clamp(scale, 1, Preset.MAX_SCALE);
    }

    /** A guide with no materials yet: one trim block and one ring, no preset. */
    public static StyleGuide empty(String name) { return new StyleGuide(name, Map.of(), 1, 1, Preset.NONE, 1, false); }

    /** The material for a role, following {@link Role#fallback()} when it has none; null when not even the base has one. */
    public @Nullable Material material(Role role) {
        for (Role r = role; r != null; r = r.fallback()) {
            Material material = materials.get(r);
            if (material != null) return material;
        }
        return null;
    }

    public StyleGuide withMaterial(Role role, @Nullable Material material) {
        var copy = new EnumMap<Role, Material>(Role.class);
        copy.putAll(materials);
        if (material == null) copy.remove(role);
        else copy.put(role, material);
        return new StyleGuide(name, copy, trim, ring, preset, scale, swap);
    }

    public StyleGuide withName(String value) { return new StyleGuide(value, materials, trim, ring, preset, scale, swap); }
    public StyleGuide withTrim(int value) { return new StyleGuide(name, materials, value, ring, preset, scale, swap); }
    public StyleGuide withRing(int value) { return new StyleGuide(name, materials, trim, value, preset, scale, swap); }
    public StyleGuide withPreset(Preset value) { return new StyleGuide(name, materials, trim, ring, value, scale, swap); }
    public StyleGuide withScale(int value) { return new StyleGuide(name, materials, trim, ring, preset, value, swap); }
    public StyleGuide withSwap(boolean value) { return new StyleGuide(name, materials, trim, ring, preset, scale, value); }
}
