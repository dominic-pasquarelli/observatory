package dev.observatory.server;

import dev.observatory.model.InspectionData;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.PoiView;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.goal.BreedGoal;
import net.minecraft.world.entity.ai.goal.FollowParentGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.TemptGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** All methods run on the owning server thread and only copy observed state. */
public final class MobInspector {
    private MobInspector() {}

    public static Mob selected(ServerPlayer player, UUID id, int radius) {
        if (id == null) return null;
        var entity = player.serverLevel().getEntity(id);
        return entity instanceof Mob mob && mob.isAlive()
                && mob.distanceToSqr(player) <= (double) radius * radius ? mob : null;
    }

    public static boolean supportsGroundScan(Mob mob) {
        return supportsGroundScan(mob, mob.getNavigation());
    }

    private static boolean supportsGroundScan(Mob mob, PathNavigation navigation) {
        // Ambient and flying mobs can inherit an unused default ground navigator.
        return mob instanceof PathfinderMob && navigation instanceof GroundPathNavigation;
    }

    public static Snapshot snapshot(ServerPlayer player, int radius, int maximum,
            UUID selectedId, InspectionData.AreaScan scan) {
        ServerLevel level = player.serverLevel();
        List<Mob> nearby = level.getEntitiesOfClass(Mob.class,
                player.getBoundingBox().inflate(radius), entity -> entity.isAlive()
                        && entity.distanceToSqr(player) <= (double) radius * radius);
        nearby.sort(Comparator.<Mob>comparingInt(v -> v.getUUID().equals(selectedId) ? 0 : 1)
                .thenComparingDouble(v -> v.distanceToSqr(player)));
        int cap = Math.clamp(maximum, 1, InspectionLimits.MAX_MOBS);
        boolean truncated = nearby.size() > cap;
        List<MobView> views = new ArrayList<>();
        for (Mob mob : nearby.subList(0, Math.min(cap, nearby.size()))) {
            views.add(view(mob, mob.getUUID().equals(selectedId)));
        }

        // Read only POIs referenced by observed assignments. Broad POI queries can
        // lazy-load storage sections; this first collector deliberately avoids them.
        var pois = new LinkedHashMap<BlockPos, PoiView>();
        for (MobView mob : views) {
            for (Destination destination : mob.destinations()) {
                if (!destination.dimension().equals(level.dimension().location().toString())) continue;
                BlockPos pos = new BlockPos(destination.x(), destination.y(), destination.z());
                if (pos.distSqr(player.blockPosition()) > (double) radius * radius
                        || !loaded(level, pos) || pois.containsKey(pos)) continue;
                // World chunk is already available. getType/getFreeTickets only
                // inspect its POI section; no take/release or navigation is invoked.
                level.getPoiManager().getType(pos).ifPresent(type -> {
                    String key = type.unwrapKey().map(k -> k.location().toString()).orElse("unknown");
                    pois.put(pos, new PoiView(InspectionLimits.text(key), pos.getX(), pos.getY(),
                            pos.getZ(), level.getPoiManager().getFreeTickets(pos)));
                });
                if (pois.size() >= InspectionLimits.MAX_POIS) break;
            }
        }

        String message = "Live observations of loaded mobs.";
        if (truncated) message += " Nearby list limited to " + cap + " mobs. Narrow the radius or select a mob directly.";
        if (selectedId != null && views.stream().noneMatch(v -> v.id().equals(selectedId))) {
            message += " Selection is unloaded, unavailable, or outside the radius.";
        }
        return new Snapshot(level.getGameTime(), level.getDayTime(),
                level.dimension().location().toString(), "ok", InspectionLimits.text(message),
                views, List.copyOf(pois.values()), scan);
    }

