package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.SpawnerData.Body;
import dev.observatory.model.SpawnerData.CountBasis;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import javax.annotation.Nullable;

/**
 * The spawner's nearby limit, as Minecraft 1.21.1 {@code BaseSpawner} counts it: entities of exactly the new
 * mob's class whose bounding box touches the spawner block grown by its spawn range on every side. Once that
 * count reaches {@code MaxNearbyEntities}, a cycle ends without spawning and the timer resets.
 *
 * <p>The engine learns the class by creating the mob. This reads the class from mobs of the same type already in
 * the box instead, so it never creates an entity. Vanilla mob types each have their own class, so counting by
 * type is exact for them; a modded type that reuses another type's class is only caught when one of the
 * spawner's own kind is also in the box.
 */
final class SpawnerCount {
    private static final int MAX_ENTITY_SAMPLE = 1024;

    private SpawnerCount() {}

    /** The box mobs count in, as inclusive block bounds. */
    static BlockBounds box(BlockPos spawner, int range) {
        return new BlockBounds(spawner.getX() - range, spawner.getY() - range, spawner.getZ() - range,
                spawner.getX() + range, spawner.getY() + range, spawner.getZ() + range);
    }

    /** {@code new AABB(spawner).inflate(range)}, the engine's count volume. */
    static AABB volume(BlockPos spawner, int range) {
        return new AABB(spawner).inflate(range);
    }

    /** Counts the box, or returns {@link Result#UNAVAILABLE} when it isn't fully readable. */
    static Result count(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, SpawnerFit.Reach reach,
            BlockPos spawner, int range, @Nullable EntityType<?> type) {
        if (type == null || range < 0) return Result.UNAVAILABLE;
        AABB volume = volume(spawner, range);
        if (!reach.within(volume) || !SpawnerFit.Reach.loaded(terrain, volume)) return Result.UNAVAILABLE;
        var entities = new ArrayList<Entity>();
        level.getEntities(EntityTypeTest.forClass(Entity.class), volume, EntitySelector.NO_SPECTATORS, entities,
                MAX_ENTITY_SAMPLE);
        if (entities.size() >= MAX_ENTITY_SAMPLE) return Result.UNAVAILABLE;
        var classes = new HashSet<Class<?>>();
        for (Entity entity : entities) if (entity.getType() == type) classes.add(entity.getClass());
        var counted = new ArrayList<Entity>();
        for (Entity entity : entities) {
            if (entity.getType() == type || classes.contains(entity.getClass())) counted.add(entity);
        }
        var centre = volume.getCenter();
        counted.sort(Comparator.comparingDouble(entity -> entity.position().distanceToSqr(centre)));
        var bodies = new ArrayList<Body>();
        for (Entity entity : counted) {
            if (bodies.size() >= InspectionLimits.MAX_SPAWNER_BODIES) break;
            AABB box = entity.getBoundingBox();
            bodies.add(new Body((float) box.minX, (float) box.minY, (float) box.minZ,
                    (float) box.maxX, (float) box.maxY, (float) box.maxZ));
        }
        ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        CountBasis basis = ResourceLocation.DEFAULT_NAMESPACE.equals(key.getNamespace())
                ? CountBasis.VANILLA : CountBasis.MODDED;
        return new Result(counted.size(), List.copyOf(bodies), basis);
    }

    /** The count, up to {@link InspectionLimits#MAX_SPAWNER_BODIES} counted mobs nearest the box centre, and how. */
    record Result(int count, List<Body> bodies, CountBasis basis) {
        static final Result UNAVAILABLE = new Result(-1, List.of(), CountBasis.UNAVAILABLE);
    }
}
