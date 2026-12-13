package dev.observatory.server;

import dev.observatory.model.InspectionData;
import dev.observatory.model.InspectionData.BellView;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.PoiView;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.TradeItem;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.TradeOffer;
import dev.observatory.model.InspectionData.WardenView;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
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
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.AngerLevel;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** All methods run on the owning server thread and only copy observed state. */
public final class MobInspector {
    private static final int HOME_SAMPLE_RADIUS = 16;
    private static final int MAX_HOME_RECORDS = 256;
    // Leave room for the remembered destinations of all nearby inspected mobs.
    private static final int MAX_HOME_MARKERS = 64;
    private static final double BELL_HEARING_RADIUS = 32.0;
    private static final long GOLEM_RECENT_SLEEP_TICKS = 24_000L;
    private static final int MAX_TRADED_ITEM_ENCHANTMENTS = 4;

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
        var pois = new LinkedHashMap<BlockPos, PoiView>();
        for (Mob mob : nearby.subList(0, Math.min(cap, nearby.size()))) {
            boolean detailed = mob.getUUID().equals(selectedId);
            try {
                MobView view = view(mob, detailed, level, player.blockPosition(), radius, pois);
                if (detailed && mob instanceof net.minecraft.world.entity.monster.EnderMan enderman) {
                    view = view.withEnderman(EndermanInspector.view(enderman, player));
                }
                views.add(view);
            } catch (RuntimeException failure) {
                // One mod's mob must not hide every other nearby mob.
                ScanFailures.report("mob inspection", ScanFailures.describe(mob), failure);
                views.add(unsupportedView(mob));
            }
        }
        addAssignmentPois(level, player.blockPosition(), radius, views, pois);

