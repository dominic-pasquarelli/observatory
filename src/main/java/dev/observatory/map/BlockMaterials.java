package dev.observatory.map;

import java.util.Comparator;
import java.util.StringJoiner;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** Identifies a block state without depending on either client classes or numeric registry IDs. */
public final class BlockMaterials {
    private BlockMaterials() {}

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
