package dev.observatory.server;

import dev.observatory.model.InspectionData.EndermanBlock;
import dev.observatory.model.InspectionData.EndermanView;
import dev.observatory.model.InspectionLimits;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Reads an enderman's teleport triggers, the stare check against the viewing player, and what it could take
 * or set down, as Minecraft 1.21.1 and NeoForge 21.1.265 decide them. Server thread only. It copies state
 * and calls no goal, never draws from the mob's random source, and never fires the NeoForge events that mods
 * use to veto anger or griefing; the notes on the client say so. Ray tests go through {@link
 * WorldAreaScan.LoadedTerrain}, so nothing loads a chunk.
 */
final class EndermanInspector {
    /** {@code EnderMan.customServerAiStep}: the daylight roll waits this long after a target change. */
    static final int DAYLIGHT_WAIT = 600;
    /** {@code EnderMan.isLookingAtMe}: the look must be within {@code 1 - 0.025 / distance} of dead on. */
    static final double STARE_TOLERANCE = 0.025;
    /** {@code LivingEntity.hasLineOfSight} gives up past this distance. */
    static final double SIGHT_RANGE = 128;

    private EndermanInspector() {}

    static EndermanView view(EnderMan enderman, @Nullable ServerPlayer viewer) {
        var level = (ServerLevel) enderman.level();
        var terrain = new WorldAreaScan.LoadedTerrain(level, null, 0);
        BlockState carried = enderman.getCarriedBlock();
        String carriedId = carried == null ? null : BuiltInRegistries.BLOCK.getKey(carried.getBlock()).toString();

        boolean day = level.isDay();
        int wait = Math.max(0, enderman.targetChangeTime + DAYLIGHT_WAIT - enderman.tickCount);
        float light = enderman.getLightLevelDependentMagicValue();
        boolean sky = level.canSeeSky(enderman.blockPosition());
        float daylight = day && wait == 0 && sky && light > 0.5F ? (light - 0.4F) * 2.0F / 30.0F : 0;

        float distance = -1, cone = 0;
        boolean looking = false, masked = false, sight = false;
        if (viewer != null && viewer.level() == level) {
            ItemStack head = viewer.getInventory().armor.get(3);
            masked = head.isEnderMask(viewer, enderman);
            Vec3 look = viewer.getViewVector(1.0F).normalize();
            Vec3 toward = new Vec3(enderman.getX() - viewer.getX(), enderman.getEyeY() - viewer.getEyeY(),
                    enderman.getZ() - viewer.getZ());
            double length = toward.length();
            distance = (float) viewer.distanceTo(enderman);
            if (length > 0) {
                double threshold = 1.0 - STARE_TOLERANCE / length;
                cone = (float) Math.toDegrees(Math.acos(Math.max(-1, threshold)));
                sight = lineOfSight(terrain, viewer, enderman);
                looking = !masked && look.dot(toward.normalize()) > threshold && sight;
            }
        }

        LivingEntity target = enderman.getTarget();
        String chase = target == null ? null : InspectionLimits.text(target.getName().getString());
        float chaseDistance = target == null ? -1 : enderman.distanceTo(target);

        boolean griefing = level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
        var holdable = carried == null ? pickups(terrain, enderman) : List.<EndermanBlock>of();
        float pickup = 0;
        for (EndermanBlock block : holdable) pickup += block.chance();
        var spots = carried == null ? List.<EndermanBlock>of() : placeSpots(level, enderman, carried, carriedId);
        return new EndermanView(carriedId, enderman.isCreepy(), enderman.hasBeenStaredAt(), day, wait, light, sky, daylight,
                enderman.isInWaterRainOrBubble(), distance, looking, masked, sight, cone, chase, chaseDistance,
                target instanceof Player, griefing,
                Math.min(1, pickup), cap(holdable), cap(spots));
    }

    /** {@code LivingEntity.hasLineOfSight}, eye to eye, through loaded blocks only. */
    static boolean lineOfSight(WorldAreaScan.LoadedTerrain terrain, LivingEntity from, LivingEntity to) {
        var eye = new Vec3(from.getX(), from.getEyeY(), from.getZ());
        var other = new Vec3(to.getX(), to.getEyeY(), to.getZ());
        if (other.distanceTo(eye) > SIGHT_RANGE) return false;
        terrain.beginSample();
        boolean clear = terrain.clip(new ClipContext(eye, other, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, from))
                .getType() == HitResult.Type.MISS;
        return clear && !terrain.hasMissingData();
    }