        String message = "Live observations of loaded mobs.";
        if (truncated) message += " Nearby list limited to " + cap + " mobs. Narrow the radius or select a mob directly.";
        if (selectedId != null && views.stream().noneMatch(v -> v.id().equals(selectedId))) {
            message += " Selection is unloaded, unavailable, or outside the radius.";
        }
        return new Snapshot(level.getGameTime(), level.getDayTime(),
                level.dimension().location().toString(), "ok", InspectionLimits.text(message),
                views, List.copyOf(pois.values()), scan)
                .withSpawners(SpawnerRows.forSnapshot(level, player.blockPosition(), radius));
    }

    /** Identity and position only, for a mob whose AI state couldn't be read safely. */
    static MobView unsupportedView(Mob mob) {
        String type = ScanFailures.describe(mob);
        String name = type;
        try {
            name = mob.getName().getString();
        } catch (RuntimeException unavailable) {
            // Keep the registry identifier.
        }
        float health = 0F;
        float maxHealth = 0F;
        try {
            health = mob.getHealth();
            maxHealth = mob.getMaxHealth();
        } catch (RuntimeException unavailable) {
            // Leave both at zero; the note explains why details are missing.
        }
        boolean hostile = mob instanceof Enemy;
        return new MobView(mob.getUUID(), mob.getId(), InspectionLimits.text(name), "", point(mob.position()),
                "unknown", 0, 0, false, false, List.of(), List.of(), 0, List.of(),
                List.of(InspectionLimits.text("This mob's AI state couldn't be read safely; only its position is shown.")),
                InspectionLimits.text(type), hostile ? "hostile" : "other", "other", "Unknown", null,
                health, maxHealth, null, null, null, null, null, null, null);
    }

    static boolean loaded(ServerLevel level, BlockPos pos) {
        return loadedChunk(level, pos) != null;
    }

    private static LevelChunk loadedChunk(ServerLevel level, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) return null;
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private static void addAssignmentPois(ServerLevel level, BlockPos viewer, int radius,
            List<MobView> views, Map<BlockPos, PoiView> pois) {
        String dimension = level.dimension().location().toString();
        for (MobView mob : views) {
            for (Destination destination : mob.destinations()) {
                if (pois.size() >= InspectionLimits.MAX_POIS) return;
                if (!destination.dimension().equals(dimension)) continue;
                BlockPos pos = new BlockPos(destination.x(), destination.y(), destination.z());
                if (!within(pos, viewer, radius) || !loaded(level, pos) || pois.containsKey(pos)) continue;
                cachedPoiSection(level, pos).flatMap(section -> section.getType(pos).map(type ->
                        new PoiView(InspectionLimits.text(type.getRegisteredName()), pos.getX(), pos.getY(),
                                pos.getZ(), section.getFreeTickets(pos)))).ifPresent(poi -> pois.put(pos, poi));
            }
        }
    }

    static Optional<PoiSection> cachedPoiSection(ServerLevel level, BlockPos pos) {
        // Unlike getOrLoad, SectionStorage.get leaves absent POI columns untouched.
        var cached = level.getPoiManager().get(SectionPos.asLong(pos));
        return cached == null ? Optional.empty() : cached;
    }

    private static boolean within(BlockPos pos, BlockPos center, int radius) {
        return pos.distSqr(center) <= (double) radius * radius;
    }

    private static MobView view(Mob mob, boolean detailed, ServerLevel level, BlockPos viewer, int radius,
            Map<BlockPos, PoiView> pois) {
        Brain<?> brain = mob.getBrain();
        var navigation = mob.getNavigation();
        Path activePath = activePath(navigation);
        PathWindow route = capturePath(mob, activePath, InspectionLimits.MAX_PATH_NODES);
        List<String> notes = new ArrayList<>();
        if (detailed && activePath != null) {
            if (route.truncated()) {
                notes.add("Showing a window around current path progress.");
            }
            if (!activePath.canReach()) {
                notes.add("The active path stops short of its requested destination.");
            }
        }

        List<Destination> destinations = new ArrayList<>();
        List<ScheduleEntry> schedule = new ArrayList<>();
        int food = 0;
        boolean canBreed = false;
        String profession = "";
        TradeListing trades = null;
        BellView bell = null;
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
            if (detailed) {
                trades = trades(villager);
                sampleVillager(villager, schedule);
                notes.add(breedingNote(villager, food, canBreed));
                notes.add(nearbyHomes(level, villager.blockPosition(), viewer, radius, pois));
                notes.add(homeNote(level, brain, viewer, radius));
                var meetingBell = observeBell(level, villager, viewer, radius);
                bell = meetingBell.view();
                notes.add(meetingBell.note());
                notes.add(golemNote(level, brain));
            }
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
                mob.isSleeping(), canBreed, destinations, route.points(), route.nextIndex(), schedule,
                notes.stream().limit(InspectionLimits.MAX_NOTES).map(InspectionLimits::text).toList(),
                InspectionLimits.text(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString()),
                category(mob, ground), ground ? "ground" : "other",
                InspectionLimits.text(movement.label()), movement.target(), mob.getHealth(), mob.getMaxHealth(), trades, bell,
                HorseInspector.sample(mob), detailed && mob instanceof Allay allay ? AllayInspector.inspect(allay) : null,
                movement.block(), attackTarget(mob, brain), mob instanceof Warden warden ? wardenView(warden) : null);
    }

    static Path activePath(PathNavigation navigation) {
        Path path = navigation == null ? null : navigation.getPath();
        return path == null || path.isDone() ? null : path;
    }

    static PathWindow capturePath(Mob mob, Path activePath, int maximumNodes) {
        if (activePath == null) return new PathWindow(List.of(), 0, false);
        // Match the navigation waypoints for wider bodies, and keep the next
        // waypoint visible when serving only a window of a long route.
        int next = activePath.getNextNodeIndex();
        boolean truncated = activePath.getNodeCount() > maximumNodes;
        int start = truncated ? Math.max(0, next - 1) : 0;
        int end = Math.min(activePath.getNodeCount(), start + maximumNodes);
        List<Point> points = new ArrayList<>(end - start);
        for (int index = start; index < end; index++) {
            points.add(point(activePath.getEntityPosAtNode(mob, index)));
        }
        return new PathWindow(List.copyOf(points), next - start, truncated);
    }

    private static TradeListing trades(Villager villager) {
        int level = villager.getVillagerData().getLevel();
        int experience = Math.max(0, villager.getVillagerXp());
        // getOffers() can roll trades and consume RNG. Inspect the existing list only.
        var existing = villager.offers;
        if (existing == null) return new TradeListing(level, experience, false, false, List.of());
        int bound = Math.min(existing.size(), InspectionLimits.MAX_TRADE_OFFERS);
        List<TradeOffer> offers = new ArrayList<>(bound);
        for (int i = 0; i < bound; i++) {
            var offer = existing.get(i);
            if (offer == null) continue;
            ItemStack first = offer.getBaseCostA();
            ItemStack result = offer.getResult();
            if (first.isEmpty() || result.isEmpty()) continue;
            ItemStack second = offer.getCostB();
            offers.add(new TradeOffer(tradeItem(first), second.isEmpty() ? null : tradeItem(second), tradeItem(result),
                    Math.max(0, offer.getUses()), Math.max(0, offer.getMaxUses())));
        }
        return new TradeListing(level, experience, true, offers.size() != existing.size(), offers);
    }

    private static TradeItem tradeItem(ItemStack stack) {
        var label = stack.get(DataComponents.CUSTOM_NAME);
        var enchantments = stack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
        if (enchantments.isEmpty()) enchantments = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        List<String> details = new ArrayList<>();
        if (label != null) details.add(label.getString());
        enchantments.entrySet().stream().limit(MAX_TRADED_ITEM_ENCHANTMENTS)
                .map(entry -> Enchantment.getFullname(entry.getKey(), entry.getIntValue()).getString())
                .forEach(details::add);
        if (enchantments.size() > MAX_TRADED_ITEM_ENCHANTMENTS) details.add("more enchantments");
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return new TradeItem(InspectionLimits.text(id), stack.getCount(), InspectionLimits.text(String.join(", ", details)));
    }

    private static void sampleVillager(Villager villager, List<ScheduleEntry> schedule) {
        Brain<Villager> brain = villager.getBrain();
        for (int tick = 0; tick < 24000; tick += 1000) {
            var activity = brain.getSchedule().getActivityAt(tick);
            schedule.add(new ScheduleEntry(tick, activity == null ? "unknown"
                    : InspectionLimits.text(BuiltInRegistries.ACTIVITY.getKey(activity).toString())));
        }
    }

    private static String breedingNote(Villager villager, int carried, boolean canBreed) {
        int stored = villager.foodLevel;
        int threshold = Villager.BREEDING_FOOD_THRESHOLD;
        int age = villager.getAge();
        String food = " Food points are " + carried + " carried and " + stored + " stored. Vanilla needs " + threshold + ".";
        if (canBreed) return "Meets its individual breeding check. Vanilla also needs a partner and a reachable free bed." + food;
        if (villager.getClass() != Villager.class) return "Custom villager has not passed its breeding check." + food;
        if (age < 0) return "Too young to breed for another " + -(long) age + " ticks." + food;
        if (age > 0) return "Breeding cooldown has " + age + " ticks remaining." + food;
        if (villager.isSleeping()) return "Villager must wake before breeding." + food;
        if (stored + carried < threshold) return "Needs " + (threshold - stored - carried) + " more food points to breed." + food;
        return "Individual breeding check failed. Custom rules may apply." + food;
    }

    private static String nearbyHomes(ServerLevel level, BlockPos origin, BlockPos viewer, int radius,
            Map<BlockPos, PoiView> pois) {
        int sample = Math.min(radius, HOME_SAMPLE_RADIUS);
        int minimumY = SectionPos.blockToSectionCoord(Math.max(origin.getY() - sample, level.getMinBuildHeight()));
        int maximumY = SectionPos.blockToSectionCoord(Math.min(origin.getY() + sample, level.getMaxBuildHeight() - 1));
        int homes = 0;
        int free = 0;
        int visited = 0;
        boolean partial = Math.sqrt(origin.distSqr(viewer)) + sample > radius;
        search:
        for (int x = (origin.getX() - sample) >> 4; x <= (origin.getX() + sample) >> 4; x++) {
            for (int z = (origin.getZ() - sample) >> 4; z <= (origin.getZ() + sample) >> 4; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) {
                    partial = true;
                    continue;
                }
                for (int y = minimumY; y <= maximumY; y++) {
                    var cached = level.getPoiManager().get(SectionPos.asLong(x, y, z));
                    if (cached == null || cached.isEmpty()) {
                        // A loaded palette can still rule out home blocks in an uncached section.
                        partial |= chunk.getSection(level.getSectionIndexFromSectionY(y)).maybeHas(MobInspector::homeBlock);
                        continue;
                    }
                    var records = cached.get().getRecords(type -> type.is(PoiTypes.HOME), PoiManager.Occupancy.ANY).iterator();
                    while (records.hasNext()) {
                        if (visited++ >= MAX_HOME_RECORDS) {
                            partial = true;
                            break search;
                        }
                        PoiRecord record = records.next();
                        BlockPos pos = record.getPos();
                        if (!within(pos, origin, sample) || !within(pos, viewer, radius)) continue;
                        if (!homeBlock(chunk.getBlockState(pos))) {
                            partial = true;
                            continue;
                        }
                        homes++;
                        if (record.hasSpace()) free++;
                        if (pois.size() < MAX_HOME_MARKERS) {
                            pois.put(pos, new PoiView("minecraft:home", pos.getX(), pos.getY(), pos.getZ(), record.getFreeTickets()));
                        }
                    }
                }
            }
        }
        return free + " of " + homes + " observed home beds within " + sample + " blocks have a free POI ticket."
                + (partial ? " Coverage is partial." : "")
                + (homes > MAX_HOME_MARKERS ? " Some markers are omitted." : "")
                + " Reachability is unchecked.";
    }

    private static boolean homeBlock(BlockState state) {
        return PoiTypes.forState(state).filter(type -> type.is(PoiTypes.HOME)).isPresent();
    }

    private static String homeNote(ServerLevel level, Brain<?> brain, BlockPos viewer, int radius) {
        var home = memory(brain, MemoryModuleType.HOME);
        if (home.isEmpty()) return "No remembered home bed.";
        GlobalPos assignment = home.get();
        BlockPos pos = assignment.pos();
        if (!assignment.dimension().equals(level.dimension()) || !within(pos, viewer, radius)) {
            return "Remembered home bed is outside this inspection area.";
        }
        var chunk = loadedChunk(level, pos);
        if (chunk == null) return "Remembered home bed is in unavailable terrain.";
        var state = chunk.getBlockState(pos);
        if (!homeBlock(state)) {
            return "No registered home bed block at the remembered home position.";
        }
        var poi = cachedPoiSection(level, pos).filter(section -> section.exists(pos, type -> type.is(PoiTypes.HOME)));
        if (poi.isEmpty()) return "Remembered home bed is present. Its POI ticket data is unavailable.";
        boolean occupied = state.hasProperty(BedBlock.OCCUPIED) && state.getValue(BedBlock.OCCUPIED);
        return "Remembered home bed is present and " + (occupied ? "occupied" : "empty") + ". Its POI ticket is "
                + (poi.get().getFreeTickets(pos) > 0 ? "free." : "reserved.");
    }

    private static BellObservation observeBell(ServerLevel level, Villager villager, BlockPos viewer, int radius) {
        var meeting = memory(villager.getBrain(), MemoryModuleType.MEETING_POINT);
        String observedRing = memory(villager.getBrain(), MemoryModuleType.HEARD_BELL_TIME)
                .map(tick -> " Heard a bell " + Math.max(0L, level.getGameTime() - tick) + " ticks ago.").orElse("");
        if (meeting.isEmpty()) return new BellObservation(null, "No remembered meeting point." + observedRing);
        GlobalPos assignment = meeting.get();
        BlockPos pos = assignment.pos();
        if (!assignment.dimension().equals(level.dimension()) || !within(pos, viewer, radius)) {
            return new BellObservation(null, "Remembered meeting point is outside this inspection area." + observedRing);
        }
        var chunk = loadedChunk(level, pos);
        if (chunk == null) {
            return new BellObservation(null, "Remembered meeting point is in unavailable terrain." + observedRing);
        }
        if (!chunk.getBlockState(pos).is(Blocks.BELL)) {
            return new BellObservation(null, "No vanilla bell at the remembered meeting point." + observedRing);
        }
        // getBlockEntity can promote pending data. Read only the entity already resident in this chunk.
        var blockEntity = chunk.getBlockEntities().get(pos);
        if (blockEntity == null || blockEntity.isRemoved() || blockEntity.getClass() != BellBlockEntity.class) {
            return new BellObservation(null, "A loaded vanilla bell entity is unavailable." + observedRing);
        }
        String hearing = pos.closerToCenterThan(villager.position(), BELL_HEARING_RADIUS)
                ? "Inside the bell's nominal 32-block hearing radius." : "Outside the bell's nominal 32-block hearing radius.";
        String ticketNote = cachedPoiSection(level, pos).filter(section -> section.exists(pos, type -> type.is(PoiTypes.MEETING)))
                .map(section -> " The meeting POI has " + section.getFreeTickets(pos) + " free tickets.")
                .orElse(" Meeting POI tickets are unavailable.");
        return new BellObservation(new BellView(point(pos.getCenter()), BELL_HEARING_RADIUS),
                hearing + ticketNote + observedRing);
    }

    private static String golemNote(ServerLevel level, Brain<?> brain) {
        if (!brain.getMemories().containsKey(MemoryModuleType.LAST_SLEPT)
                || !brain.getMemories().containsKey(MemoryModuleType.GOLEM_DETECTED_RECENTLY)) {
            return "Golem eligibility data is unavailable for this brain.";
        }
        var slept = memory(brain, MemoryModuleType.LAST_SLEPT);
        boolean recentSleep = slept.map(tick -> level.getGameTime() - tick < GOLEM_RECENT_SLEEP_TICKS).orElse(false);
        boolean recentGolem = brain.hasMemoryValue(MemoryModuleType.GOLEM_DETECTED_RECENTLY);
        String sleepNote = slept.map(tick -> " Last slept " + Math.max(0L, level.getGameTime() - tick) + " ticks ago.").orElse("");
        if (recentSleep && !recentGolem) {
            return "Meets vanilla sleep and recent-golem checks. Group and spawn site still matter." + sleepNote;
        }
        String reason = recentSleep ? "" : " Needs a sleep record within one in-game day.";
        if (recentGolem) reason += " The villager remembers a recently detected golem.";
        return "Individual golem check is waiting." + reason + sleepNote;
    }

    private static String category(Mob mob, boolean ground) {
        if (mob instanceof Villager) return "villager";
        if (mob instanceof Enemy || mob.getType().getCategory() == MobCategory.MONSTER) return "hostile";
        if (mob instanceof Animal && ground) return "livestock";
        return "other";
    }

    /** A short label for what a mob is doing: its running movement goal, else its brain activity. */
    static String movementSummary(Mob mob) {
        if (mob.isNoAi()) return "AI disabled";
        String goal = activeMovementGoal(mob);
        if (!goal.isEmpty()) return goal;
        var activity = mob.getBrain().getActiveNonCoreActivity();
        if (activity.isEmpty()) return "Idle";
        String name = BuiltInRegistries.ACTIVITY.getKey(activity.get()).getPath().replace('_', ' ');
        return name.isEmpty() ? "Idle" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /** The block a mob is heading for: its remembered walk target, else its active path's destination. */
    static BlockPos movementTarget(Mob mob) {
        if (mob.isNoAi()) return null;
        var walk = memory(mob.getBrain(), MemoryModuleType.WALK_TARGET);
        if (walk.isPresent()) return walk.get().getTarget().currentBlockPosition();
        Path path = activePath(mob.getNavigation());
        return path == null ? null : path.getTarget();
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
        if (mob.isNoAi()) return new Movement("AI disabled", null, null);
        var walk = memory(brain, MemoryModuleType.WALK_TARGET);
        if (walk.isPresent()) {
            var tracker = walk.get().getTarget();
            if (!(tracker instanceof EntityTracker entity) || validTarget(mob, entity.getEntity())) {
                Vec3 target = tracker.currentPosition();
                if (finite(target)) {
                    return new Movement("Remembered walk target", point(target), blockPoint(tracker.currentBlockPosition()));
                }
            }
        }
        if (activePath != null && activePath.getTarget() != null) {
            String label = activePath.canReach() ? "Path destination" : "Requested destination (partial path)";
            if (!goal.isEmpty()) label = goal + " · " + label;
            BlockPos target = activePath.getTarget();
            return new Movement(label, point(Vec3.atBottomCenterOf(target)), blockPoint(target));
        }
        return new Movement(goal.isEmpty() ? "No observed movement target" : goal, null, null);
    }

    private static EntityTarget attackTarget(Mob mob, Brain<?> brain) {
        if (mob.isNoAi()) return null;
        var target = mob.getTarget();
        if (!validTarget(mob, target)) target = memory(brain, MemoryModuleType.ATTACK_TARGET).orElse(null);
        return describeTarget(mob, target);
    }

    private static WardenView wardenView(Warden warden) {
        var anger = warden.getAngerManagement();
        var suspect = anger.getActiveEntity().orElse(null);
        return new WardenView(anger.getActiveAnger(warden.getTarget()), AngerLevel.ANGRY.getMinimumAnger(),
                warden.getAngerLevel().name().toLowerCase(Locale.ROOT), describeTarget(warden, suspect),
                memory(warden.getBrain(), MemoryModuleType.DISTURBANCE_LOCATION)
                        .map(MobInspector::blockPoint).orElse(null));
    }

    private static EntityTarget describeTarget(Mob mob, Entity target) {
        if (!validTarget(mob, target)) return null;
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString();
        return new EntityTarget(InspectionLimits.text(target.getName().getString()), InspectionLimits.text(type),
                point(target.position()));
    }

    private static boolean validTarget(Mob mob, Entity target) {
        return target != null && target.isAlive() && target.level() == mob.level() && finite(target.position());
    }

    private static boolean finite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    private static BlockPoint blockPoint(BlockPos position) {
        return new BlockPoint(position.getX(), position.getY(), position.getZ());
    }

    private static Point point(Vec3 vector) {
        return new Point(vector.x, vector.y, vector.z);
    }

    private static void destination(List<Destination> output, Brain<?> brain,
            MemoryModuleType<GlobalPos> memory, String kind) {
        memory(brain, memory).ifPresent(value -> output.add(new Destination(kind,
                value.dimension().location().toString(), value.pos().getX(), value.pos().getY(), value.pos().getZ())));
    }

    static <T> Optional<T> memory(Brain<?> brain, MemoryModuleType<T> type) {
        // Modified brains can omit modules. Check registration before reading.
        return brain.getMemories().containsKey(type) ? brain.getMemory(type) : Optional.empty();
    }

    private record Movement(String label, Point target, BlockPoint block) {}
    private record BellObservation(BellView view, String note) {}
    record PathWindow(List<Point> points, int nextIndex, boolean truncated) {}
}
