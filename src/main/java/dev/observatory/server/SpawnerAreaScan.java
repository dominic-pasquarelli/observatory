package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.SpawnerData;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.model.SpawnerData.Site;
import dev.observatory.spawner.AttemptSpread;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nullable;

/**
 * Read-only check of one ordinary placed spawner: its settings, every block its random attempts can land in at
 * all three feet heights, its nearby-mob count box, the attempt odds, and the spawners near the viewer. The
 * spawner is the one the viewer chose, or without a choice the nearest loaded one.
 *
 * <p>Work runs in budgeted steps on the server thread: first the loaded chunks within the viewer's range are
 * searched for spawners, then the chosen one is read, then one attempt block is checked per step. Each block is
 * split into pieces weighted by where attempts land ({@link AttemptSpread}), cut wherever the mob's body meets a
 * block boundary or a nearby entity ({@link SpawnerFit#cuts}), so a wall that clips only the edge of a block shows
 * as a partial block with the share that really fits. Nothing here spawns, creates an entity, advances the spawner,
 * draws from the level's random source or loads a chunk.
 */
final class SpawnerAreaScan implements WorldScan {
    private static final int MAX_BLOCK_ENTITIES_PER_CHUNK = SpawnerRows.MAX_BLOCK_ENTITIES_PER_CHUNK;
    private static final int MAX_FOUND = 4096;

    private final BlockPos viewer;
    private final int viewerRadius;
    private final double viewerRadiusSquared;
    private final SpawnerFit.Reach reach;
    /** The spawner the viewer chose, or null to take the nearest. */
    @Nullable private final WorldTarget target;
    private final int firstChunkX;
    private final int firstChunkZ;
    private final int chunkColumns;
    private final int chunkCount;
    private int nextChunk;
    private boolean partial;
    private final List<BlockPos> found = new ArrayList<>();

    private boolean initialized;
    @Nullable private BlockPos chosen;
    private String note = "Looking for loaded monster spawners nearby.";
    @Nullable private SpawnerView legacy;
    @Nullable private BlockBounds attemptBounds;
    private List<Site> sites = List.of();

    @Nullable private EntityType<?> entityType;
    @Nullable private SpawnerRules rules;
    @Nullable private SpawnerFit fit;
    private SpawnerCount.Result count = SpawnerCount.Result.UNAVAILABLE;
    private boolean extraData;
    private boolean invalidSettings;
    private int range;
    private int requiredRange;
    private int radius;
    private int planned;
    private final List<Cell> cells = new ArrayList<>();
    private boolean unsupportedCells;
    private double fitSum;
    private double passSum;
    private double unknownSum;

    SpawnerAreaScan(ServerLevel level, BlockPos playerFeet, int radius, @Nullable WorldTarget target) {
        viewer = playerFeet.immutable();
        viewerRadius = Math.clamp(radius, 0, InspectionLimits.MAX_RADIUS);
        viewerRadiusSquared = (double) viewerRadius * viewerRadius;
        reach = new SpawnerFit.Reach(viewer, viewerRadiusSquared);
        this.target = target;
        firstChunkX = (viewer.getX() - viewerRadius) >> 4;
        firstChunkZ = (viewer.getZ() - viewerRadius) >> 4;
        chunkColumns = ((viewer.getX() + viewerRadius) >> 4) - firstChunkX + 1;
        int chunkRows = ((viewer.getZ() + viewerRadius) >> 4) - firstChunkZ + 1;
        chunkCount = chunkColumns * chunkRows;
    }

    @Override public boolean complete() { return initialized && cells.size() == planned; }

    @Override public void advance(ServerLevel level, long deadline, int maxSteps) {
        var terrain = new WorldAreaScan.LoadedTerrain(level, viewer, viewerRadiusSquared);
        for (int step = 0; step < maxSteps && !complete() && System.nanoTime() < deadline; step++) {
            if (nextChunk < chunkCount) findInNextChunk(terrain);
            else if (!initialized) inspect(level, terrain);
            else cells.add(checkNextCell(level, terrain));
        }
    }

