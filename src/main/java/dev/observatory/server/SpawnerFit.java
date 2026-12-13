package dev.observatory.server;

import dev.observatory.model.SpawnerData.Kind;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Whether a new mob's body fits at one attempt position, in the order Minecraft 1.21.1 and NeoForge 21.1.265
 * test it: {@code noCollision} of the type's spawn box against blocks and solid entities, then the new mob's
 * {@code checkSpawnObstruction}: no fluid in its bounding box and no entity that blocks spawning overlapping it.
 *
 * <p>Living mobs and players block spawning ({@code Entity.blocksBuilding}), so a crowd in the spawn room takes
 * up the positions it stands in. Entities are read once, when the check starts, and later tests use those boxes.
 * Blocks are read through {@link WorldAreaScan.LoadedTerrain}, which never loads a chunk.
 */
final class SpawnerFit {
    private static final int MAX_ENTITY_SAMPLE = 256;
    /** Wider or taller custom entities can't be classified from the bounded entity sample. */
    private static final double MAX_WIDTH = 4, MAX_HEIGHT = 8;
    /** Quarters, the grid every column is cut at; {@link #cuts} adds the exact edges on top. */
    private static final int BASE_STRIPS = 4;
    private static final int MAX_CUTS = 15;
    private static final int CROWD_STRIPS = 16;
    /** Cuts closer than this to a block face add a sample without changing any answer. */
    private static final double CUT_EPSILON = 1.0E-6;

    private final EntityType<?> type;
    private final double spawnHalf;
    private final double bodyHalf;
    private final List<AABB> colliders;
    private final List<AABB> blockers;
    private final boolean complete;

    private SpawnerFit(EntityType<?> type, List<AABB> colliders, List<AABB> blockers, boolean complete) {
        this.type = type;
        spawnHalf = type.getSpawnAABB(0, 0, 0).getXsize() / 2;
        bodyHalf = type.getDimensions().width() / 2.0;
        this.colliders = colliders;
        this.blockers = blockers;
        this.complete = complete;
    }

    /**
     * Reads the entities that could touch a body whose feet lie anywhere in {@code feet}. The spawn box can be
     * larger than the body: a magma cube's is four times its size.
     */
    static SpawnerFit capture(ServerLevel level, EntityType<?> type, AABB feet) {
        AABB spawn = type.getSpawnAABB(0, 0, 0);
        double width = Math.max(type.getWidth(), spawn.getXsize());
        double height = Math.max(type.getHeight(), spawn.getYsize());
        boolean sized = width <= MAX_WIDTH && height <= MAX_HEIGHT;
        var reach = feet.expandTowards(0, Math.min(height, MAX_HEIGHT), 0).inflate(Math.min(width, MAX_WIDTH) / 2 + 0.01);
        var entities = new ArrayList<Entity>();
        level.getEntities(EntityTypeTest.forClass(Entity.class), reach, EntitySelector.NO_SPECTATORS, entities,
                MAX_ENTITY_SAMPLE);
        var colliders = new ArrayList<AABB>();
        var blockers = new ArrayList<AABB>();
        for (Entity entity : entities) {
            if (entity.isRemoved()) continue;
            if (entity.canBeCollidedWith()) colliders.add(entity.getBoundingBox());
            if (entity.blocksBuilding) blockers.add(entity.getBoundingBox());
        }
        return new SpawnerFit(type, List.copyOf(colliders), List.copyOf(blockers),
                sized && entities.size() < MAX_ENTITY_SAMPLE);
    }

