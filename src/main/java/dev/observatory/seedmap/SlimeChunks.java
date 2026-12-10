package dev.observatory.seedmap;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;

/**
 * Seed-based slime chunks. The chunk test is the one {@code Slime#checkSlimeSpawnRules} applies below Y 40; it needs
 * only the seed and chunk coordinates.
 */
final class SlimeChunks {
    private static final long SALT = 987234911L;

    private SlimeChunks() {}

    static boolean isSlimeChunk(long seed, int chunkX, int chunkZ) {
        return WorldgenRandom.seedSlimeChunk(chunkX, chunkZ, seed, SALT).nextInt(10) == 0;
    }

    /** One bit per chunk, in Z rows of X columns, least significant bit first. */
    static byte[] tile(long seed, SeedQuery.Slime query) {
        int side = SeedTiles.SLIME_CHUNKS;
        var bits = new byte[side * side / 8];
        for (int row = 0; row < side; row++) {
            for (int column = 0; column < side; column++) {
                if (isSlimeChunk(seed, query.x() * side + column, query.z() * side + row)) {
                    int index = row * side + column;
                    bits[index >> 3] |= (byte) (1 << (index & 7));
                }
            }
        }
        return bits;
    }

    /**
     * What limits the seed-based answer in this dimension. Empty means the vanilla underground rule applies as far as
     * Observatory can tell; added spawn conditions from mods cannot be read and are named as a general caveat.
     */
    static List<String> limits(WorldgenView view, SeedCatalog catalog) {
        var limits = new ArrayList<String>();
        if (!catalog.slimeBiomes) limits.add("No biome in this dimension lists slimes among its monsters.");
        if (SpawnPlacements.getPlacementType(EntityType.SLIME) != SpawnPlacementTypes.ON_GROUND
                || SpawnPlacements.getHeightmapType(EntityType.SLIME) != Heightmap.Types.MOTION_BLOCKING_NO_LEAVES) {
            limits.add("A mod replaced the slime spawn placement, so the vanilla chunk rule may not apply.");
        }
        return List.copyOf(limits);
    }
}