    /**
     * {@code EndermanTakeBlockGoal.tick}: a try picks a block from X and Z within 2 and from its feet up 3, evenly,
     * and takes it when it is holdable and a ray from its own column at that height reaches it first.
     */
    static List<EndermanBlock> pickups(WorldAreaScan.LoadedTerrain terrain, EnderMan enderman) {
        double x = enderman.getX(), y = enderman.getY(), z = enderman.getZ();
        var found = new ArrayList<EndermanBlock>();
        var pos = new BlockPos.MutableBlockPos();
        for (int i = Mth.floor(x - 2); i <= Mth.floor(x + 2 - 1.0E-9); i++) {
            for (int j = Mth.floor(y); j <= Mth.floor(y + 3 - 1.0E-9); j++) {
                for (int k = Mth.floor(z - 2); k <= Mth.floor(z + 2 - 1.0E-9); k++) {
                    double share = overlap(i, x - 2, 4) * overlap(j, y, 3) * overlap(k, z - 2, 4);
                    if (!(share > 0)) continue;
                    terrain.beginSample();
                    BlockState state = terrain.getBlockState(pos.set(i, j, k));
                    if (terrain.hasMissingData() || !state.is(BlockTags.ENDERMAN_HOLDABLE)) continue;
                    var from = new Vec3(enderman.getBlockX() + 0.5, j + 0.5, enderman.getBlockZ() + 0.5);
                    var to = new Vec3(i + 0.5, j + 0.5, k + 0.5);
                    var hit = terrain.clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, enderman));
                    if (terrain.hasMissingData() || !hit.getBlockPos().equals(pos)) continue;
                    found.add(new EndermanBlock(i, j, k, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), (float) share));
                }
            }
        }
        return found;
    }

    /**
     * {@code EndermanLeaveBlockGoal}: a try picks a spot from X and Z within 1 and from its feet up 2, and sets the
     * block down on an empty spot over a full, non-bedrock block it may place on, where the block can stand and no
     * other entity is. Only spots in loaded chunks are read. The block's shape against its new neighbors and the
     * placement event are not checked.
     */
    static List<EndermanBlock> placeSpots(ServerLevel level, EnderMan enderman, BlockState carried, String carriedId) {
        double x = enderman.getX(), y = enderman.getY(), z = enderman.getZ();
        var found = new ArrayList<EndermanBlock>();
        for (int i = Mth.floor(x - 1); i <= Mth.floor(x + 1 - 1.0E-9); i++) {
            for (int j = Mth.floor(y); j <= Mth.floor(y + 2 - 1.0E-9); j++) {
                for (int k = Mth.floor(z - 1); k <= Mth.floor(z + 1 - 1.0E-9); k++) {
                    double share = overlap(i, x - 1, 2) * overlap(j, y, 2) * overlap(k, z - 1, 2);
                    var pos = new BlockPos(i, j, k);
                    var below = pos.below();
                    if (!(share > 0) || !level.isLoaded(pos) || !level.isLoaded(below)) continue;
                    BlockState at = level.getBlockState(pos), under = level.getBlockState(below);
                    if (!at.isAir() || under.isAir() || under.is(Blocks.BEDROCK)
                            || under.is(net.neoforged.neoforge.common.Tags.Blocks.ENDERMAN_PLACE_ON_BLACKLIST)
                            || !under.isCollisionShapeFullBlock(level, below) || !carried.canSurvive(level, pos)
                            || !level.getEntities(enderman, new AABB(pos)).isEmpty()) continue;
                    found.add(new EndermanBlock(i, j, k, carriedId, (float) share));
                }
            }
        }
        return found;
    }

    /** The share of an even draw over {@code [from, from + length)} that falls in block {@code block}. */
    static double overlap(int block, double from, double length) {
        double low = Math.max(block, from), high = Math.min(block + 1.0, from + length);
        return high > low ? (high - low) / length : 0;
    }

    private static List<EndermanBlock> cap(List<EndermanBlock> blocks) {
        var sorted = new ArrayList<>(blocks);
        sorted.sort(Comparator.comparingDouble(EndermanBlock::chance).reversed());
        return sorted.size() > InspectionLimits.MAX_ENDERMAN_BLOCKS
                ? List.copyOf(sorted.subList(0, InspectionLimits.MAX_ENDERMAN_BLOCKS)) : List.copyOf(sorted);
    }
}
