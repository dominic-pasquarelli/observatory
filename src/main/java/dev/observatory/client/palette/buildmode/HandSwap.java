package dev.observatory.client.palette.buildmode;

import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildStock;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;

/**
 * Puts the block a build plan wants into the player's hand just before their own right-click places
 * it. Items move only between the player's own inventory slots, as the inventory screen moves them,
 * and only into a hotbar slot that holds one of the plan's blocks or nothing, so tools and food are
 * never pushed off the hotbar. In Creative the block is handed over as the Creative pick does. The
 * click itself is left to the game, so the server checks and places it as any other.
 */
public final class HandSwap {
    /** The hotbar slot build mode last filled: while it is empty, the plan's next block refills it. */
    private static int lastSlot = -1;

    private HandSwap() {}

    static void forget() { lastSlot = -1; }

    static int lastSlot() { return lastSlot; }

    /**
     * Called as the use key is about to place with {@code hand}. Swaps the main hand when build mode
     * is on, a block is aimed, and the player holds one of the plan's blocks, or holds nothing in the
     * slot build mode last filled.
     */
    public static void beforeUse(Minecraft game, InteractionHand hand) {
        BuildPlan plan = BuildMode.plan();
        var player = game.player;
        if (!BuildMode.active() || plan == null || hand != InteractionHand.MAIN_HAND || player == null || game.level == null
                || game.gameMode == null || player.isSpectator() || !(game.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return;
        Inventory inventory = player.getInventory();
        ItemStack held = player.getMainHandItem();
        Set<String> blocks = plan.shares().keySet();
        boolean holdsPlanBlock = held.getItem() instanceof BlockItem item && blocks.contains(id(item));
        if (!holdsPlanBlock && !(held.isEmpty() && inventory.selected == lastSlot)) return;
        BlockPos target = new BlockPlaceContext(player, hand, held, hit).getClickedPos();
        Item item = chooseFor(game, plan, target);
        if (item != null && holdIn(game, item, inventory.selected)) lastSlot = inventory.selected;
    }

    /**
     * The item to place at {@code target}: the plan's block for that spot, or the closest one the
     * player carries. Tells the player when a gradient is not ready, when a block ran out, or when
     * nothing is left; null when there is nothing to place.
     */
    static @Nullable Item chooseFor(Minecraft game, BuildPlan plan, BlockPos target) {
        var player = game.player;
        int wanted = plan.wanted(target.getX(), target.getY(), target.getZ());
        if (wanted < 0) {
            // A site plan names its blocks; outside them the player places what they hold.
            if (plan.bounded()) return null;
            player.displayClientMessage(Component.literal("Gradient needs " + BuildMode.missing() + " · Palette → Gradient"), true);
            return null;
        }
        boolean free = player.getAbilities().instabuild;
        Map<String, Integer> counts = free ? Map.of() : counts(player.getInventory());
        BuildStock.Pick pick = free ? new BuildStock.Pick(wanted, false)
                : BuildStock.choose(plan, wanted, block -> counts.getOrDefault(block, 0));
        if (pick.entry() < 0) {
            player.displayClientMessage(Component.literal("None of " + plan.name() + "'s blocks left in your inventory"), true);
            return null;
        }
        String block = plan.entries().get(pick.entry()).block();
        if (pick.substituted()) {
            player.displayClientMessage(Component.literal("Out of " + BlockColorCatalog.name(plan.entries().get(wanted).block())
                    + " · placed " + BlockColorCatalog.name(block) + " instead"), true);
        }
        return item(block);
    }

    /**
     * Selects a hotbar slot holding {@code item}: one that already does, or {@code slot} after
     * swapping the item into it from the main inventory. In Creative the item is put in
     * {@code slot}. {@code slot} must hold nothing or one of the plan's blocks. False when the item
     * is not carried or an inventory screen is open.
     */
    static boolean holdIn(Minecraft game, Item item, int slot) {
        var player = game.player;
        Inventory inventory = player.getInventory();
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            if (inventory.getItem(i).is(item)) {
                inventory.selected = i;
                return true;
            }
        }
        if (player.getAbilities().instabuild) {
            var stack = new ItemStack(item);
            inventory.setItem(slot, stack);
            game.gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
            inventory.selected = slot;
            return true;
        }
        if (player.containerMenu != player.inventoryMenu) return false;
        for (int i = Inventory.getSelectionSize(); i < Inventory.INVENTORY_SIZE; i++) {
            if (!inventory.getItem(i).is(item)) continue;
            // The inventory menu numbers main inventory slots as the inventory does; the button is the hotbar slot.
            game.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId, i, slot, ClickType.SWAP, player);
            inventory.selected = slot;
            return true;
        }
        return false;
    }

    /** How many of each block the main inventory and hotbar hold, by block ID. */
    public static Map<String, Integer> counts(Inventory inventory) {
        var counts = new HashMap<String, Integer>();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.getItem() instanceof BlockItem item) counts.merge(id(item), stack.getCount(), Integer::sum);
        }
        return counts;
    }

    static String id(BlockItem item) { return BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString(); }

    static @Nullable Item item(String block) {
        ResourceLocation key = ResourceLocation.tryParse(block);
        if (key == null || !BuiltInRegistries.BLOCK.containsKey(key)) return null;
        Item item = BuiltInRegistries.BLOCK.get(key).asItem();
        return item == Items.AIR ? null : item;
    }
}
