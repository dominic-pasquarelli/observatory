package dev.observatory.map;

import java.util.Comparator;
import java.util.Set;
import java.util.StringJoiner;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** Identifies a block state without depending on either client classes or numeric registry IDs. */
public final class BlockMaterials {
    static final String INDUSTRIAL_ARCHITECTURE = "i_architecture";
    private static final Set<ResourceLocation> MODELED_BLOCKS = Set.of(
            ResourceLocation.withDefaultNamespace("lily_pad"),
            ResourceLocation.fromNamespaceAndPath("create", "water_wheel"),
            ResourceLocation.fromNamespaceAndPath("create", "large_water_wheel"),
            ResourceLocation.fromNamespaceAndPath("create", "fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "glass_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "encased_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "smart_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "wooden_propeller"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "andesite_propeller"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "smart_propeller"));

    private BlockMaterials() {}

    public static boolean hasPreviewModel(BlockState state) {
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return MODELED_BLOCKS.contains(id) || id.getNamespace().equals(INDUSTRIAL_ARCHITECTURE)
                && !state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    static boolean hasPreviewModel(String stateKey) {
        int properties = stateKey.indexOf('[');
        var id = ResourceLocation.tryParse(properties < 0 ? stateKey : stateKey.substring(0, properties));
        return id != null && (MODELED_BLOCKS.contains(id) || id.getNamespace().equals(INDUSTRIAL_ARCHITECTURE));
    }

    public static String key(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (state.getValues().isEmpty()) return id;
        var result = new StringJoiner(",", id + "[", "]");
        state.getProperties().stream().sorted(Comparator.comparing(Property::getName))
                .forEach(property -> result.add(property.getName() + "=" + value(state, property)));
        return result.toString();
    }

    private static <T extends Comparable<T>> String value(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