    private void findInNextChunk(WorldAreaScan.LoadedTerrain terrain) {
        int x = firstChunkX + nextChunk % chunkColumns;
        int z = firstChunkZ + nextChunk / chunkColumns;
        nextChunk++;
        var chunk = terrain.chunk(x, z);
        if (chunk == null) {
            partial = true;
            return;
        }
        int inspected = 0;
        for (var entry : chunk.getBlockEntities().entrySet()) {
            if (inspected++ >= MAX_BLOCK_ENTITIES_PER_CHUNK) {
                partial = true;
                return;
            }
            BlockPos pos = entry.getKey();
            // Only the vanilla block entity: subclasses may run other spawning logic.
            if (!SpawnerRows.ordinary(chunk, pos, entry.getValue()) || viewer.distSqr(pos) > viewerRadiusSquared) continue;
            if (found.size() < MAX_FOUND) found.add(pos.immutable());
            else partial = true;
        }
    }

    private void inspect(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        initialized = true;
        // A chosen spawner is checked where it is, never swapped for another one.
        String problem = target == null ? null : targetProblem(level, terrain);
        chosen = target != null ? (problem == null ? new BlockPos(target.x(), target.y(), target.z()) : null)
                : found.stream().min(Comparator.comparingDouble((BlockPos pos) -> viewer.distSqr(pos))
                        .thenComparing(pos -> pos)).orElse(null);
        if (chosen != null && !(terrain.getBlockEntity(chosen) instanceof SpawnerBlockEntity
                && terrain.getBlockState(chosen).is(Blocks.SPAWNER))) {
            // Broken or replaced since the search found it.
            found.remove(chosen);
            chosen = null;
        }
        BlockPos anchor = chosen != null ? chosen : viewer;
        found.sort(Comparator.comparingDouble((BlockPos pos) -> anchor.distSqr(pos)).thenComparing(pos -> pos));
        sites = found.stream().limit(InspectionLimits.MAX_SPAWNER_SITES).map(pos -> site(level, terrain, pos)).toList();
        if (chosen == null) {
            note = problem != null ? problem : "No loaded ordinary monster spawner found within " + viewerRadius + " blocks.";
            return;
        }
        var spawner = ((SpawnerBlockEntity) terrain.getBlockEntity(chosen)).getSpawner();
        var data = spawner.nextSpawnData;
        CompoundTag entityTag = data == null ? null : data.getEntityToSpawn();
        String id = entityTag == null ? "" : entityTag.getString("id");
        ResourceLocation key = ResourceLocation.tryParse(id);
        entityType = id.isEmpty() || key == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(key).orElse(null);
        extraData = entityTag != null && entityTag.size() > 1;
        var custom = data == null ? null : data.getCustomSpawnRules().orElse(null);
        rules = SpawnerRules.of(level, entityType, entityTag, custom);
        boolean customPosition = entityTag != null && !entityTag.getList("Pos", Tag.TAG_DOUBLE).isEmpty();
        range = spawner.spawnRange;
        invalidSettings = spawner.spawnDelay < -1 || spawner.minSpawnDelay < 0 || spawner.maxSpawnDelay < 0
                || spawner.spawnCount < 0 || spawner.maxNearbyEntities < 0;
        requiredRange = spawner.requiredPlayerRange < 0 ? -1 : spawner.requiredPlayerRange;
        boolean active = isActive(level, chosen, spawner);
        count = SpawnerCount.count(level, terrain, reach, chosen, range, entityType);
        legacy = new SpawnerView(new Point(chosen.getX() + 0.5, chosen.getY() + 0.5, chosen.getZ() + 0.5),
                InspectionLimits.text(id), Math.max(-1, spawner.spawnDelay), Math.max(0, spawner.minSpawnDelay),
                Math.max(0, spawner.maxSpawnDelay), Math.max(0, spawner.spawnCount), Math.max(0, range),
                Math.max(0, spawner.requiredPlayerRange), count.count(), Math.max(0, spawner.maxNearbyEntities), active,
                customPosition, custom != null);
        if (customPosition || range < 0) {
            note = "This spawner has stored spawn positions or an unsupported spawn range, so its attempt blocks aren't shown.";
            return;
        }
        radius = Math.min(range, InspectionLimits.MAX_WORLD_RADIUS);
        attemptBounds = new BlockBounds(chosen.getX() - range, chosen.getY() - 1, chosen.getZ() - range,
                chosen.getX() + range, chosen.getY() + 1, chosen.getZ() + range);
        planned = SpawnerData.Check.planned(radius);
        var feet = new AABB(chosen.getX() - radius, chosen.getY() - 1, chosen.getZ() - radius,
                chosen.getX() + radius + 1, chosen.getY() + 2, chosen.getZ() + radius + 1);
        if (entityType != null) fit = SpawnerFit.capture(level, entityType, feet);
        note = noteFor();
    }

