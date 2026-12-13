package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionData.WorldLayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;

/** Item icons that stand for tabs, layers, goals and mobs in the panel. */
final class PanelIcons {
    private PanelIcons() {}

    static ItemStack mob(String type, NearbyCategory fallback) {
        if (type.equals("minecraft:villager")) return new ItemStack(Items.EMERALD);
        if (type.equals("minecraft:horse")) return new ItemStack(Items.SADDLE);
        ResourceLocation id = ResourceLocation.tryParse(type);
        var entityType = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        var egg = entityType == null ? null : SpawnEggItem.byId(entityType);
        return egg != null ? new ItemStack(egg) : category(fallback);
    }

    static ItemStack category(NearbyCategory category) {
        return new ItemStack(switch (category) {
            case VILLAGER -> Items.EMERALD;
            case LIVESTOCK -> Items.WHEAT;
            case HOSTILE -> Items.ROTTEN_FLESH;
            default -> Items.COMPASS;
        });
    }

    static Item tab(Tab tab) {
        return switch (tab) {
            case NEARBY -> Items.SPYGLASS;
            case INSPECTOR -> Items.BOOK;
            case OVERLAYS -> Items.GLOW_INK_SAC;
            case WORLD -> Items.MAP;
            case ROUTES -> Items.COMPASS;
            case ENCLOSURE -> Items.OAK_FENCE;
            case PALETTE -> Items.PAINTING;
            case SITE -> Items.SCAFFOLDING;
            case BEES -> Items.BEEHIVE;
            case VILLAGE -> Items.BELL;
        };
    }

    static Item worldLayer(WorldLayer layer) {
        return switch (layer) {
            case HOSTILE_SPAWN -> Items.ROTTEN_FLESH;
            case BLOCK_LIGHT -> Items.TORCH;
            case SKY_LIGHT -> Items.DAYLIGHT_DETECTOR;
            case CHUNKS -> Items.GRASS_BLOCK;
            case SLIME_CHUNKS -> Items.SLIME_BALL;
            case GOLEM_SPAWN -> Items.IRON_INGOT;
            case GUARDIAN_SPAWN -> Items.PRISMARINE_SHARD;
            case PILLAGER_SPAWN -> Items.CROSSBOW;
            case PASSIVE_SPAWN -> Items.WHEAT;
            case SPAWNER -> Items.SPAWNER;
            case STRUCTURES -> Items.CHISELED_STONE_BRICKS;
            case NONE -> Items.MAP;
        };
    }

    static Item goal(HorsePairing.Goal goal) {
        return switch (goal) {
            case BALANCED -> Items.GOLDEN_CARROT;
            case HEALTH -> Items.GOLDEN_APPLE;
            case SPEED -> Items.SUGAR;
            case JUMP -> Items.RABBIT_FOOT;
        };
    }
}
