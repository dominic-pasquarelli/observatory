package dev.observatory.bees;

import dev.observatory.flight.Airspace;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds small synthetic airspaces for model tests: flat ground with blocks placed on it. Path
 * costs imitate a vanilla bee's in the simple cases used here (open air, surfaces, walls, water and
 * its border); GameTests check the real typing against the engine.
 */
public final class Meadow {
    public enum Block { STONE, WATER, FLOWER, WITHER_ROSE, CACTUS, HIVE }

    private final int radius, ground, height;
    private final Map<Long, Block> blocks = new HashMap<>();

    /** Ground fills y below {@code ground}; the box spans {@code radius} around the origin and {@code height} up. */
    public Meadow(int radius, int ground, int height) {
        this.radius = radius;
        this.ground = ground;
        this.height = height;
    }

    public Meadow put(int x, int y, int z, Block block) {
        blocks.put(key(x, y, z), block);
        return this;
    }

    /** A column of stone from the ground up to and including {@code top}. */
    public Meadow wall(int x, int z, int top) {
        for (int y = ground; y <= top; y++) put(x, y, z, Block.STONE);
        return this;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0xFFFFF) << 40 | ((long) z & 0xFFFFF) << 20 | ((long) y & 0xFFFFF);
    }

    private Block at(int x, int y, int z) {
        if (y < ground) return Block.STONE;
        return blocks.get(key(x, y, z));
    }

    private boolean solid(Block block) { return block == Block.STONE || block == Block.HIVE; }

    public Airspace build() {
        int minY = ground - 2;
        var builder = new Airspace.Builder(-radius, minY, -radius, 2 * radius + 1, height + 2, 2 * radius + 1, -64, 320);
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                for (int y = minY; y < minY + height + 2; y++) {
                    Block block = at(x, y, z);
                    if (block != null && solid(block)) {
                        builder.set(x, y, z, -1, Airspace.SOLID | Airspace.COLLIDES | (block == Block.HIVE ? BeeRules.HIVE : 0));
                        continue;
                    }
                    if (block == Block.WATER) {
                        builder.set(x, y, z, -1, Airspace.WATER | Airspace.TARGET_MALUS);
                        continue;
                    }
                    if (block == Block.CACTUS) {
                        builder.set(x, y, z, -1, Airspace.COLLIDES | BeeRules.CACTUS | Airspace.TARGET_MALUS);
                        continue;
                    }
                    Block below = at(x, y - 1, z);
                    boolean onSurface = below != null && below != Block.WATER;
                    boolean nearWater = false;
                    for (int dx = -1; dx <= 1 && !nearWater; dx++) {
                        for (int dy = -1; dy <= 1 && !nearWater; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                if ((dx != 0 || dz != 0) && at(x + dx, y + dy, z + dz) == Block.WATER) {
                                    nearWater = true;
                                    break;
                                }
                            }
                        }
                    }
                    float cost = nearWater ? 16 : 0;
                    int flags = onSurface ? Airspace.WALKABLE : 0;
                    if (nearWater) flags |= Airspace.TARGET_MALUS;
                    if (block == Block.FLOWER) flags |= BeeRules.FLOWER | BeeRules.FLOWER_TAG;
                    else if (block == Block.WITHER_ROSE) flags |= BeeRules.FLOWER | BeeRules.FLOWER_TAG | BeeRules.WITHER;
                    else flags |= Airspace.AIR;
                    builder.set(x, y, z, cost, flags);
                }
            }
        }
        return builder.build();
    }

    public static boolean[] daylightNights() {
        boolean[] night = new boolean[24000];
        for (int time = 13188; time < 22812; time++) night[time] = true;
        return night;
    }
}
