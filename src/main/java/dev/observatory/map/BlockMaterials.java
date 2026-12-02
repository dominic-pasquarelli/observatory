package dev.observatory.map;

import java.util.Comparator;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** Identifies a block state without depending on either client classes or numeric registry IDs. */
public final class BlockMaterials {
    static final String INDUSTRIAL_ARCHITECTURE = "i_architecture";
    static final String WATER_SURFACE = "minecraft:water[level=0]";
    private static final Set<String> VANILLA_PLANT_MODELS = Set.of(
            "vine", "short_grass", "tall_grass", "fern", "large_fern",
            "cave_vines", "cave_vines_plant", "weeping_vines", "weeping_vines_plant",
            "twisting_vines", "twisting_vines_plant");
    private static final Set<ResourceLocation> MODELED_BLOCKS = Set.of(
            ResourceLocation.withDefaultNamespace("lily_pad"),
            ResourceLocation.withDefaultNamespace("kelp"),
            ResourceLocation.withDefaultNamespace("kelp_plant"),
            ResourceLocation.fromNamespaceAndPath("create", "water_wheel"),
            ResourceLocation.fromNamespaceAndPath("create", "large_water_wheel"),
            ResourceLocation.fromNamespaceAndPath("create", "mechanical_pump"),
            ResourceLocation.fromNamespaceAndPath("create", "fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "glass_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "encased_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("create", "smart_fluid_pipe"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "wooden_propeller"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "andesite_propeller"),
            ResourceLocation.fromNamespaceAndPath("aeronautics", "smart_propeller"));

    // Block states are interned for the game's lifetime, so these caches are bounded by the block registry.
    private static final ConcurrentHashMap<BlockState, String> KEYS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BlockState, Boolean> STATE_MODELS = new ConcurrentHashMap<>();
    // Keys can come from saved tiles, so this cache stops growing at a fixed size.
    private static final int MAX_CACHED_KEY_MODELS = 16_384;
    private static final ConcurrentHashMap<String, Boolean> KEY_MODELS = new ConcurrentHashMap<>();

    private BlockMaterials() {}

    public static boolean hasPreviewModel(BlockState state) {
        return STATE_MODELS.computeIfAbsent(state, BlockMaterials::computeHasPreviewModel);
    }

    private static boolean computeHasPreviewModel(BlockState state) {
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return listedModel(id) || id.getNamespace().equals(INDUSTRIAL_ARCHITECTURE)
                && !state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    static boolean hasPreviewModel(String stateKey) {
        var cached = KEY_MODELS.get(stateKey);
        if (cached != null) return cached;
        boolean modeled = computeHasPreviewModel(stateKey);
        if (KEY_MODELS.size() < MAX_CACHED_KEY_MODELS) KEY_MODELS.put(stateKey, modeled);
        return modeled;
    }

    private static boolean computeHasPreviewModel(String stateKey) {
        int properties = stateKey.indexOf('[');
        var id = ResourceLocation.tryParse(properties < 0 ? stateKey : stateKey.substring(0, properties));
        return id != null && (listedModel(id) || id.getNamespace().equals(INDUSTRIAL_ARCHITECTURE));
    }

    private static boolean listedModel(ResourceLocation id) {
        String path = id.getPath();
        return MODELED_BLOCKS.contains(id) || id.getNamespace().equals("minecraft") && VANILLA_PLANT_MODELS.contains(path)
                || path.equals("ladder") || path.endsWith("_ladder")
                || path.equals("torch") || path.endsWith("_torch")
                || path.endsWith("_fence") || path.endsWith("_fence_gate");
    }

    static boolean sharesWaterCell(String key) {
        int properties = key.indexOf('[');
        String block = properties < 0 ? key : key.substring(0, properties);
        if (block.equals("minecraft:kelp") || block.equals("minecraft:kelp_plant")) return true;
        return properties >= 0 && hasPreviewModel(key) && (key.contains("[waterlogged=true,")
                || key.contains(",waterlogged=true,") || key.endsWith("[waterlogged=true]")
                || key.endsWith(",waterlogged=true]"));
    }

    /** The canonical {@code namespace:path[name=value,...]} key, with properties sorted by name. */
    public static String key(BlockState state) {
        return KEYS.computeIfAbsent(state, BlockMaterials::computeKey);
    }

    private static String computeKey(BlockState state) {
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
