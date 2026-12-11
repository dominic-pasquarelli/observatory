package dev.observatory.server.pathing;

import dev.observatory.wander.WanderGrid;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Where each random wander draw in a region sends a ground mob, as Minecraft 1.21.1 decides
 * it, read through {@link LoadedTerrain}. Server thread only; advances in column slices.
 *
 * <p>A draw is a block offset from the mob's block. The engine drops it when it lies outside
 * the build limits or its floor below isn't a full solid block ({@code isStableDestination}).
 * With the move to the surface ({@code LandRandomPos}), a draw inside solid blocks then moves
 * up to the first block above that isn't solid, and is dropped there if that block is water or
 * the mob's route search would charge any cost for it. Without it ({@code DefaultRandomPos}),
 * a draw is dropped when the route search would charge any cost for its own block, which
 * includes being inside a solid block. Each target's score is the mob's own
 * {@code getWalkTargetValue}, which {@link dev.observatory.server.WanderRule} only accepts when
 * a vanilla class declares it; those read blocks and light and change nothing.
 */
public final class WanderSampler {
    private final WalkRules rules;
    private final LoadedTerrain terrain;
    private final boolean land;
    private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
    private final int minBuild, maxBuild;
    private final int[] outcome;
    private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
    private final LongArrayList targets = new LongArrayList();
    private final FloatArrayList scores = new FloatArrayList();
    private int column;
    private int unknownColumns;

    /** @param land whether buried draws move up to the surface, as {@code LandRandomPos} does */
    public WanderSampler(WalkRules rules, boolean land, int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
        this.rules = rules;
        this.terrain = rules.terrain();
        this.land = land;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.minBuild = terrain.getMinBuildHeight();
        this.maxBuild = terrain.getMaxBuildHeight();
        this.outcome = new int[sizeX * sizeY * sizeZ];
        index.defaultReturnValue(-1);
    }

    public boolean complete() { return column >= sizeX * sizeZ; }
    /** Fraction of columns done. */
    public double progress() { return column / (double) (sizeX * sizeZ); }
    /** Columns whose draws need an unloaded chunk. */
    public int unknownColumns() { return unknownColumns; }
    public int targetCount() { return targets.size(); }
    /** A target as {@link BlockPos#asLong}. */
    public long target(int index) { return targets.getLong(index); }
    /** The mob's own score for a target. */
    public float score(int index) { return scores.getFloat(index); }

    /** The finished mapping, for work off the server thread. */
    public WanderGrid grid() {
        if (!complete()) throw new IllegalStateException("sampling isn't finished");
        return new WanderGrid(minX, minY, minZ, sizeX, sizeY, sizeZ, outcome, scores.toFloatArray());
    }

    public void advance(long deadline) {
        while (!complete() && System.nanoTime() < deadline) {
            sampleColumn(minX + column % sizeX, minZ + column / sizeX);
            column++;
        }
    }

    private void sampleColumn(int x, int z) {
        if (!terrain.loaded(x >> 4, z >> 4)) {
            fill(x, z, WanderGrid.UNKNOWN);
            unknownColumns++;
            return;
        }
        var pos = new BlockPos.MutableBlockPos();
        int top = minY + sizeY - 1;
        // Index 0 is the block under the lowest draw, which only matters as its floor.
        var solid = new boolean[sizeY + 1];
        var floor = new boolean[sizeY + 1];
        for (int y = minY - 1; y <= top; y++) {
            BlockState state = terrain.getBlockState(pos.set(x, y, z));
            solid[y - minY + 1] = state.isSolid();
            floor[y - minY + 1] = state.isSolidRender(terrain, pos);
        }
        // RandomPos.moveUpOutOfSolid: from a solid draw, climb while the block is solid and
        // below the build limit. surface[i] is where a climb that reaches block minY + i stops.
        var surface = new int[sizeY + 1];
        int above = top + 1;
        while (above < maxBuild && terrain.getBlockState(pos.set(x, above, z)).isSolid()) above++;
        int climb = above;
        for (int y = top; y >= minY; y--) {
            if (y >= maxBuild || !solid[y - minY + 1]) climb = y;
            surface[y - minY] = climb;
        }
        var targetAt = new Int2IntOpenHashMap();
        targetAt.defaultReturnValue(Integer.MIN_VALUE);
        for (int y = minY; y <= top; y++) {
            int at = ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
            // GoalUtils.isOutsideLimits, then isNotStable.
            if (y < minBuild || y > maxBuild || !floor[y - minY]) {
                outcome[at] = WanderGrid.NOTHING;
                continue;
            }
            int t = y;
            if (land && solid[y - minY + 1]) t = y + 1 < sizeY + minY ? surface[y + 1 - minY] : above;
            int value = targetAt.get(t);
            if (value == Integer.MIN_VALUE) {
                value = resolve(x, t, z, pos);
                targetAt.put(t, value);
            }
            outcome[at] = value;
        }
    }

    /** What a draw that ends at block (x, t, z) becomes: a target index, nothing or unknown. */
    private int resolve(int x, int t, int z, BlockPos.MutableBlockPos pos) {
        terrain.clearMissing();
        boolean dropped = land && terrain.getFluidState(pos.set(x, t, z)).is(FluidTags.WATER)
                || rules.malus(WalkRules.blockType(terrain, x, t, z)) != 0;
        if (terrain.missing() || terrain.nearAbsent(x, z, 1)) return WanderGrid.UNKNOWN;
        if (dropped) return WanderGrid.NOTHING;
        long key = BlockPos.asLong(x, t, z);
        int existing = index.get(key);
        if (existing >= 0) return existing;
        int added = targets.size();
        targets.add(key);
        scores.add(score(x, t, z));
        index.put(key, added);
        return added;
    }

    private float score(int x, int t, int z) {
        if (!(rules.mob() instanceof net.minecraft.world.entity.PathfinderMob mob)) return 0;
        return mob.getWalkTargetValue(new BlockPos(x, t, z), terrain.level());
    }

    private void fill(int x, int z, int value) {
        for (int y = 0; y < sizeY; y++) outcome[(y * sizeZ + (z - minZ)) * sizeX + (x - minX)] = value;
    }

    /** For tests: the outcomes of one column from bottom to top. */
    int[] column(int x, int z) {
        var values = new int[sizeY];
        for (int y = 0; y < sizeY; y++) values[y] = outcome[(y * sizeZ + (z - minZ)) * sizeX + (x - minX)];
        return values;
    }
}
