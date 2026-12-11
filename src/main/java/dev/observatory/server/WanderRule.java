package dev.observatory.server;

import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Preference;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Source;
import dev.observatory.server.pathing.WalkRules;
import java.util.ArrayList;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.GolemRandomStrollInVillageGoal;
import net.minecraft.world.entity.ai.goal.MoveBackToVillageGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.MushroomCow;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.monster.Giant;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.monster.Silverfish;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.LevelReader;

/**
 * Which vanilla 1.21.1 wander behavior picks a mob's random targets, read from the mob's own
 * goals or brain. Anything else, a modded goal or score included, is unsupported rather than
 * answered as vanilla.
 *
 * @param exactShare the chance a pick skips the move to the surface: the water-avoiding stroll
 *     sometimes falls back to the plain stroll's pick
 * @param fallback whether a pick whose draws all fail draws again with the plain stroll's rule
 *     in its 21-block box, as the water-avoiding stroll does while the mob is in water
 * @param share the least fraction of the mob's wander picks this rule makes
 * @param accuracy how close, in blocks summed along each axis, the route search must reach: the
 *     stroll goals search to within 1, a villager's brain to the block itself
 * @param note a plain note about this rule, or null
 */
record WanderRule(Source source, Sampler sampler, int horizontal, int vertical, float exactShare, boolean fallback,
        Preference preference,
        float share, int accuracy, @Nullable String note, @Nullable String unsupported) {

    /** The plain stroll's draw box, which a fallback pick uses. */
    static final int FALLBACK_HORIZONTAL = 10, FALLBACK_VERTICAL = 7;

    /** Vanilla scores by the class that declares {@code getWalkTargetValue}. */
    private static final Map<Class<?>, Preference> SCORES = Map.of(
            PathfinderMob.class, Preference.NONE, Axolotl.class, Preference.NONE, Pillager.class, Preference.NONE,
            Warden.class, Preference.NONE, Animal.class, Preference.GRASS, MushroomCow.class, Preference.MYCELIUM,
            Monster.class, Preference.DARK, Giant.class, Preference.LIGHT, Hoglin.class, Preference.NYLIUM,
            Silverfish.class, Preference.INFESTABLE);

    static WanderRule unsupported(String reason) {
        return new WanderRule(Source.STROLL, Sampler.LAND, 0, 0, 0, false, Preference.NONE, 0, 0, null, reason);
    }

    boolean supported() { return unsupported == null; }

    /** What a viewer is told of this rule, or null when it is unsupported. */
    @Nullable
    WanderData.Rule data() {
        return supported() ? new WanderData.Rule(source, sampler, horizontal, vertical, preference, share) : null;
    }

    /** The rule for the mob's next pick, from where and how it is now. */
    static WanderRule next(ServerLevel level, Mob mob) { return read(level, mob, true); }

    /** The rule for the area pull: a villager's free-time stroll, a stroll on dry ground. */
    static WanderRule area(ServerLevel level, Mob mob) { return read(level, mob, false); }

    private static WanderRule read(ServerLevel level, Mob mob, boolean now) {
        String walk = WalkRules.unsupported(mob);
        if (walk != null) return unsupported("Wander odds need vanilla ground walking, but " + walk + ".");
        if (mob.hasRestriction()) {
            return unsupported("It is held near a point, as a leash does, which bends its picks toward that point.");
        }
        Preference preference = preference(mob);
        if (preference == null) return unsupported("A mod changes how it scores wander spots.");
        if (mob instanceof Villager villager) return villager(level, villager, preference, now);

        var strolls = new ArrayList<RandomStrollGoal>();
        for (var wrapped : mob.goalSelector.getAvailableGoals()) {
            if (wrapped.getGoal() instanceof RandomStrollGoal stroll) strolls.add(stroll);
        }
        if (strolls.isEmpty()) return unsupported("It has no random stroll goal that these odds model.");
        if (strolls.size() == 2 && strolls.stream().anyMatch(goal -> goal.getClass() == GolemRandomStrollInVillageGoal.class)
                && strolls.stream().anyMatch(goal -> goal.getClass() == MoveBackToVillageGoal.class)) {
            return new WanderRule(Source.GOLEM, Sampler.LAND, 10, 7, 0, false, preference, 0.3F, 1,
                    "Some of its picks head for villagers or workstations instead; only its picks anywhere are drawn.",
                    null);
        }
        if (strolls.size() > 1) return unsupported("It has more than one stroll goal, which these odds don't combine.");
        RandomStrollGoal stroll = strolls.get(0);
        // Wall climbers pick like any ground mob but can climb past where walking stops.
        String climbs = climbs(mob) ? "It climbs walls, so spots it can't walk to may still be reached; reach isn't marked."
                : null;
        if (stroll.getClass() == WaterAvoidingRandomStrollGoal.class) {
            float plain = Math.clamp(((WaterAvoidingRandomStrollGoal) stroll).probability, 0F, 1F);
            if (now && mob.isInWaterOrBubble()) {
                return new WanderRule(Source.STROLL_DRY, Sampler.LAND, 15, 7, 0, true, preference, 1, 1,
                        "It is in water, so it draws from a wider box until it is out, and draws again with the plain"
                        + " stroll if none of those work.", null);
            }
            return new WanderRule(Source.STROLL_DRY, Sampler.LAND, 10, 7, plain, false, preference, 1, 1, climbs, null);
        }
        if (stroll.getClass() == RandomStrollGoal.class) {
            return new WanderRule(Source.STROLL, Sampler.EXACT, 10, 7, 0, false, preference, 1, 1, climbs, null);
        }
        return unsupported("It uses its own stroll goal (" + stroll.getClass().getSimpleName() + ").");
    }

    private static WanderRule villager(ServerLevel level, Villager villager, Preference preference, boolean now) {
        if (villager.getClass() != Villager.class) return unsupported("A mod replaces this villager's class.");
        if (!now) return new WanderRule(Source.VILLAGER_IDLE, Sampler.LAND, 10, 7, 0, false, preference, 1, 0, null, null);
        var brain = villager.getBrain();
        Activity activity = brain.getActiveNonCoreActivity().orElse(null);
        // StrollAroundPoi: within 4 blocks of the workstation at work, 40 of the bell at a meeting.
        if (activity == Activity.WORK && near(villager, MemoryModuleType.JOB_SITE, 4)
                || activity == Activity.MEET && near(villager, MemoryModuleType.MEETING_POINT, 40)) {
            String note = activity == Activity.WORK
                    ? "At work it mixes these strolls with walks to its workstation."
                    : "At a meeting it mixes these strolls with gathering at the bell.";
            return new WanderRule(Source.VILLAGER_NEAR_PLACE, Sampler.LAND, 8, 6, 0, false, preference, 1, 0, note, null);
        }
        if (activity == Activity.WORK || activity == Activity.MEET) {
            return unsupported("It is walking to its " + (activity == Activity.WORK ? "workstation" : "meeting bell")
                    + " rather than strolling.");
        }
        if (!inVillage(level, villager.blockPosition())) {
            return unsupported("It is outside the village, so its strolls head back toward the village, which these"
                    + " odds don't model.");
        }
        String note = activity == Activity.REST ? "It is resting now; these are its odds when it next strolls freely." : null;
        return new WanderRule(Source.VILLAGER_IDLE, Sampler.LAND, 10, 7, 0, false, preference, 1, 0, note, null);
    }

    private static boolean near(Villager villager, MemoryModuleType<GlobalPos> memory, double distance) {
        return villager.getBrain().getMemory(memory)
                .filter(place -> place.dimension() == villager.level().dimension()
                        && place.pos().closerToCenterThan(villager.position(), distance))
                .isPresent();
    }

    /**
     * ServerLevel.isVillage: within one section of a section with an occupied village place.
     * Reads the tracker's levels as they stand, without running its pending updates early; a
     * place added this tick counts from the next.
     */
    static boolean inVillage(ServerLevel level, BlockPos pos) {
        return level.getPoiManager().distanceTracker.getLevel(SectionPos.asLong(pos)) <= 1;
    }

    /** Whether the mob climbs walls, which its route search doesn't show. */
    static boolean climbs(Mob mob) {
        return mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.WallClimberNavigation;
    }

    @Nullable
    private static Preference preference(Mob mob) {
        try {
            Class<?> declaring = mob.getClass().getMethod("getWalkTargetValue", BlockPos.class, LevelReader.class)
                    .getDeclaringClass();
            return SCORES.get(declaring);
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }
}