    /**
     * Where across the block column at {@code block} on one axis ({@code onX} for X, else Z) this mob's result can
     * change, as increasing fractions of the block. {@code otherBlock} is the column's block on the other axis.
     *
     * <p>Full blocks and fluids change the result where an edge of the spawn box or body crosses a block boundary,
     * which happens at the same fractions in every column; each captured entity changes it where an edge meets
     * that entity's box. Between two cuts those tests give one answer, so testing each piece's middle is exact for
     * them. The base grid of quarters bounds the error from partial block shapes such as slabs and fences. A crowd
     * that would need more cuts than {@link #MAX_CUTS} falls back to sixteenths.
     */
    double[] cuts(int block, boolean onX, int otherBlock) {
        var found = new TreeSet<Double>();
        for (int i = 1; i < BASE_STRIPS; i++) found.add((double) i / BASE_STRIPS);
        for (double half : new double[] {spawnHalf, bodyHalf}) {
            addFraction(found, half - Math.floor(half));
            addFraction(found, -half - Math.floor(-half));
        }
        double near = Math.max(spawnHalf, bodyHalf) + 0.01;
        addEntityCuts(found, colliders, spawnHalf, block, onX, otherBlock, near);
        addEntityCuts(found, blockers, bodyHalf, block, onX, otherBlock, near);
        if (found.size() > MAX_CUTS) {
            var even = new double[CROWD_STRIPS - 1];
            for (int i = 1; i < CROWD_STRIPS; i++) even[i - 1] = (double) i / CROWD_STRIPS;
            return even;
        }
        return found.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static void addEntityCuts(TreeSet<Double> found, List<AABB> boxes, double half, int block,
            boolean onX, int otherBlock, double near) {
        for (AABB box : boxes) {
            // Entities beside this column on the other axis can't touch a body inside it.
            double otherMin = onX ? box.minZ : box.minX, otherMax = onX ? box.maxZ : box.maxX;
            if (otherMax < otherBlock - near || otherMin > otherBlock + 1 + near) continue;
            addFraction(found, (onX ? box.minX : box.minZ) - half - block);
            addFraction(found, (onX ? box.maxX : box.maxZ) + half - block);
        }
    }

    private static void addFraction(TreeSet<Double> found, double fraction) {
        if (fraction > CUT_EPSILON && fraction < 1 - CUT_EPSILON) found.add(fraction);
    }

    /** Whether the entity sample was complete and the type small enough for every result to be known. */
    boolean complete() { return complete; }

    /**
     * What a body at this attempt position meets: {@link Kind#PASSES} when it fits, else the first failing test, or
     * {@link Kind#UNKNOWN} when blocks it touches are unloaded or outside the viewer's range.
     */
    Kind test(WorldAreaScan.LoadedTerrain terrain, Reach reach, double x, int y, double z) {
        if (!complete) return Kind.UNKNOWN;
        AABB spawnBox = type.getSpawnAABB(x, y, z);
        AABB body = type.getDimensions().makeBoundingBox(x, y, z);
        AABB region = spawnBox.minmax(body).inflate(1.01);
        if (!reach.covers(terrain, region)) return Kind.UNKNOWN;
        terrain.beginSample();
        boolean blocked = !terrain.noBlockCollision(null, spawnBox);
        if (terrain.hasMissingData()) return Kind.UNKNOWN;
        if (blocked) return Kind.BLOCKS;
        AABB touching = spawnBox.inflate(1.0E-7);
        for (AABB collider : colliders) if (collider.intersects(touching)) return Kind.COLLIDER;
        boolean liquid = containsLiquid(terrain, body);
        if (terrain.hasMissingData()) return Kind.UNKNOWN;
        if (liquid) return Kind.LIQUID;
        for (AABB blocker : blockers) if (blocker.intersects(body)) return Kind.MOB_IN_WAY;
        return Kind.PASSES;
    }

    /** {@code LevelReader.containsAnyLiquid}: every block the box touches, by floor and ceiling. */
    private static boolean containsLiquid(WorldAreaScan.LoadedTerrain terrain, AABB box) {
        var pos = new BlockPos.MutableBlockPos();
        for (int x = Mth.floor(box.minX); x < Mth.ceil(box.maxX); x++) {
            for (int y = Mth.floor(box.minY); y < Mth.ceil(box.maxY); y++) {
                for (int z = Mth.floor(box.minZ); z < Mth.ceil(box.maxZ); z++) {
                    if (!terrain.getFluidState(pos.set(x, y, z)).isEmpty()) return true;
                }
            }
        }
        return false;
    }

    /** Which boxes the check may read: within the viewer's inspection sphere and in loaded chunks. */
    record Reach(BlockPos viewer, double radiusSquared) {
        boolean covers(WorldAreaScan.LoadedTerrain terrain, AABB area) {
            return within(area) && loaded(terrain, area);
        }

        boolean within(AABB area) {
            double x = Math.max(Math.abs(area.minX - viewer.getX()), Math.abs(area.maxX - viewer.getX()));
            double y = Math.max(Math.abs(area.minY - viewer.getY()), Math.abs(area.maxY - viewer.getY()));
            double z = Math.max(Math.abs(area.minZ - viewer.getZ()), Math.abs(area.maxZ - viewer.getZ()));
            return x * x + y * y + z * z <= radiusSquared;
        }

        static boolean loaded(WorldAreaScan.LoadedTerrain terrain, AABB area) {
            for (int x = Mth.floor(area.minX) >> 4; x <= Mth.floor(area.maxX) >> 4; x++) {
                for (int z = Mth.floor(area.minZ) >> 4; z <= Mth.floor(area.maxZ) >> 4; z++) {
                    if (terrain.chunk(x, z) == null) return false;
                }
            }
            return true;
        }
    }
}
