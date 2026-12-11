package dev.observatory.bees;

import dev.observatory.flight.Airspace;

/**
 * Bee and hive rules from Minecraft 1.21.1's {@code Bee} and {@code BeehiveBlockEntity}, plus
 * the cell features an apiary survey records. Distances are block distances between whole block
 * positions, as {@code BlockPos.closerThan} measures them.
 */
public final class BeeRules {
    private BeeRules() {}

    /** A bee this far or more from its hive forgets it ({@code Bee.isTooFarAway}). */
    public static final int FORGET_HIVE_DISTANCE = 32;
    /** Beyond this distance a wandering bee aims back toward its hive ({@code BeeWanderGoal}). */
    public static final int WANDER_HOME_DISTANCE = 22;
    /** A bee without a hive looks for one with space this far away ({@code BeeLocateHiveGoal}). */
    public static final int FIND_HIVE_DISTANCE = 20;
    /** Inside this distance a homing bee plans a direct route ({@code BeeGoToHiveGoal}). */
    public static final int DIRECT_HOMING_DISTANCE = 16;
    /** A bee looks for flowers within this distance of where it is ({@code BeePollinateGoal}). */
    public static final int FLOWER_SEARCH_DISTANCE = 5;
    /** Bees a hive or nest holds. */
    public static final int HIVE_CAPACITY = 3;
    public static final int MAX_HEALTH = 10;
    /** The follow range that bounds every planned route. */
    public static final float FOLLOW_RANGE = 48;
    /** {@code PathNavigation}'s node budget: the follow range times 16. */
    public static final int MAX_VISITED_NODES = 768;

    public static final int TICKS_BEFORE_KNOWN_FLOWER = 2400;
    public static final int TICKS_BEFORE_TIRED = 3600;
    public static final int POLLINATION_TICKS = 400;
    public static final int MAX_POLLINATING_TICKS = 600;
    public static final int TRAVEL_GIVE_UP_TICKS = 600;
    public static final int STUCK_GIVE_UP_GOAL_TICKS = 60;
    public static final int FLOWER_COOLDOWN = 200;
    public static final int HIVE_SEARCH_COOLDOWN = 200;
    public static final int HIVE_STAY_WITH_NECTAR = 2400;
    public static final int HIVE_STAY_WITHOUT_NECTAR = 600;
    /** Underwater ticks before drowning damage starts. */
    public static final int UNDERWATER_GRACE = 20;
    /** Ticks between two hits of equal damage, from {@code LivingEntity}'s invulnerability time. */
    public static final int HURT_INTERVAL = 10;

    /** Approximate steady flight speed in blocks per tick at speed modifier 1.0. */
    public static final double CRUISE_SPEED = 0.133;
    /** Approximate approach speed while pollinating (move-control speed 0.35). */
    public static final double POLLINATE_SPEED = 0.047;

    // Cell features recorded by an apiary survey.
    /** A block bees pollinate: tagged as a flower, not waterlogged, and a sunflower only at its top half. */
    public static final int FLOWER = 1 << Airspace.FEATURE_SHIFT;
    /** Tagged as a flower, so a remembered flower stays valid. */
    public static final int FLOWER_TAG = 1 << (Airspace.FEATURE_SHIFT + 1);
    /** A bee home: a beehive or bee nest. */
    public static final int HIVE = 1 << (Airspace.FEATURE_SHIFT + 2);
    /** A wither rose: anything inside its block is withered. It is also a flower. */
    public static final int WITHER = 1 << (Airspace.FEATURE_SHIFT + 3);
    /** Cactus: hurts on contact. */
    public static final int CACTUS = 1 << (Airspace.FEATURE_SHIFT + 4);
    /** Fire, soul fire, a lit campfire or a magma block. */
    public static final int FIRE = 1 << (Airspace.FEATURE_SHIFT + 5);
    public static final int LAVA = 1 << (Airspace.FEATURE_SHIFT + 6);
    public static final int POWDER_SNOW = 1 << (Airspace.FEATURE_SHIFT + 7);
    /** Crops and plants that bees carrying nectar help grow. */
    public static final int GROWABLE = 1 << (Airspace.FEATURE_SHIFT + 8);

    /** The bee navigation's {@code isStableDestination}: anything but air below. Unknown ground is refused. */
    public static boolean stableDestination(Airspace space, int x, int y, int z) {
        return space.known(x, y - 1, z) && !space.has(x, y - 1, z, Airspace.AIR);
    }

    /** {@code Bee.getWalkTargetValue}: air is worth flying to, anything else isn't. */
    public static double walkTargetValue(Airspace space, int x, int y, int z) {
        return space.has(x, y, z, Airspace.AIR | Airspace.KNOWN) ? 10.0 : 0.0;
    }
}
