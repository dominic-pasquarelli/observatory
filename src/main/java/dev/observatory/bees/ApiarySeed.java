package dev.observatory.bees;

import dev.observatory.flight.RandomTargets.Cell;
import java.util.List;

/**
 * What a simulation starts from: the hives, the bees outside and the world's clock, all as plain
 * values captured on the server thread.
 */
public record ApiarySeed(List<Hive> hives, List<Bee> bees, World world) {
    public ApiarySeed {
        hives = List.copyOf(hives);
        bees = List.copyOf(bees);
    }

    /**
     * A hive or nest.
     *
     * @param frontX the X step of the side bees leave from
     * @param frontZ the Z step of that side
     * @param frontBlocked the block in front has a collision shape, so no bee can leave
     * @param fireNearby fire touches the hive, so bees refuse to enter it
     * @param savedFlower the flower the hive remembers for bees it releases, or null
     */
    public record Hive(int x, int y, int z, int frontX, int frontZ, boolean frontBlocked, boolean fireNearby,
                       List<Occupant> occupants, Cell savedFlower) {
        public Hive {
            occupants = List.copyOf(occupants);
        }
    }

    /** A bee inside a hive. */
    public record Occupant(boolean nectar, int ticksInHive, int minTicksInHive, float health) {}

    /**
     * A bee outside.
     *
     * @param hive index into the hive list, or -1 for none known to the survey
     * @param savedFlower the flower it remembers, or null
     */
    public record Bee(double x, double y, double z, int hive, boolean nectar, Cell savedFlower, boolean stung, float health) {}

    /**
     * @param dayTime the time of day now, 0 to 23999
     * @param fixedTime the dimension never has night
     * @param night for each time of day, whether {@code Level.isNight()} holds in clear weather
     * @param raining rain holds for the whole run
     * @param witherHurts the difficulty is not peaceful, so wither roses harm
     */
    public record World(int dayTime, boolean fixedTime, boolean[] night, boolean raining, boolean witherHurts) {
        public boolean isNight(long tick) {
            return !fixedTime && night[(int) Math.floorMod(dayTime + tick, 24000L)];
        }
    }
}