    /** Null when the chosen block may be checked; otherwise why not. */
    @Nullable
    private String targetProblem(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        if (!level.dimension().location().toString().equals(target.dimension())) {
            return "The chosen spawner is in another dimension. Pick a spawner here.";
        }
        var pos = new BlockPos(target.x(), target.y(), target.z());
        String at = pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        if (viewer.distSqr(pos) > viewerRadiusSquared) {
            return "The chosen spawner at " + at + " is outside the " + viewerRadius
                    + "-block inspection radius. Move closer or raise the radius.";
        }
        var chunk = level.isOutsideBuildHeight(pos) ? null : terrain.chunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return "The chosen spawner at " + at + " is not in a loaded chunk.";
        if (!SpawnerRows.ordinary(chunk, pos, chunk.getBlockEntities().get(pos))) {
            return "No ordinary monster spawner at " + at + ". It was removed or replaced, or is a kind this check "
                    + "doesn't cover.";
        }
        return null;
    }

    private String noteFor() {
        String text = range > radius ? "Showing the central part of this spawner's range. " : "";
        if (invalidSettings) text += "Invalid custom settings are shown at safe display limits. ";
        if (entityType == null) return text + "The next spawn entry has no known mob type.";
        if (!rules.modelled()) {
            return text + "This mob's spawn rules" + (extraData ? " with its extra entity data" : "")
                    + " aren't modelled; blocks show only where its body fits.";
        }
        return text + "Estimated from blocks, light and mobs at the time of the check. Mods can change spawning.";
    }

    private static boolean isActive(ServerLevel level, BlockPos pos, BaseSpawner spawner) {
        return level.hasNearbyAlivePlayer(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, spawner.requiredPlayerRange);
    }

    private Site site(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (!(terrain.getBlockEntity(pos) instanceof SpawnerBlockEntity block)) {
            return new Site(pos.getX(), pos.getY(), pos.getZ(), "", 0, false);
        }
        var spawner = block.getSpawner();
        var data = spawner.nextSpawnData;
        String id = data == null ? "" : data.getEntityToSpawn().getString("id");
        int siteRange = spawner.requiredPlayerRange < 0 ? -1 : spawner.requiredPlayerRange;
        return new Site(pos.getX(), pos.getY(), pos.getZ(), InspectionLimits.text(id), siteRange,
                isActive(level, pos, spawner));
    }

    private Cell checkNextCell(ServerLevel level, WorldAreaScan.LoadedTerrain terrain) {
        int index = cells.size();
        int width = 2 * radius + 1;
        int plane = width * width;
        int dy = index / plane - 1;
        int dz = index % plane / width - radius;
        int dx = index % width - radius;
        int x = chosen.getX() + dx, y = chosen.getY() + dy, z = chosen.getZ() + dz;
        double weight = AttemptSpread.blockShare(dx, dy, dz, range);
        try {
            Cell cell = checkCell(level, terrain, dx, dz, x, y, z, weight);
            if (cell.kind() == Kind.UNKNOWN) unknownSum += weight;
            return cell;
        } catch (RuntimeException exception) {
            // Some modded block shapes or light reads need a live Level. Their blocks stay unknown.
            unsupportedCells = true;
            unknownSum += weight;
            return new Cell(x, y, z, Kind.UNKNOWN, Kind.UNKNOWN, 0, 0);
        }
    }

