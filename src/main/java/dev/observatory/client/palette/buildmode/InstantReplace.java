package dev.observatory.client.palette.buildmode;

import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.ReplaceRule;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Instant replace: when the player breaks a block, its place is refilled at once with the block the
 * plan wants there, taken from their inventory. Which breaks count is up to {@link ReplaceRule}. The
 * refill is an ordinary placing click against a neighboring block, sent by the client, so the
 * server checks reach, permissions and the item as for any other placement. Client thread only.
 */
public final class InstantReplace {
    /** A refilled spot cannot be broken by a held attack for this many ticks, so sweeping across a wall does not undo it. */
    private static final int GUARD_TICKS = 15;
    /** Blocks whose use does something even with a block in hand, which a refill must not click. */
    private static final Set<Block> NEVER_CLICK = Set.of(Blocks.NOTE_BLOCK, Blocks.RESPAWN_ANCHOR, Blocks.REDSTONE_ORE,
            Blocks.DEEPSLATE_REDSTONE_ORE, Blocks.TNT, Blocks.BELL);

    private static boolean enabled;
    private static ReplaceRule rule = ReplaceRule.FRESH;
    private static BlockPos aimed;
    private static BlockState aimedState;
    private static final Map<BlockPos, Long> guarded = new HashMap<>();
    /** True when the player's attack key acted this tick, so a block that vanished was broken by them. */
    private static boolean attacked;

    private InstantReplace() {}

    public static boolean enabled() { return enabled; }

    /** Turns instant replace on or off; turning it on forgets the last target. */
    public static void setEnabled(boolean value) {
        enabled = value;
        rule = ReplaceRule.FRESH;
        aimed = null;
    }

    /** The block ID being replaced, or null until the first break. */
    public static @Nullable String target() { return rule.target(); }

    /** Forgets the target, so the next block broken sets it again. */
    public static void clearTarget() { rule = ReplaceRule.FRESH; }

    static void reset() {
        enabled = false;
        attacked = false;
        rule = ReplaceRule.FRESH;
        aimed = null;
        guarded.clear();
    }

    private static boolean running(Minecraft game) {
        return enabled && BuildMode.active() && BuildMode.missing() == null && game.player != null && game.level != null
                && game.gameMode != null && game.screen == null && !game.player.isSpectator();
    }

    /** Called when the attack key acts on the world, starting or continuing to break a block. */
    public static void attacking() { attacked = true; }

    /** At the start of a tick: remember the aimed block, which this tick's attack may break. */
    public static void beforeTick(Minecraft game) {
        aimed = null;
        attacked = false;
        if (!running(game) || !(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;
        BlockState state = game.level.getBlockState(hit.getBlockPos());
        // Plants, snow layers and the like are cleared by placing anyway; breaking one is not a swap.
        if (state.isAir() || state.canBeReplaced()) return;
        aimed = hit.getBlockPos().immutable();
        aimedState = state;
    }

    /** At the end of a tick: if the aimed block is gone, refill its place. */
    public static void afterTick(Minecraft game) {
        long now = game.level == null ? 0 : game.level.getGameTime();
        guarded.values().removeIf(until -> until < now);
        if (aimed == null || !attacked || !running(game)) return;
        BlockPos pos = aimed;
        aimed = null;
        BlockState after = game.level.getBlockState(pos);
        if (!after.isAir() && !after.canBeReplaced()) return;
        BuildPlan plan = BuildMode.plan();
        String broken = BuiltInRegistries.BLOCK.getKey(aimedState.getBlock()).toString();
        if (plan.bounded()) {
            // A site plan already says which spots to redo: refill only those, and not with what was there.
            int wanted = plan.wanted(pos.getX(), pos.getY(), pos.getZ());
            if (wanted >= 0 && !plan.entries().get(wanted).block().equals(broken)) refill(game, plan, pos, broken);
            return;
        }
        var decision = rule.decide(broken, plan.shares().keySet());
        rule = decision.next();
        if (decision.replace()) refill(game, plan, pos, broken);
    }

    /** True while a held attack should leave {@code pos} alone because it was just refilled. */
    public static boolean guarded(Minecraft game, BlockPos pos) {
        Long until = guarded.get(pos);
        return until != null && game.level != null && game.level.getGameTime() <= until;
    }

    private static void refill(Minecraft game, BuildPlan plan, BlockPos pos, String broken) {
        var player = game.player;
        Inventory inventory = player.getInventory();
        Set<String> blocks = plan.shares().keySet();
        int slot = freeSlot(inventory, blocks);
        if (slot < 0) {
            player.displayClientMessage(Component.literal("Instant replace needs an empty hotbar slot, or one holding a pattern block"), true);
            return;
        }
        BlockHitResult against = against(game, pos, blocks, broken);
        if (against == null) {
            player.displayClientMessage(Component.literal("Nothing beside that spot to place against"), true);
            return;
        }
        Item item = HandSwap.chooseFor(game, plan, pos);
        if (item == null) return;
        int previous = inventory.selected;
        if (!HandSwap.holdIn(game, item, slot)) return;
        var result = game.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, against);
        if (result.consumesAction() && result.shouldSwing()) player.swing(InteractionHand.MAIN_HAND);
        // Back to the tool the player was breaking with; the game sends the change on its next tick.
        inventory.selected = previous;
        guarded.put(pos, game.level.getGameTime() + GUARD_TICKS);
    }

    /** A hotbar slot that holds nothing or a plan block, the slot build mode used last first. */
    private static int freeSlot(Inventory inventory, Set<String> blocks) {
        int last = HandSwap.lastSlot();
        if (last >= 0 && usable(inventory, last, blocks)) return last;
        for (int i = 0; i < Inventory.getSelectionSize(); i++) if (inventory.getItem(i).isEmpty()) return i;
        for (int i = 0; i < Inventory.getSelectionSize(); i++) if (usable(inventory, i, blocks)) return i;
        return -1;
    }

    private static boolean usable(Inventory inventory, int slot, Set<String> blocks) {
        var stack = inventory.getItem(slot);
        return stack.isEmpty() || stack.getItem() instanceof BlockItem item && blocks.contains(HandSwap.id(item));
    }

    /**
     * A click on the face of a neighboring block that points into {@code pos}: preferably a plan
     * block or the kind being replaced, then any plain full block without a menu or block entity,
     * nearest to the player's eyes first.
     */
    private static @Nullable BlockHitResult against(Minecraft game, BlockPos pos, Set<String> blocks, String broken) {
        var level = game.level;
        Vec3 eye = game.player.getEyePosition();
        BlockPos best = null;
        Direction bestFace = null;
        int bestRank = Integer.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.relative(direction);
            BlockState state = level.getBlockState(neighbor);
            if (state.isAir() || !state.isCollisionShapeFullBlock(level, neighbor) || state.hasBlockEntity()
                    || state.getMenuProvider(level, neighbor) != null || NEVER_CLICK.contains(state.getBlock())) continue;
            String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            int rank = blocks.contains(id) || id.equals(broken) ? 0 : 1;
            double distance = Vec3.atCenterOf(neighbor).distanceToSqr(eye);
            if (rank < bestRank || rank == bestRank && distance < bestDistance) {
                best = neighbor;
                bestFace = direction.getOpposite();
                bestRank = rank;
                bestDistance = distance;
            }
        }
        if (best == null) return null;
        Vec3 hit = Vec3.atCenterOf(best).add(Vec3.atLowerCornerOf(bestFace.getNormal()).scale(0.5));
        return new BlockHitResult(hit, bestFace, best, false);
    }
}
