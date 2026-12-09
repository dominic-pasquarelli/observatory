package dev.observatory.palette;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Blocks a player marked as high effort to build with. {@link Effort#AVOID avoided} blocks rank
 * lower in every suggestion and join a mix only when nothing else fits; {@link Effort#HIDE hidden}
 * blocks are never suggested. Finding a block by name still lists it, so a flag can be changed.
 *
 * @param blocks block ID to flag, sorted by ID
 */
public record EffortFlags(Map<String, Effort> blocks) {
    public enum Effort { AVOID, HIDE }

    /** More flags than this are not kept, so a damaged file cannot grow without bound. */
    public static final int MAX_BLOCKS = 4096;
    public static final EffortFlags NONE = new EffortFlags(Map.of());

    /**
     * The flags a profile starts with: vanilla blocks that cost rare materials are avoided, and blocks
     * a Survival player cannot obtain are hidden. Modded blocks are never flagged by default.
     */
    public static final EffortFlags STARTER;

    static {
        var starter = new TreeMap<String, Effort>();
        for (String block : new String[] {"diamond_block", "emerald_block", "netherite_block", "gold_block",
                "raw_gold_block", "ancient_debris", "beacon", "conduit", "sponge", "wet_sponge", "dragon_egg",
                "lodestone", "respawn_anchor", "gilded_blackstone", "heavy_core", "shulker_box"}) {
            starter.put(BlockSwatch.VANILLA + ":" + block, Effort.AVOID);
        }
        for (String color : new String[] {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
                "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"}) {
            starter.put(BlockSwatch.VANILLA + ":" + color + "_shulker_box", Effort.AVOID);
        }
        for (String block : new String[] {"bedrock", "budding_amethyst", "reinforced_deepslate", "end_portal_frame",
                "spawner", "trial_spawner", "vault", "infested_stone", "infested_cobblestone", "infested_stone_bricks",
                "infested_mossy_stone_bricks", "infested_cracked_stone_bricks", "infested_chiseled_stone_bricks",
                "infested_deepslate"}) {
            starter.put(BlockSwatch.VANILLA + ":" + block, Effort.HIDE);
        }
        STARTER = new EffortFlags(starter);
    }

    public EffortFlags {
        var sorted = new TreeMap<String, Effort>();
        for (var entry : Objects.requireNonNull(blocks, "blocks").entrySet()) {
            if (sorted.size() >= MAX_BLOCKS) break;
            sorted.put(Objects.requireNonNull(entry.getKey(), "block"), Objects.requireNonNull(entry.getValue(), "effort"));
        }
        blocks = Collections.unmodifiableMap(sorted);
    }

    /** The block's flag, or null when it has none. */
    public Effort effort(String block) { return blocks.get(block); }

    /** A copy with the block flagged, or unflagged when {@code effort} is null. */
    public EffortFlags with(String block, Effort effort) {
        Objects.requireNonNull(block, "block");
        if (Objects.equals(blocks.get(block), effort)) return this;
        var next = new TreeMap<>(blocks);
        if (effort == null) next.remove(block);
        else next.put(block, effort);
        return new EffortFlags(next);
    }

    public int size() { return blocks.size(); }
}