    private Cell checkCell(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, int dx, int dz,
            int x, int y, int z, double weight) {
        if (entityType == null || fit == null) return new Cell(x, y, z, Kind.UNKNOWN, Kind.UNKNOWN, 0, 0);
        var alongX = AttemptSpread.strips(dx, range, fit.cuts(x, true, z));
        var alongZ = AttemptSpread.strips(dz, range, fit.cuts(z, false, x));
        double total = 0, fits = 0;
        var failing = new double[Kind.values().length];
        for (int i = 0; i < alongX.size(); i++) {
            for (int j = 0; j < alongZ.size(); j++) {
                double share = alongX.shares()[i] * alongZ.shares()[j];
                if (share <= 0) continue;
                total += share;
                Kind result = fit.test(terrain, reach, chosen.getX() + alongX.points()[i], y,
                        chosen.getZ() + alongZ.points()[j]);
                if (result == Kind.UNKNOWN) return new Cell(x, y, z, Kind.UNKNOWN, Kind.UNKNOWN, 0, 0);
                if (result == Kind.PASSES) fits += share;
                else failing[result.ordinal()] += share;
            }
        }
        if (total <= 0) return new Cell(x, y, z, Kind.UNKNOWN, Kind.UNKNOWN, 0, 0);
        double fitShare = Math.min(1, fits / total);
        Kind blockedBy = Kind.BLOCKS;
        for (Kind kind : Kind.values()) if (failing[kind.ordinal()] > failing[blockedBy.ordinal()]) blockedBy = kind;
        fitSum += weight * fitShare;
        var verdict = rules.check(level, terrain, new BlockPos(x, y, z));
        int fitByte = share(fitShare), ruleByte = verdict.known() ? share(verdict.chance()) : 0;
        if (fitShare <= 0) return new Cell(x, y, z, blockedBy, blockedBy, 0, ruleByte);
        if (!rules.modelled()) {
            return new Cell(x, y, z, Kind.NOT_MODELLED, fitShare < 1 ? blockedBy : Kind.NOT_MODELLED, fitByte, 0);
        }
        // Unsettled light: the caller counts the block's attempts as unknown.
        if (!verdict.known()) return new Cell(x, y, z, Kind.UNKNOWN, Kind.UNKNOWN, fitByte, 0);
        passSum += weight * fitShare * verdict.chance();
        if (verdict.chance() <= 0) return new Cell(x, y, z, verdict.reason(), verdict.reason(), fitByte, 0);
        if (fitShare >= 1 && verdict.chance() >= 1) return new Cell(x, y, z, Kind.PASSES, Kind.PASSES, 255, 255);
        Kind limit = 1 - fitShare >= 1 - verdict.chance() ? blockedBy : verdict.reason();
        return new Cell(x, y, z, Kind.PARTIAL, limit, fitByte, ruleByte);
    }

    /** A share in 0..255 that keeps 0 and 1 exact, so a partial share never rounds to none or all. */
    static int share(double value) {
        if (value <= 0) return 0;
        if (value >= 1) return 255;
        return Math.clamp(Math.round(value * 255), 1, 254);
    }

    private SpawnerData.Check check() {
        if (chosen == null || legacy == null) return null;
        boolean done = complete() && planned > 0;
        double covered = 0;
        for (int offset = -radius; offset <= radius; offset++) covered += AttemptSpread.cellShare(offset, Math.max(0, range));
        double beyond = planned > 0 ? Math.max(0, 1 - covered * covered) : 1;
        boolean passKnown = done && rules != null && rules.modelled();
        var countBox = range >= 0 ? SpawnerCount.box(chosen, range) : null;
        return new SpawnerData.Check(new BlockPoint(chosen.getX(), chosen.getY(), chosen.getZ()), target != null,
                rules == null ? Rules.NO_ENTITY : rules.rules(), extraData, requiredRange, count.basis(), countBox,
                count.bodies(), radius, cells, planned, passKnown ? (float) Math.min(1, passSum) : -1,
                done ? (float) Math.min(1, fitSum) : -1,
                done ? (float) Math.min(1, unknownSum + beyond) : -1, rules != null && rules.lightSampled(),
                sites, found.size());
    }

    @Override public WorldOverlay snapshot() {
        String summary = note + (partial ? " Search coverage is partial." : "")
                + (unsupportedCells ? " Some modded blocks couldn't be checked." : "");
        var check = check();
        BlockPos origin = chosen != null ? chosen : viewer;
        var view = legacy == null ? null : new SpawnerView(legacy.center(), legacy.entityId(), legacy.delay(),
                legacy.minDelay(), legacy.maxDelay(), legacy.spawnCount(), legacy.spawnRange(), legacy.activationRange(),
                legacy.nearbyCount(), legacy.nearbyLimit(), legacy.active(), legacy.customPosition(),
                legacy.customRules(), check);
        return new WorldOverlay(WorldLayer.SPAWNER, new Point(origin.getX(), origin.getY(), origin.getZ()), radius,
                SpawnerData.legacyTiles(check), complete(), InspectionLimits.text(summary))
                .withAttemptBounds(attemptBounds).withSpawner(view);
    }
}
