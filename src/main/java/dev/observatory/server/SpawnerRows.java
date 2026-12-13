package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerList;
import dev.observatory.model.InspectionData.SpawnerRow;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nullable;

/**
 * The loaded ordinary monster spawners around a viewer, as light rows for the Nearby list.
 *
 * <p>Runs on the server thread with every snapshot, so it reads only chunks that are already
 * loaded, a bounded number of block entities in each, and a few stored fields of each spawner.
 * It asks for no chunk, searches for no entity and changes nothing; the full check of one
 * spawner is {@link SpawnerAreaScan}.
 */
final class SpawnerRows {
    /** Block entities read in one chunk before the result is marked incomplete. */
    static final int MAX_BLOCK_ENTITIES_PER_CHUNK = 256;

    private record Found(BlockPos pos, SpawnerBlockEntity block, double distanceSquared) {}

    private static final Comparator<Found> NEAREST = Comparator.comparingDouble(Found::distanceSquared)
            .thenComparing(Found::pos);

    private SpawnerRows() {}

    /** Rows for a snapshot. A world that can't be read safely gives an empty list, never a failed snapshot. */
    static SpawnerList forSnapshot(ServerLevel level, BlockPos viewer, int radius) {
        try {
            return collect(level, viewer, radius);
        } catch (RuntimeException failure) {
            ScanFailures.report("spawner rows", "viewer at " + viewer.toShortString(), failure);
            return SpawnerList.EMPTY;
        }
    }

    /** The nearest {@link InspectionLimits#MAX_SPAWNER_ROWS} spawners within {@code radius} blocks of {@code viewer}. */
    static SpawnerList collect(ServerLevel level, BlockPos viewer, int radius) {
        int reach = Math.clamp(radius, 0, InspectionLimits.MAX_RADIUS);
        double reachSquared = (double) reach * reach;
        var found = new ArrayList<Found>();
        boolean incomplete = false;
        var chunks = level.getChunkSource();
        for (int x = (viewer.getX() - reach) >> 4; x <= (viewer.getX() + reach) >> 4; x++) {
            for (int z = (viewer.getZ() - reach) >> 4; z <= (viewer.getZ() + reach) >> 4; z++) {
                // Only a chunk that is already loaded; an absent one is left alone.
                LevelChunk chunk = chunks.getChunkNow(x, z);
                if (chunk == null) continue;
                int inspected = 0;
                for (var entry : chunk.getBlockEntities().entrySet()) {
                    if (inspected++ >= MAX_BLOCK_ENTITIES_PER_CHUNK) {
                        incomplete = true;
                        break;
                    }
                    BlockPos pos = entry.getKey();
                    double distanceSquared = viewer.distSqr(pos);
                    if (distanceSquared <= reachSquared && ordinary(chunk, pos, entry.getValue())) {
                        found.add(new Found(pos.immutable(), (SpawnerBlockEntity) entry.getValue(), distanceSquared));
                    }
                }
            }
        }
        found.sort(NEAREST);
        int count = Math.min(found.size(), InspectionLimits.MAX_SPAWNER_ROWS);
        List<SpawnerRow> rows = new ArrayList<>(count);
        for (Found spawner : found.subList(0, count)) rows.add(row(level, spawner.pos(), spawner.block().getSpawner()));
        return new SpawnerList(rows, incomplete || found.size() > count);
    }

    /**
     * True for a placed vanilla spawner block with exactly the vanilla block entity. Trial
     * spawners and modded subclasses are different classes and are left out.
     */
    static boolean ordinary(LevelChunk chunk, BlockPos pos, @Nullable BlockEntity blockEntity) {
        return blockEntity != null && blockEntity.getClass() == SpawnerBlockEntity.class && !blockEntity.isRemoved()
                && chunk.getBlockState(pos).is(Blocks.SPAWNER);
    }

    /** The stored type of the next spawn, or blank. Reads the field so an unset entry is not created. */
    static String entityId(BaseSpawner spawner) {
        var data = spawner.nextSpawnData;
        return data == null ? "" : InspectionLimits.text(data.getEntityToSpawn().getString("id"));
    }

    private static SpawnerRow row(ServerLevel level, BlockPos pos, BaseSpawner spawner) {
        int range = spawner.requiredPlayerRange;
        // The spawner's own activation test: a list of players, not an entity search.
        boolean active = level.hasNearbyAlivePlayer(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, range);
        return new SpawnerRow(new BlockPoint(pos.getX(), pos.getY(), pos.getZ()), entityId(spawner),
                Math.max(-1, spawner.spawnDelay), Math.max(0, range), active);
    }
}
