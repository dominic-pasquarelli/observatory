package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.neoforged.neoforge.common.Tags;

/**
 * Registry-driven catalogs for one dimension: every registered biome and structure, and the structure sets this
 * dimension's generator can place. Modded entries come from the same registries as vanilla ones, so nothing here
 * names a vanilla biome or structure. Built off the server thread from a {@link WorldgenView}; registries and tags are
 * read-only after a data load, as they are for Minecraft's own generation workers.
 */
final class SeedCatalog {
    /** Placement kinds that decide how candidates are found. */
    enum Kind {
        /** Vanilla random spread: one candidate per spacing cell. */
        RANDOM_SPREAD,
        /** Concentric rings, such as strongholds: positions computed once per world. */
        RINGS,
        /** Any other placement type, including modded subclasses: every chunk is asked. */
        SCANNED
    }

    record BiomeEntry(String id, String name, float temperature, float downfall, boolean precipitation, int water,
            Integer grass, Integer foliage, List<String> categories, boolean possible, boolean slimes) {}

    record StructureEntry(String id, String type, String step) {}

    record SetEntry(String id, String placement, Kind kind, int spacing, int separation, List<int[]> structures,
            Holder<StructureSet> holder) {}

    static final int UNKNOWN_BIOME = 0xFFFF;

    private static final List<Map.Entry<String, List<TagKey<Biome>>>> CATEGORIES = List.of(
            Map.entry("deep_ocean", List.of(BiomeTags.IS_DEEP_OCEAN, Tags.Biomes.IS_DEEP_OCEAN)),
            Map.entry("ocean", List.of(BiomeTags.IS_OCEAN, Tags.Biomes.IS_OCEAN)),
            Map.entry("river", List.of(BiomeTags.IS_RIVER, Tags.Biomes.IS_RIVER)),
            Map.entry("beach", List.of(BiomeTags.IS_BEACH, Tags.Biomes.IS_BEACH)),
            Map.entry("stony_shores", List.of(Tags.Biomes.IS_STONY_SHORES)),
            Map.entry("mushroom", List.of(Tags.Biomes.IS_MUSHROOM)),
            Map.entry("peak", List.of(Tags.Biomes.IS_MOUNTAIN_PEAK)),
            Map.entry("slope", List.of(Tags.Biomes.IS_MOUNTAIN_SLOPE)),
            Map.entry("mountain", List.of(BiomeTags.IS_MOUNTAIN, Tags.Biomes.IS_MOUNTAIN)),
            Map.entry("hill", List.of(BiomeTags.IS_HILL, Tags.Biomes.IS_HILL)),
            Map.entry("windswept", List.of(Tags.Biomes.IS_WINDSWEPT)),
            Map.entry("badlands", List.of(BiomeTags.IS_BADLANDS, Tags.Biomes.IS_BADLANDS)),
            Map.entry("desert", List.of(Tags.Biomes.IS_DESERT)),
            Map.entry("savanna", List.of(BiomeTags.IS_SAVANNA, Tags.Biomes.IS_SAVANNA)),
            Map.entry("jungle", List.of(BiomeTags.IS_JUNGLE, Tags.Biomes.IS_JUNGLE)),
            Map.entry("swamp", List.of(Tags.Biomes.IS_SWAMP)),
            Map.entry("taiga", List.of(BiomeTags.IS_TAIGA, Tags.Biomes.IS_TAIGA)),
            Map.entry("birch", List.of(Tags.Biomes.IS_BIRCH_FOREST)),
            Map.entry("flower", List.of(Tags.Biomes.IS_FLOWER_FOREST)),
            Map.entry("forest", List.of(BiomeTags.IS_FOREST, Tags.Biomes.IS_FOREST)),
            Map.entry("plains", List.of(Tags.Biomes.IS_PLAINS)),
            Map.entry("snowy", List.of(Tags.Biomes.IS_SNOWY, Tags.Biomes.IS_ICY)),
            Map.entry("spooky", List.of(Tags.Biomes.IS_SPOOKY, Tags.Biomes.IS_DEAD)),
            Map.entry("magical", List.of(Tags.Biomes.IS_MAGICAL)),
            Map.entry("lush", List.of(Tags.Biomes.IS_LUSH)),
            Map.entry("underground", List.of(Tags.Biomes.IS_UNDERGROUND, Tags.Biomes.IS_CAVE)),
            Map.entry("nether", List.of(BiomeTags.IS_NETHER)),
            Map.entry("end", List.of(BiomeTags.IS_END)));

    final List<BiomeEntry> biomes;
    final List<StructureEntry> structures;
    final List<SetEntry> sets;
    private final IdentityHashMap<Biome, Integer> biomeIndex = new IdentityHashMap<>();
    private final IdentityHashMap<Structure, Integer> structureIndex = new IdentityHashMap<>();
    final Map<String, Integer> structureIds;
    /** Whether any biome this dimension can generate lists slimes among its monsters. */
    final boolean slimeBiomes;

