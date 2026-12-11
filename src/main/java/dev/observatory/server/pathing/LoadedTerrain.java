package dev.observatory.server.pathing;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The already loaded part of a level, for walking-rule probes. It never loads, generates or
 * promotes chunk data, and reports entity collisions as empty, as Minecraft's own path region
 * does. Missing chunks read as void air and set {@link #missing()}; a chunk found absent stays
 * absent for this view's lifetime so a probe sees one consistent sample. Server thread only.
 */
public final class LoadedTerrain implements CollisionGetter {
    private static final BlockState MISSING = Blocks.VOID_AIR.defaultBlockState();

    private final ServerLevel level;
    private final Long2ObjectOpenHashMap<LevelChunk> chunks = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet absent = new LongOpenHashSet();
    private boolean missing;

    public LoadedTerrain(ServerLevel level) { this.level = level; }

    public ServerLevel level() { return level; }

    /** Whether a read since the last {@link #clearMissing()} needed an unloaded chunk. */
    public boolean missing() { return missing; }

    public void clearMissing() { missing = false; }

    /**
     * Whether an unloaded chunk lies within {@code margin} blocks of a column. Rule results are
     * cached per position, so a later probe can reuse a value first read from an absent chunk
     * without raising {@link #missing()} again; this check keeps such results marked unknown.
     */
    public boolean nearAbsent(int x, int z, int margin) {
        if (absent.isEmpty()) return false;
        int minX = (x - margin) >> 4, maxX = (x + margin) >> 4;
        int minZ = (z - margin) >> 4, maxZ = (z + margin) >> 4;
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                if (absent.contains(ChunkPos.asLong(cx, cz))) return true;
            }
        }
        return false;
    }

    /** Whether a chunk is loaded; an absent one raises {@link #missing()} like any other read. */
    public boolean loaded(int chunkX, int chunkZ) { return chunk(chunkX, chunkZ) != null; }

    /** Releases chunk references once a probe has finished. */
    public void release() {
        chunks.clear();
        chunks.trim();
    }

    @Nullable
    private LevelChunk chunk(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        LevelChunk chunk = chunks.get(key);
        if (chunk == null && !absent.contains(key)) {
            chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
            if (chunk == null) absent.add(key);
            else chunks.put(key, chunk);
        }
        if (chunk == null) missing = true;
        return chunk;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (isOutsideBuildHeight(pos)) return MISSING;
        LevelChunk chunk = chunk(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? MISSING : chunk.getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

    @Override
    @Nullable
    public BlockEntity getBlockEntity(BlockPos pos) {
        if (isOutsideBuildHeight(pos)) return null;
        LevelChunk chunk = chunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return null;
        // LevelChunk.getBlockEntity can create or promote pending block entities. Read only what is resident.
        BlockEntity entity = chunk.getBlockEntities().get(pos);
        return entity == null || entity.isRemoved() ? null : entity;
    }

    @Override public int getHeight() { return level.getHeight(); }
    @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
    @Override public WorldBorder getWorldBorder() { return level.getWorldBorder(); }

    @Override
    @Nullable
    public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
        // Collision shapes are read through this view, never directly from the chunk.
        return chunk(chunkX, chunkZ) == null ? null : this;
    }

    @Override
    public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) { return List.of(); }
}