    static boolean loaded(ServerLevel level, BlockPos pos) {
        return pos.getY() >= level.getMinBuildHeight() && pos.getY() < level.getMaxBuildHeight()
                && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static MobView view(Mob mob, boolean detailed) {
        Brain<?> brain = mob.getBrain();
        var navigation = mob.getNavigation();
        Path path = navigation == null ? null : navigation.getPath();
        Path activePath = path != null && !path.isDone() ? path : null;
        List<Point> points = new ArrayList<>();
        int pathIndex = 0;
        List<String> notes = new ArrayList<>();
        if (activePath != null) {
            // Match the navigation waypoints for wider bodies, and keep the next
            // waypoint visible when serving only a window of a long route.
            int start = activePath.getNodeCount() > InspectionLimits.MAX_PATH_NODES
                    ? Math.max(0, activePath.getNextNodeIndex() - 1) : 0;
            int end = Math.min(activePath.getNodeCount(), start + InspectionLimits.MAX_PATH_NODES);
            for (int i = start; i < end; i++) {
                points.add(point(activePath.getEntityPosAtNode(mob, i)));
            }
            pathIndex = activePath.getNextNodeIndex() - start;
            if (detailed && activePath.getNodeCount() > points.size()) {
                notes.add("Showing a window around current path progress.");
            }
            if (detailed && !activePath.canReach()) {
                notes.add("The active path stops short of its requested destination.");
            }
        }

        List<Destination> destinations = new ArrayList<>();
        List<ScheduleEntry> schedule = new ArrayList<>();
        int food = 0;
        boolean canBreed = false;
        String profession = "";
        if (mob instanceof Villager villager) {
            destination(destinations, brain, MemoryModuleType.HOME, "home");
            destination(destinations, brain, MemoryModuleType.JOB_SITE, "work");
            destination(destinations, brain, MemoryModuleType.MEETING_POINT, "meeting");
            destination(destinations, brain, MemoryModuleType.POTENTIAL_JOB_SITE, "potential_work");
            profession = InspectionLimits.text(BuiltInRegistries.VILLAGER_PROFESSION
                    .getKey(villager.getVillagerData().getProfession()).toString());
            for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
                ItemStack stack = villager.getInventory().getItem(slot);
                food += Villager.FOOD_POINTS.getOrDefault(stack.getItem(), 0) * stack.getCount();
            }
            canBreed = villager.canBreed();
            if (detailed) sampleVillager(villager, schedule, notes);
        } else if (mob instanceof Animal animal) {
            canBreed = animal.getAge() == 0 && animal.isInLove();
            if (detailed) notes.add(animal.isInLove()
                    ? "In love mode. A compatible partner is still required."
                    : "Love mode is inactive.");
        }

        boolean ground = supportsGroundScan(mob, navigation);
        String movementGoal = activeMovementGoal(mob);
        Movement movement = movement(mob, brain, activePath, movementGoal);
        if (detailed) {
            if (!movementGoal.isEmpty()) notes.add("Running movement goal: " + movementGoal + ".");
            if (mob.hasRestriction()) {
                BlockPos center = mob.getRestrictCenter();
                notes.add("AI restriction: radius " + mob.getRestrictRadius() + " around " + center.toShortString() + ".");
            }
            if (mob.isLeashed()) notes.add("Leashed. Tether behavior can limit movement further.");
        }
        String activity = brain.getActiveNonCoreActivity()
                .map(value -> BuiltInRegistries.ACTIVITY.getKey(value).toString())
                .orElse(movementGoal.isEmpty() ? "unknown" : movementGoal);
        return new MobView(mob.getUUID(), mob.getId(), InspectionLimits.text(mob.getName().getString()),
                profession, point(mob.position()), InspectionLimits.text(activity),
                mob instanceof AgeableMob ageable ? ageable.getAge() : 0, food,
                mob.isSleeping(), canBreed, destinations, points, pathIndex, schedule,
                notes.stream().limit(InspectionLimits.MAX_NOTES).map(InspectionLimits::text).toList(),
                InspectionLimits.text(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString()),
                category(mob, ground), ground ? "ground" : "other",
                InspectionLimits.text(movement.label()), movement.target(), mob.getHealth(), mob.getMaxHealth());
    }