    SeedCatalog(WorldgenView view) {
        var biomeRegistry = view.registries().registryOrThrow(Registries.BIOME);
        Set<Biome> possible = view.biomeSource().possibleBiomes().stream().map(Holder::value)
                .collect(Collectors.toCollection(() -> java.util.Collections.newSetFromMap(new IdentityHashMap<>())));
        var biomeHolders = new ArrayList<>(biomeRegistry.holders().toList());
        biomeHolders.sort(Comparator.comparing(holder -> holder.key().location().toString()));
        var biomeList = new ArrayList<BiomeEntry>(biomeHolders.size());
        boolean anySlimes = false;
        for (var holder : biomeHolders) {
            if (biomeList.size() >= UNKNOWN_BIOME) break;
            biomeIndex.put(holder.value(), biomeList.size());
            boolean inDimension = possible.contains(holder.value());
            boolean slimes = spawnsSlimes(holder.value());
            anySlimes |= inDimension && slimes;
            biomeList.add(biome(holder, inDimension, slimes));
        }
        biomes = List.copyOf(biomeList);
        slimeBiomes = anySlimes;

        var structureRegistry = view.registries().registryOrThrow(Registries.STRUCTURE);
        var structureHolders = new ArrayList<>(structureRegistry.holders().toList());
        structureHolders.sort(Comparator.comparing(holder -> holder.key().location().toString()));
        var structureList = new ArrayList<StructureEntry>(structureHolders.size());
        var ids = new java.util.HashMap<String, Integer>();
        for (var holder : structureHolders) {
            String id = holder.key().location().toString();
            var structure = holder.value();
            structureIndex.put(structure, structureList.size());
            ids.put(id, structureList.size());
            var type = BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type());
            structureList.add(new StructureEntry(id, type == null ? "unknown" : type.toString(),
                    structure.step().getSerializedName()));
        }
        structures = List.copyOf(structureList);
        structureIds = Map.copyOf(ids);

        var setList = new ArrayList<SetEntry>();
        for (var holder : view.structureState().possibleStructureSets()) {
            var set = holder.value();
            var placement = set.placement();
            var placementType = BuiltInRegistries.STRUCTURE_PLACEMENT.getKey(placement.type());
            Kind kind;
            int spacing = 0;
            int separation = 0;
            if (placement.getClass() == RandomSpreadStructurePlacement.class) {
                var spread = (RandomSpreadStructurePlacement) placement;
                kind = Kind.RANDOM_SPREAD;
                spacing = spread.spacing();
                separation = spread.separation();
            } else if (placement.getClass() == ConcentricRingsStructurePlacement.class) {
                kind = Kind.RINGS;
            } else {
                kind = Kind.SCANNED;
                if (placement instanceof RandomSpreadStructurePlacement spread) {
                    spacing = spread.spacing();
                    separation = spread.separation();
                }
            }
            var entries = new ArrayList<int[]>();
            for (var entry : set.structures()) {
                Integer index = structureIndex.get(entry.structure().value());
                if (index != null) entries.add(new int[]{index, entry.weight()});
            }
            String id = holder.unwrapKey().map(key -> key.location().toString()).orElse("inline:" + setList.size());
            setList.add(new SetEntry(id, placementType == null ? "unknown" : placementType.toString(), kind, spacing,
                    separation, List.copyOf(entries), holder));
        }
        sets = List.copyOf(setList);
    }

    int biomeIndex(Holder<Biome> biome) { return biomeIndex(biome.value()); }

    int biomeIndex(Biome biome) {
        Integer index = biomeIndex.get(biome);
        return index == null ? UNKNOWN_BIOME : index;
    }

    int structureIndex(Structure structure) {
        Integer index = structureIndex.get(structure);
        return index == null ? -1 : index;
    }

    private static BiomeEntry biome(Holder.Reference<Biome> holder, boolean possible, boolean slimes) {
        ResourceLocation id = holder.key().location();
        Biome biome = holder.value();
        var climate = biome.getModifiedClimateSettings();
        var effects = biome.getModifiedSpecialEffects();
        var categories = new ArrayList<String>();
        for (var category : CATEGORIES) {
            for (var tag : category.getValue()) {
                if (holder.is(tag)) {
                    categories.add(category.getKey());
                    break;
                }
            }
        }
        return new BiomeEntry(id.toString(), name("biome", id), climate.temperature(), climate.downfall(),
                climate.hasPrecipitation(), effects.getWaterColor(), effects.getGrassColorOverride().orElse(null),
                effects.getFoliageColorOverride().orElse(null), List.copyOf(categories), possible, slimes);
    }

    private static boolean spawnsSlimes(Biome biome) {
        for (var spawn : biome.getMobSettings().getMobs(MobCategory.MONSTER).unwrap()) {
            if (spawn.type == EntityType.SLIME) return true;
        }
        return false;
    }

    /** The translated name when the server knows one, otherwise the registry path in words. */
    static String name(String kind, ResourceLocation id) {
        String fallback = words(id.getPath());
        try {
            return Language.getInstance().getOrDefault(kind + "." + id.getNamespace() + "." + id.getPath().replace('/', '.'),
                    fallback);
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    static String words(String path) {
        int slash = path.lastIndexOf('/');
        String text = (slash >= 0 ? path.substring(slash + 1) : path).replace('_', ' ').strip();
        if (text.isEmpty()) return path;
        return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }
}
