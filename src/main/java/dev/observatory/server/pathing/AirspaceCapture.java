package dev.observatory.server.pathing;

import dev.observatory.flight.Airspace;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;

/**
 * A read-only copy of loaded terrain for flight analysis, taken in budgeted slices on the server
 * thread.
 *
 * <p>For each block it keeps what the flying rules need from the world: the block's own path
 * type, what it makes of its neighbours' types (NeoForge's adjacent-block hooks included), and
 * the {@link Airspace} flags read from the block state. {@link FlyRules} turns these into a mob's
 * flight costs without touching the world, so that step can run on any thread.
 *
 * <p>Only chunks that are loaded and ticking entities count as known: a mob can't move in the
 * others. Nothing is loaded, generated or cached in the server's path type cache. Once
 * {@link #complete()}, the arrays never change.
 */
public final class AirspaceCapture {
    /** Classifies a block into species features, already shifted to {@link Airspace#FEATURE_SHIFT} and above. */
    @FunctionalInterface
    public interface Features {
        int classify(BlockGetter level, BlockPos pos, BlockState state);
    }

    static final byte NO_TYPE = -1;
    private static final int CHUNK_UNREAD = 0, CHUNK_KNOWN = 1, CHUNK_UNKNOWN = 2;

    private final LoadedTerrain terrain;
    private final Features features;
    final int minX, minY, minZ, sizeX, sizeY, sizeZ;
    final int minBuildHeight, maxBuildHeight;
    final byte[] raw;
    final byte[] adjacent;
    final int[] flags;
    private final byte[] chunks;
    private final int chunkMinX, chunkMinZ, chunksX;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private int next;
    private int unknownChunks;

    /**
     * Prepares to copy the box from {@code (minX, minY, minZ)} to {@code (maxX, maxY, maxZ)}
     * inclusive. Callers add a one-block margin around the cells they will type: a cell's type
     * reads every block beside it.
     */
    public AirspaceCapture(LoadedTerrain terrain, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, Features features) {
        if (maxX < minX || maxY < minY || maxZ < minZ) throw new IllegalArgumentException("Empty capture box");
        long cells = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (cells > Airspace.MAX_CELLS) throw new IllegalArgumentException("Capture box too large");
        this.terrain = terrain;
        this.features = features;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = maxX - minX + 1;
        this.sizeY = maxY - minY + 1;
        this.sizeZ = maxZ - minZ + 1;
        this.minBuildHeight = terrain.getMinBuildHeight();
        this.maxBuildHeight = terrain.getMaxBuildHeight();
        this.raw = new byte[(int) cells];
        this.adjacent = new byte[(int) cells];
        this.flags = new int[(int) cells];
        this.chunkMinX = minX >> 4;
        this.chunkMinZ = minZ >> 4;
        this.chunksX = (maxX >> 4) - chunkMinX + 1;
        this.chunks = new byte[chunksX * ((maxZ >> 4) - chunkMinZ + 1)];
    }

    public boolean complete() { return next >= raw.length; }

    /** Percent of blocks read so far. */
    public int progress() { return (int) (100L * next / raw.length); }

    /** Chunks in the box that were unloaded or not ticking entities. */
    public int unknownChunks() { return unknownChunks; }

    public int cellCount() { return raw.length; }

    /** Reads blocks until the deadline passes or the box is done. Server thread only. */
    public void advance(long deadline) {
        int index = next;
        int end = raw.length;
        while (index < end) {
            // Check the clock every row rather than every block.
            int rowEnd = Math.min(end, index + sizeX);
            for (; index < rowEnd; index++) read(index);
            if (System.nanoTime() >= deadline) break;
        }
        next = index;
        if (complete()) terrain.release();
    }

    private void read(int index) {
        int x = minX + index % sizeX;
        int z = minZ + (index / sizeX) % sizeZ;
        int y = minY + index / (sizeX * sizeZ);
        if (y < minBuildHeight || y >= maxBuildHeight) {
            // Outside the build height the engine reads void air.
            raw[index] = (byte) PathType.OPEN.ordinal();
            adjacent[index] = NO_TYPE;
            flags[index] = Airspace.KNOWN | Airspace.AIR;
            return;
        }
        if (!chunkKnown(x >> 4, z >> 4)) {
            raw[index] = (byte) PathType.BLOCKED.ordinal();
            adjacent[index] = NO_TYPE;
            flags[index] = 0;
            return;
        }
        BlockPos pos = cursor.set(x, y, z);
        BlockState state = terrain.getBlockState(pos);
        PathType type = WalkRules.stateType(terrain, pos);
        PathType beside = WalkRules.adjacentType(terrain, pos, state, type);
        raw[index] = (byte) type.ordinal();
        adjacent[index] = beside == null ? NO_TYPE : (byte) beside.ordinal();
        int bits = Airspace.KNOWN;
        if (state.isAir()) bits |= Airspace.AIR;
        if (state.isSolid()) bits |= Airspace.SOLID;
        if (state.getFluidState().is(FluidTags.WATER)) bits |= Airspace.WATER;
        if (!state.getCollisionShape(terrain, pos).isEmpty()) bits |= Airspace.COLLIDES;
        int feature = features.classify(terrain, pos, state);
        if ((feature & ((1 << Airspace.FEATURE_SHIFT) - 1)) != 0) throw new IllegalStateException("Features use bits below FEATURE_SHIFT");
        flags[index] = bits | feature;
    }

    private boolean chunkKnown(int chunkX, int chunkZ) {
        int slot = (chunkZ - chunkMinZ) * chunksX + (chunkX - chunkMinX);
        if (chunks[slot] == CHUNK_UNREAD) {
            ServerLevel level = terrain.level();
            boolean loaded = level.getChunkSource().getChunkNow(chunkX, chunkZ) != null;
            boolean ticking = loaded && level.isPositionEntityTicking(new BlockPos(chunkX << 4, 0, chunkZ << 4));
            chunks[slot] = ticking ? (byte) CHUNK_KNOWN : (byte) CHUNK_UNKNOWN;
            if (!ticking) unknownChunks++;
        }
        return chunks[slot] == CHUNK_KNOWN;
    }

    boolean contains(int x, int y, int z) {
        return x >= minX && y >= minY && z >= minZ && x < minX + sizeX && y < minY + sizeY && z < minZ + sizeZ;
    }

    int index(int x, int y, int z) { return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX); }
}
