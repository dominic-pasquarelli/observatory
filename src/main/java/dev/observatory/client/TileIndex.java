package dev.observatory.client;

import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Finds a World overlay tile by block column. Every tile of a scan shares the sample height; chunk
 * layers store one tile per chunk at the chunk's minimum corner.
 */
final class TileIndex {
    private final WorldOverlay world;
    private final Long2ObjectOpenHashMap<WorldTile> tiles;
    private final int shift;

    private TileIndex(WorldOverlay world) {
        this.world = world;
        shift = world.layer().chunkTiles() ? 4 : 0;
        tiles = new Long2ObjectOpenHashMap<>(world.tiles().size());
        for (WorldTile tile : world.tiles()) tiles.putIfAbsent(key(tile.x() >> shift, tile.z() >> shift), tile);
    }

    static TileIndex of(WorldOverlay world) { return new TileIndex(world); }

    WorldOverlay world() { return world; }

    /** The block Y the scan sampled; the overlay is drawn on the bottom face of that block. */
    int sampleY() {
        return world.tiles().isEmpty() ? (int) Math.floor(world.origin().y()) : world.tiles().getFirst().y();
    }

    /** The tile covering this block column, or null outside the sampled area. */
    WorldTile at(int blockX, int blockZ) {
        return tiles.get(key(blockX >> shift, blockZ >> shift));
    }

    static long key(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }
}