    private static void sampleVillager(Villager villager, List<ScheduleEntry> schedule, List<String> notes) {
        Brain<Villager> brain = villager.getBrain();
        for (int tick = 0; tick < 24000; tick += 1000) {
            var activity = brain.getSchedule().getActivityAt(tick);
            schedule.add(new ScheduleEntry(tick, activity == null ? "unknown"
                    : InspectionLimits.text(BuiltInRegistries.ACTIVITY.getKey(activity).toString())));
        }
        notes.add("Schedule sampled each game hour.");
        notes.add("Food units count carried items. Internal food is a separate value.");
        notes.add("Breeding also requires a partner and an available reachable bed.");
        notes.add(villager.wantsToSpawnGolem(villager.level().getGameTime())
                ? "Willing to summon a golem. Group and location checks still apply."
                : "Currently unwilling to summon a golem.");
        if (brain.getMemories().containsKey(MemoryModuleType.LAST_SLEPT)) {
            brain.getMemory(MemoryModuleType.LAST_SLEPT).ifPresent(last -> notes.add("Last slept at game tick " + last + "."));
        }
    }

    private static String category(Mob mob, boolean ground) {
        if (mob instanceof Villager) return "villager";
        if (mob instanceof Enemy || mob.getType().getCategory() == MobCategory.MONSTER) return "hostile";
        if (mob instanceof Animal && ground) return "livestock";
        return "other";
    }

    private static String activeMovementGoal(Mob mob) {
        if (mob.isNoAi()) return "";
        for (var active : mob.goalSelector.getAvailableGoals()) {
            if (!active.isRunning() || !active.getFlags().contains(Goal.Flag.MOVE)) continue;
            Goal goal = active.getGoal();
            if (goal instanceof RandomStrollGoal) return "Wandering";
            if (goal instanceof PanicGoal) return "Panicking";
            if (goal instanceof TemptGoal) return "Following a held item";
            if (goal instanceof FollowParentGoal) return "Following parent";
            if (goal instanceof BreedGoal) return "Seeking a mate";
            String name = goal.getClass().getSimpleName();
            return name.isEmpty() ? "Custom movement" : name;
        }
        return "";
    }

    private static Movement movement(Mob mob, Brain<?> brain, Path activePath, String goal) {
        if (!mob.isNoAi() && brain.getMemories().containsKey(MemoryModuleType.WALK_TARGET)) {
            var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
            if (walk.isPresent()) {
                var tracker = walk.get().getTarget();
                if (!(tracker instanceof EntityTracker entity) || entity.getEntity().level() == mob.level()) {
                    Vec3 target = tracker.currentPosition();
                    if (Double.isFinite(target.x) && Double.isFinite(target.y) && Double.isFinite(target.z)) {
                        return new Movement("Remembered walk target", point(target));
                    }
                }
            }
        }
        if (activePath != null && activePath.getTarget() != null) {
            String label = activePath.canReach() ? "Path destination" : "Requested destination (partial path)";
            if (!goal.isEmpty()) label = goal + " · " + label;
            return new Movement(label, point(Vec3.atBottomCenterOf(activePath.getTarget())));
        }
        var target = mob.isNoAi() ? null : mob.getTarget();
        if (target != null && target.isAlive() && target.level() == mob.level()) {
            return new Movement("Attack target", point(target.position()));
        }
        if (mob.isNoAi()) return new Movement("AI disabled", null);
        return new Movement(goal.isEmpty() ? "No observed movement target" : goal, null);
    }

    private static Point point(Vec3 vector) {
        return new Point(vector.x, vector.y, vector.z);
    }

    private static void destination(List<Destination> output, Brain<?> brain,
            MemoryModuleType<GlobalPos> memory, String kind) {
        // Modified brains can omit modules. Check registration before reading.
        if (!brain.getMemories().containsKey(memory)) return;
        brain.getMemory(memory).ifPresent(value -> output.add(new Destination(kind,
                value.dimension().location().toString(), value.pos().getX(), value.pos().getY(), value.pos().getZ())));
    }

    private record Movement(String label, Point target) {}
}
