package dev.observatory.server;

import dev.observatory.model.InspectionData;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.PoiView;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.VillagerView;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** All methods run on the owning server thread and only copy observed state. */
public final class VillagerInspector {
    private VillagerInspector() {}

    public static Villager selected(ServerPlayer player, UUID id, int radius) {
        if (id == null) return null;
        var entity = player.serverLevel().getEntity(id);
        return entity instanceof Villager villager && villager.isAlive()
                && villager.distanceToSqr(player) <= (double) radius * radius ? villager : null;
    }

    public static Snapshot snapshot(ServerPlayer player, int radius, int maximum,
            UUID selectedId, InspectionData.AreaScan scan) {
        ServerLevel level = player.serverLevel();
        List<Villager> nearby = level.getEntitiesOfClass(Villager.class,
                player.getBoundingBox().inflate(radius), entity -> entity.isAlive()
                        && entity.distanceToSqr(player) <= (double) radius * radius);
        nearby.sort(Comparator.<Villager>comparingInt(v -> v.getUUID().equals(selectedId) ? 0 : 1)
                .thenComparingDouble(v -> v.distanceToSqr(player)));
        int cap = Math.clamp(maximum, 1, InspectionLimits.MAX_VILLAGERS);
        boolean truncated = nearby.size() > cap;
        List<VillagerView> views = new ArrayList<>();
        for (Villager villager : nearby.subList(0, Math.min(cap, nearby.size()))) {
            views.add(view(villager, villager.getUUID().equals(selectedId)));
        }

        // Read only POIs referenced by observed assignments. Broad POI queries can
        // lazy-load storage sections; this first collector deliberately avoids them.
        var pois = new LinkedHashMap<BlockPos, PoiView>();
        for (VillagerView villager : views) {
            for (Destination destination : villager.destinations()) {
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

        String message = "Live server observations. POIs show nearby observed assignments only.";
        if (truncated) message += " Villager limit reached.";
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

    private static VillagerView view(Villager villager, boolean detailed) {
        Brain<Villager> brain = villager.getBrain();
        var destinations = new ArrayList<Destination>();
        destination(destinations, brain, MemoryModuleType.HOME, "home");
        destination(destinations, brain, MemoryModuleType.JOB_SITE, "work");
        destination(destinations, brain, MemoryModuleType.MEETING_POINT, "meeting");
        destination(destinations, brain, MemoryModuleType.POTENTIAL_JOB_SITE, "potential_work");

        List<Point> points = new ArrayList<>();
        Path path = villager.getNavigation().getPath();
        int pathIndex = 0;
        List<String> notes = new ArrayList<>();
        if (path != null && !path.isDone()) {
            int count = Math.min(path.getNodeCount(), InspectionLimits.MAX_PATH_NODES);
            for (int i = 0; i < count; i++) {
                Node node = path.getNode(i);
                points.add(new Point(node.x + 0.5, node.y, node.z + 0.5));
            }
            pathIndex = Math.min(path.getNextNodeIndex(), points.size());
            if (path.getNodeCount() > count) notes.add("Live path is truncated to the protocol limit.");
        } else {
            notes.add("No active navigation path; this does not prove a destination unreachable.");
        }

        List<ScheduleEntry> schedule = new ArrayList<>();
        if (detailed) {
            for (int tick = 0; tick < 24000; tick += 1000) {
                var activity = brain.getSchedule().getActivityAt(tick);
                schedule.add(new ScheduleEntry(tick, activity == null ? "unknown"
                        : InspectionLimits.text(BuiltInRegistries.ACTIVITY.getKey(activity).toString())));
            }
            notes.add("Schedule is sampled each game hour; preview is not a future movement simulation.");
            notes.add("Food units count carried items only; stored internal food is not exposed.");
            notes.add("Breeding flag is live readiness; free reachable beds and a partner are separate requirements.");
            notes.add(villager.wantsToSpawnGolem(villager.level().getGameTime())
                    ? "Live golem willingness: yes; spawn location and group checks are not evaluated."
                    : "Live golem willingness: no; spawn location and group checks are not evaluated.");
            if (brain.getMemories().containsKey(MemoryModuleType.LAST_SLEPT)) {
                brain.getMemory(MemoryModuleType.LAST_SLEPT).ifPresent(last -> notes.add(
                        "Last slept at game tick " + last + "."));
            }
        }

        int food = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            food += Villager.FOOD_POINTS.getOrDefault(stack.getItem(), 0) * stack.getCount();
        }
        String activity = brain.getActiveNonCoreActivity()
                .map(value -> BuiltInRegistries.ACTIVITY.getKey(value).toString()).orElse("unknown");
        return new VillagerView(villager.getUUID(), villager.getId(),
                InspectionLimits.text(villager.getName().getString()),
                InspectionLimits.text(BuiltInRegistries.VILLAGER_PROFESSION
                        .getKey(villager.getVillagerData().getProfession()).toString()),
                new Point(villager.getX(), villager.getY(), villager.getZ()),
                InspectionLimits.text(activity), villager.getAge(), food,
                villager.isSleeping(), villager.canBreed(), destinations, points, pathIndex,
                schedule, notes.stream().limit(InspectionLimits.MAX_NOTES).map(InspectionLimits::text).toList());
    }

    private static void destination(List<Destination> output, Brain<Villager> brain,
            MemoryModuleType<GlobalPos> memory, String kind) {
        // Modified brains can omit modules. getMemory would throw for an unregistered
        // module, whereas the public memory map permits an explicit absence check.
        if (!brain.getMemories().containsKey(memory)) return;
        brain.getMemory(memory).ifPresent(value -> output.add(new Destination(kind,
                value.dimension().location().toString(), value.pos().getX(),
                value.pos().getY(), value.pos().getZ())));
    }
}
