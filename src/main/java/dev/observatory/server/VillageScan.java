package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Marker;
import dev.observatory.model.VillageData.MarkerKind;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Poi;
import dev.observatory.model.VillageData.PoiKind;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Span;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import dev.observatory.server.pathing.LoadedTerrain;
import dev.observatory.server.pathing.WalkFlood;
import dev.observatory.server.pathing.WalkRules;
import dev.observatory.server.pathing.WalkSearch;
import dev.observatory.village.VillageRoutes;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.PoiTypeTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Schedule;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.phys.AABB;

/**
 * The village check around a clicked bell or one villager. See docs/VILLAGE_CHECK.md and ADR
 * 0025.
 *
 * <p>Everything runs on the server thread. The constructor reads the villagers, the places they
 * remember, their schedules and the beds, workstations and bells around the anchor; then
 * {@link #advance} maps the walk area and plans routes in budgeted slices. Nothing is changed:
 * memories and POIs are only read, no navigation or path is touched, no chunk is loaded, and the
 * walking rules and route search are the copies in {@code server.pathing}, which stay out of the
 * server's shared path-type cache and the mobs' pathfinding hooks.
 */
final class VillageScan {
    private static final int ENTITY_SAMPLE_LIMIT = 256;
    private static final int MAX_EXIT_MARKERS = 384;
    private static final int FLOOD_STEPS_PER_SLICE = 4096;
    /** Standing spots around a bell the walk area starts from, within the bell's meeting distance. */
    private static final int BELL_SEED_REACH = 2;

    private enum Phase { AREA, ROUTES, DONE }

    /** One planned route: from where the villager stands ({@code from} null) or from a place it arrives at. */
    private record Plan(int resident, @Nullable Purpose from, Purpose to) {}

    private final Scope scope;
    private final BlockPos anchor;
    private final Point anchorPoint;
    private final int radius;
    private final int minY, maxY;
    @Nullable private final LoadedTerrain terrain;
    private final List<String> notes = new ArrayList<>();
    private final List<List<Span>> schedules = new ArrayList<>();
    private final List<Resident> residents = new ArrayList<>();
    private final List<Poi> pois = new ArrayList<>();
    /** Distinct POI type ids so far; the blank id is kept free for types past the limit. */
    private final Set<String> poiTypes = new HashSet<>(Set.of(""));
    private final List<WalkRules> rules = new ArrayList<>();
    private final List<BlockPos> starts = new ArrayList<>();
    private final List<EnumMap<Purpose, BlockPos>> arrivals = new ArrayList<>();
    private final ArrayDeque<Plan> plans = new ArrayDeque<>();
    private final List<Route> routes = new ArrayList<>();
    private int plannedRoutes;
    private int unknownChunks;
    @Nullable private WalkFlood flood;
    @Nullable private WalkRules areaRules;
    private List<BlockPoint> cells = List.of();
    private final List<Marker> markers = new ArrayList<>();
    private int exits;
    private Phase phase = Phase.AREA;
    private boolean cancelled;
    @Nullable private View result;

    /** A village check that can't start, such as a bell out of range. */
    static VillageScan unavailable(Scope scope, BlockPos anchor, String note) { return new VillageScan(scope, anchor, note); }

    private VillageScan(Scope scope, BlockPos anchor, String note) {
        this.scope = scope;
        this.anchor = anchor.immutable();
        this.anchorPoint = center(anchor);
        this.radius = 0;
        this.minY = this.maxY = anchor.getY();
        this.terrain = null;
        this.result = View.message(Status.UNKNOWN, scope, anchorPoint, note);
    }

    /** A check of the village around a bell. */
    static VillageScan bell(ServerLevel level, BlockPos bell, int radius) {
        if (!MobInspector.loaded(level, bell)) return unavailable(Scope.VILLAGE, bell, "This bell's chunk isn't loaded.");
        Holder<PoiType> type = MobInspector.cachedPoiSection(level, bell).flatMap(section -> section.getType(bell)).orElse(null);
        if (type == null || !type.is(PoiTypes.MEETING)) {
            return unavailable(Scope.VILLAGE, bell, "Choose a bell: villagers meet at bells.");
        }
        return new VillageScan(level, Scope.VILLAGE, bell, radius, null);
    }

    /** A check of one villager and its places. */
    static VillageScan villager(ServerLevel level, Villager villager, int radius) {
        return new VillageScan(level, Scope.VILLAGER, villager.blockPosition(), radius, villager);
    }

    private VillageScan(ServerLevel level, Scope scope, BlockPos anchor, int radius, @Nullable Villager selected) {
        this.scope = scope;
        this.anchor = anchor.immutable();
        this.anchorPoint = center(anchor);
        this.radius = Math.clamp(radius, 8, InspectionLimits.MAX_VILLAGE_RADIUS);
        this.minY = Math.max(level.getMinBuildHeight(), anchor.getY() - InspectionLimits.VILLAGE_BELOW);
        this.maxY = Math.min(level.getMaxBuildHeight() - 1, anchor.getY() + InspectionLimits.VILLAGE_ABOVE);
        this.terrain = new LoadedTerrain(level);
        countUnknownChunks(level);
        List<Villager> villagers = selected != null ? List.of(selected) : villagers(level);
        var placeIndex = new LinkedHashMap<BlockPos, Integer>();
        if (scope == Scope.VILLAGE) addPoi(level, anchor, PoiKind.BELL, placeIndex, VillageData.POI_CLICKED);
        var scheduleIndex = new IdentityHashMap<Schedule, Integer>();
        for (Villager villager : villagers) readResident(level, villager, selected, placeIndex, scheduleIndex);
        if (scope == Scope.VILLAGE) readPois(level, placeIndex);
        markClaimed();
        planRoutes();
        startArea();
    }

    // ---- What the check reads -------------------------------------------------------------------

    private List<Villager> villagers(ServerLevel level) {
        var found = new ArrayList<Villager>();
        var box = new AABB(anchor.getX() - radius, minY, anchor.getZ() - radius,
                anchor.getX() + radius + 1, maxY + 1, anchor.getZ() + radius + 1);
        level.getEntities(EntityTypeTest.forClass(Villager.class), box, Entity::isAlive, found, ENTITY_SAMPLE_LIMIT);
        found.sort(Comparator.<Villager>comparingDouble(villager -> villager.distanceToSqr(anchorPoint.x(), anchorPoint.y(),
                anchorPoint.z())).thenComparingInt(Entity::getId));
        if (found.size() > InspectionLimits.MAX_VILLAGE_RESIDENTS) {
            notes.add("Only the " + InspectionLimits.MAX_VILLAGE_RESIDENTS + " villagers nearest the bell are included.");
            found.subList(InspectionLimits.MAX_VILLAGE_RESIDENTS, found.size()).clear();
        }
        return found;
    }

    private void readResident(ServerLevel level, Villager villager, @Nullable Villager selected,
            Map<BlockPos, Integer> placeIndex, Map<Schedule, Integer> scheduleIndex) {
        Brain<Villager> brain = villager.getBrain();
        boolean supported = villager.getClass() == Villager.class && WalkRules.unsupported(villager) == null;
        WalkRules walk = supported && terrain != null ? WalkRules.of(villager, terrain) : null;
        BlockPos start = null;
        if (walk != null) {
            Node node = walk.getStart();
            start = node == null ? null : node.asBlockPos();
        }
        int home = place(level, brain, MemoryModuleType.HOME, PoiKind.BED, placeIndex);
        int job = place(level, brain, MemoryModuleType.JOB_SITE, PoiKind.JOB, placeIndex);
        int meet = place(level, brain, MemoryModuleType.MEETING_POINT, PoiKind.BELL, placeIndex);
        int schedule = schedule(brain.getSchedule(), scheduleIndex);
        Activity now = brain.getActiveNonCoreActivity().map(VillageScan::activity).orElse(Activity.OTHER);
        int flags = (villager.isBaby() ? VillageData.RESIDENT_BABY : 0)
                | (villager.isSleeping() ? VillageData.RESIDENT_SLEEPING : 0)
                | (walk == null ? VillageData.RESIDENT_UNSUPPORTED : 0)
                | (villager == selected ? VillageData.RESIDENT_SELECTED : 0);
        String name = villager.hasCustomName() ? InspectionLimits.text(villager.getName().getString()) : "";
        String profession = InspectionLimits.text(BuiltInRegistries.VILLAGER_PROFESSION
                .getKey(villager.getVillagerData().getProfession()).toString());
        residents.add(new Resident(villager.getUUID(), name, profession,
                new Point(villager.getX(), villager.getY(), villager.getZ()), home, job, meet, schedule, now, flags));
        rules.add(walk);
        starts.add(start);
        arrivals.add(new EnumMap<>(Purpose.class));
    }

    /** The POI index of a remembered place in this dimension, or -1. */
    private int place(ServerLevel level, Brain<?> brain, MemoryModuleType<GlobalPos> memory, PoiKind kind,
            Map<BlockPos, Integer> placeIndex) {
        GlobalPos remembered = MobInspector.memory(brain, memory).orElse(null);
        if (remembered == null || remembered.dimension() != level.dimension()) return -1;
        return addPoi(level, remembered.pos(), kind, placeIndex, 0);
    }

    private int addPoi(ServerLevel level, BlockPos pos, PoiKind kind, Map<BlockPos, Integer> placeIndex, int flags) {
        Integer known = placeIndex.get(pos);
        if (known != null) return known;
        if (pois.size() >= InspectionLimits.MAX_VILLAGE_POIS) return -1;
        Optional<PoiSection> section = MobInspector.loaded(level, pos) ? MobInspector.cachedPoiSection(level, pos) : Optional.empty();
        Holder<PoiType> type = section.flatMap(found -> found.getType(pos)).orElse(null);
        int free = section.map(found -> found.getFreeTickets(pos)).orElse(0);
        if (type == null) flags |= VillageData.POI_UNKNOWN;
        String name = type == null ? "" : InspectionLimits.text(type.getRegisteredName());
        if (!poiTypes.contains(name)) {
            if (poiTypes.size() < InspectionLimits.MAX_VILLAGE_POI_TYPES - 1) poiTypes.add(name);
            else name = "";
        }
        pois.add(new Poi(pos.getX(), pos.getY(), pos.getZ(), kind, name, Math.min(free, 1024), flags));
        placeIndex.put(pos.immutable(), pois.size() - 1);
        return pois.size() - 1;
    }

    /** Beds, workstations and bells in the box, read from POI sections already in memory. */
    private void readPois(ServerLevel level, Map<BlockPos, Integer> placeIndex) {
        var found = new ArrayList<BlockPos>();
        var kinds = new HashMap<BlockPos, PoiKind>();
        for (int chunkX = (anchor.getX() - radius) >> 4; chunkX <= (anchor.getX() + radius) >> 4; chunkX++) {
            for (int chunkZ = (anchor.getZ() - radius) >> 4; chunkZ <= (anchor.getZ() + radius) >> 4; chunkZ++) {
                if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) continue;
                for (int sectionY = minY >> 4; sectionY <= maxY >> 4; sectionY++) {
                    var cached = level.getPoiManager().get(SectionPos.asLong(chunkX, sectionY, chunkZ));
                    if (cached == null || cached.isEmpty()) continue;
                    cached.get().getRecords(holder -> kind(holder) != null, PoiManager.Occupancy.ANY).forEach(record -> {
                        BlockPos pos = record.getPos();
                        if (inBox(pos)) {
                            found.add(pos);
                            kinds.put(pos, kind(record.getPoiType()));
                        }
                    });
                }
            }
        }
        found.sort(Comparator.<BlockPos>comparingDouble(pos -> pos.distSqr(anchor)).thenComparingLong(BlockPos::asLong));
        int skipped = 0;
        for (BlockPos pos : found) {
            if (placeIndex.containsKey(pos)) continue;
            if (addPoi(level, pos, kinds.get(pos), placeIndex, 0) < 0) skipped++;
        }
        if (skipped > 0) notes.add(skipped + " more beds, workstations or bells farther out are left out.");
    }

    /** Marks the places some villager in the check remembers as its own. */
    private void markClaimed() {
        for (Resident resident : residents) {
            for (int place : new int[] {resident.home(), resident.job(), resident.meet()}) {
                if (place < 0) continue;
                Poi poi = pois.get(place);
                pois.set(place, new Poi(poi.x(), poi.y(), poi.z(), poi.kind(), poi.type(), poi.free(),
                        poi.flags() | VillageData.POI_CLAIMED_HERE));
            }
        }
    }

    @Nullable
    private static PoiKind kind(Holder<PoiType> holder) {
        if (holder.is(PoiTypes.HOME)) return PoiKind.BED;
        if (holder.is(PoiTypes.MEETING)) return PoiKind.BELL;
        if (holder.is(PoiTypeTags.ACQUIRABLE_JOB_SITE)) return PoiKind.JOB;
        return null;
    }

    /** A schedule's spans, read tick by tick, and its index among the check's schedules. */
    private int schedule(Schedule schedule, Map<Schedule, Integer> scheduleIndex) {
        Integer known = scheduleIndex.get(schedule);
        if (known != null) return known;
        if (schedules.size() >= InspectionLimits.MAX_VILLAGE_SCHEDULES) return -1;
        var spans = new ArrayList<Span>();
        Activity last = null;
        for (int tick = 0; tick < VillageRoutes.DAY_TICKS; tick++) {
            Activity activity = activity(schedule.getActivityAt(tick));
            if (activity != last) {
                if (spans.size() == InspectionLimits.MAX_VILLAGE_SPANS) {
                    notes.add("A schedule changes too often to show in full.");
                    break;
                }
                spans.add(new Span(tick, activity));
                last = activity;
            }
        }
        // A schedule that ends where it began wraps around midnight.
        if (spans.size() > 1 && spans.getFirst().activity() == spans.getLast().activity()) spans.removeFirst();
        schedules.add(List.copyOf(spans));
        scheduleIndex.put(schedule, schedules.size() - 1);
        return schedules.size() - 1;
    }

    private static Activity activity(@Nullable net.minecraft.world.entity.schedule.Activity activity) {
        if (activity == null) return Activity.OTHER;
        var key = BuiltInRegistries.ACTIVITY.getKey(activity);
        if (key == null || !key.getNamespace().equals("minecraft")) return Activity.OTHER;
        return switch (key.getPath()) {
            case "idle" -> Activity.IDLE;
            case "work" -> Activity.WORK;
            case "meet" -> Activity.MEET;
            case "rest" -> Activity.REST;
            case "play" -> Activity.PLAY;
            default -> Activity.OTHER;
        };
    }

    private void countUnknownChunks(ServerLevel level) {
        for (int chunkX = (anchor.getX() - radius) >> 4; chunkX <= (anchor.getX() + radius) >> 4; chunkX++) {
            for (int chunkZ = (anchor.getZ() - radius) >> 4; chunkZ <= (anchor.getZ() + radius) >> 4; chunkZ++) {
                if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) unknownChunks++;
            }
        }
    }

    // ---- What the check plans ------------------------------------------------------------------

    private void planRoutes() {
        for (int index = 0; index < residents.size(); index++) {
            Resident resident = residents.get(index);
            if (rules.get(index) == null || starts.get(index) == null) continue;
            var places = EnumSet.noneOf(Purpose.class);
            for (Purpose purpose : Purpose.values()) {
                if (resident.place(purpose) >= 0) {
                    places.add(purpose);
                    plans.add(new Plan(index, null, purpose));
                }
            }
            if (resident.schedule() < 0) continue;
            List<Purpose> order = VillageRoutes.dayOrder(schedules.get(resident.schedule()), places);
            for (int step = 0; step < order.size(); step++) {
                plans.add(new Plan(index, order.get(step), order.get((step + 1) % order.size())));
            }
        }
        plannedRoutes = Math.min(plans.size(), InspectionLimits.MAX_VILLAGE_ROUTES);
    }

    private void startArea() {
        // Adult rules are the area's rules; a baby's stand in only when no adult can.
        for (int index = 0; index < residents.size() && areaRules == null; index++) {
            if (rules.get(index) != null && !residents.get(index).has(VillageData.RESIDENT_BABY)) areaRules = rules.get(index);
        }
        for (int index = 0; index < residents.size() && areaRules == null; index++) areaRules = rules.get(index);
        if (areaRules == null) return;
        var bounds = new WalkFlood.Bounds(anchor.getX(), anchor.getZ(), radius, minY, maxY);
        var seeds = new ArrayList<BlockPos>();
        if (scope == Scope.VILLAGE) {
            for (BlockPos near : BlockPos.betweenClosed(anchor.offset(-BELL_SEED_REACH, -BELL_SEED_REACH, -BELL_SEED_REACH),
                    anchor.offset(BELL_SEED_REACH, 1, BELL_SEED_REACH))) {
                if (areaRules.standable(near.getX(), near.getY(), near.getZ())) seeds.add(near.immutable());
            }
        }
        for (BlockPos start : starts) if (start != null) seeds.add(start);
        for (BlockPos seed : seeds) {
            if (!bounds.contains(seed.getX(), seed.getY(), seed.getZ(), areaRules.width())) continue;
            Node node = areaRules.start(seed.getX(), seed.getY(), seed.getZ());
            if (flood == null) flood = WalkFlood.mapping(areaRules, node, bounds, InspectionLimits.MAX_VILLAGE_AREA);
            else flood.addStart(node);
        }
    }

    // ---- Progress -------------------------------------------------------------------------------

    BlockPos anchor() { return anchor; }

    Scope scope() { return scope; }

    boolean running() { return result == null; }

    void cancel() {
        cancelled = true;
        if (terrain != null) terrain.release();
    }

    /** Server thread: maps the walk area, then plans routes, until the deadline. */
    void advance(long deadline) {
        if (result != null || cancelled) return;
        while (System.nanoTime() < deadline && result == null) {
            switch (phase) {
                case AREA -> {
                    if (flood != null && !flood.complete()) {
                        flood.advance(deadline, FLOOD_STEPS_PER_SLICE);
                        if (!flood.complete()) return;
                    }
                    finishArea();
                    phase = Phase.ROUTES;
                }
                case ROUTES -> {
                    Plan plan = plans.poll();
                    if (plan == null || routes.size() >= InspectionLimits.MAX_VILLAGE_ROUTES) {
                        phase = Phase.DONE;
                    } else {
                        Route route = plan(plan);
                        if (route != null) routes.add(route);
                    }
                }
                case DONE -> finish();
            }
        }
    }

    View snapshot() {
        View done = result;
        if (done != null) return done;
        if (phase == Phase.AREA) {
            int spots = flood == null ? 0 : flood.size();
            int progress = Math.min(49, spots * 50 / Math.max(1, (2 * radius + 1) * (2 * radius + 1)));
            return working(Status.SCANNING, progress, "Mapping where villagers can walk: "
                    + String.format(java.util.Locale.ROOT, "%,d", spots) + " standing spots so far.");
        }
        int progress = 50 + routes.size() * 50 / Math.max(1, plannedRoutes);
        return working(Status.ROUTING, Math.min(99, progress), "Planning routes: " + routes.size() + " of "
                + plannedRoutes + ".");
    }

    private View working(Status status, int progress, String note) {
        return new View(status, scope, anchorPoint, radius, progress, InspectionLimits.text(note), 0, 0, schedules, residents,
                pois, List.copyOf(routes), cells, List.copyOf(markers), VillageData.Stats.NONE, List.of(),
                Math.min(InspectionLimits.MAX_VILLAGE_AREA, flood == null ? 0 : flood.size()), unknownChunks);
    }

    private void finishArea() {
        if (flood == null) {
            if (!residents.isEmpty()) notes.add("No villager here walks by vanilla ground rules, so there is no walk area.");
            return;
        }
        // Standing spots, nearest the anchor first when there are more than are sent.
        var nodes = new LongArrayList(flood.nodes());
        if (nodes.size() > InspectionLimits.MAX_VILLAGE_CELLS) {
            long[] sorted = nodes.toLongArray();
            Long[] boxed = new Long[sorted.length];
            for (int index = 0; index < sorted.length; index++) boxed[index] = sorted[index];
            java.util.Arrays.sort(boxed, Comparator.comparingLong(position -> BlockPos.of(position).distManhattan(anchor)));
            nodes.clear();
            for (int index = 0; index < InspectionLimits.MAX_VILLAGE_CELLS; index++) nodes.add((long) boxed[index]);
            notes.add("The walk area is drawn nearest the anchor first; farther spots aren't drawn.");
        }
        var points = new ArrayList<BlockPoint>(nodes.size());
        for (long position : nodes) points.add(point(BlockPos.of(position)));
        cells = List.copyOf(points);
        var exitColumns = new LongOpenHashSet();
        var exitList = flood.exits();
        for (int index = 0; index < exitList.size(); index += 2) {
            BlockPos inside = BlockPos.of(exitList.getLong(index));
            if (!exitColumns.add(BlockPos.asLong(inside.getX(), 0, inside.getZ()))) continue;
            if (markers.size() < MAX_EXIT_MARKERS) markers.add(new Marker(inside.getX(), inside.getY(), inside.getZ(), MarkerKind.EXIT));
        }
        exits = exitColumns.size();
        boolean complete = flood.outcome() != WalkFlood.Outcome.TOO_LARGE;
        for (int index = 0; index < pois.size(); index++) {
            Poi poi = pois.get(index);
            if (!complete || poi.has(VillageData.POI_UNKNOWN) || !nearBox(poi)) continue;
            if (!walkableNear(poi)) {
                pois.set(index, new Poi(poi.x(), poi.y(), poi.z(), poi.kind(), poi.type(), poi.free(),
                        poi.flags() | VillageData.POI_UNREACHED));
            }
        }
    }

    /** Whether the walk area holds a standing spot within arriving distance of a place. */
    private boolean walkableNear(Poi poi) {
        int reach = switch (poi.kind()) {
            case BED -> Purpose.HOME.arrive();
            case JOB -> Purpose.WORK.arrive();
            case BELL -> Purpose.MEET.arrive();
        };
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dy = -reach; dy <= reach; dy++) {
                int left = reach - Math.abs(dx) - Math.abs(dy);
                for (int dz = -left; dz <= left; dz++) {
                    if (flood.contains(BlockPos.asLong(poi.x() + dx, poi.y() + dy, poi.z() + dz))) return true;
                }
            }
        }
        return false;
    }

    /** One planned route as a chain of engine-equivalent path searches. Null when it can't be planned. */
    @Nullable
    private Route plan(Plan plan) {
        Resident resident = residents.get(plan.resident());
        WalkRules walk = rules.get(plan.resident());
        int placeIndex = resident.place(plan.to());
        BlockPos start = plan.from() == null ? starts.get(plan.resident()) : arrivals.get(plan.resident()).get(plan.from());
        if (walk == null || placeIndex < 0 || start == null) return null;
        Poi poi = pois.get(placeIndex);
        var place = new BlockPos(poi.x(), poi.y(), poi.z());
        int distance = start.distManhattan(place);
        if (VillageRoutes.tooFar(plan.to(), distance)) {
            return new Route(plan.resident(), plan.from(), plan.to(), Outcome.TOO_FAR, distance, 0, List.of(point(start)));
        }
        float range = WalkSearch.range(walk.mob());
        int budget = WalkSearch.budget(walk.mob());
        int margin = walk.width() + 2;
        var nodes = new ArrayList<BlockPoint>();
        boolean searched = false, reached = false, unknown = false;
        int searches = 0, gap = distance;
        BlockPos at = start;
        while (true) {
            terrain.clearMissing();
            WalkSearch.Route leg = WalkSearch.from(walk, at, place, range, 0, budget);
            searches++;
            if (terrain.missing()) unknown = true;
            if (leg == null) break;
            searched = true;
            for (BlockPos node : leg.nodes()) {
                if (terrain.nearAbsent(node.getX(), node.getZ(), margin)) unknown = true;
                BlockPoint next = point(node);
                if (!nodes.isEmpty() && nodes.getLast().equals(next)) continue;
                // Walking steps are short; a longer one (a mod's teleporting block) ends the drawn route.
                if (!nodes.isEmpty() && !shortStep(nodes.getLast(), next)) break;
                if (nodes.size() < InspectionLimits.MAX_VILLAGE_ROUTE_NODES - 1) nodes.add(next);
                else nodes.set(nodes.size() - 1, next);
            }
            int startGap = gap;
            gap = leg.end().distManhattan(place);
            if (leg.reached()) {
                reached = true;
                break;
            }
            if (!VillageRoutes.searchAgain(plan.to(), searches, startGap, gap)) break;
            at = leg.end();
        }
        Outcome outcome = VillageRoutes.outcome(plan.to(), searched, reached, gap, unknown);
        if (outcome.arrives() && !nodes.isEmpty()) {
            BlockPoint end = nodes.getLast();
            arrivals.get(plan.resident()).put(plan.to(), new BlockPos(end.x(), end.y(), end.z()));
        }
        if (outcome == Outcome.SHORT && !nodes.isEmpty() && markers.size() < InspectionLimits.MAX_VILLAGE_MARKERS) {
            BlockPoint end = nodes.getLast();
            markers.add(new Marker(end.x(), end.y(), end.z(), MarkerKind.SHORT_END));
        }
        return new Route(plan.resident(), plan.from(), plan.to(), outcome, gap, searches, nodes);
    }

    private void finish() {
        boolean complete = flood == null || flood.outcome() != WalkFlood.Outcome.TOO_LARGE;
        boolean areaUnknown = flood != null && flood.outcome() == WalkFlood.Outcome.UNKNOWN;
        if (!plans.isEmpty()) notes.add("Only the first " + InspectionLimits.MAX_VILLAGE_ROUTES + " routes are planned.");
        var context = new VillageReport.Context(scope, anchorPoint, radius, schedules, residents, pois, routes, cells, markers,
                flood == null ? 0 : flood.size(), exits, complete, areaUnknown, unknownChunks, notes);
        result = VillageReport.build(context);
        if (terrain != null) terrain.release();
    }

    // ---- Helpers --------------------------------------------------------------------------------

    private boolean inBox(BlockPos pos) {
        return Math.abs(pos.getX() - anchor.getX()) <= radius && Math.abs(pos.getZ() - anchor.getZ()) <= radius
                && pos.getY() >= minY && pos.getY() <= maxY;
    }

    /** Whether a place lies far enough inside the box for the walk area to have looked around it. */
    private boolean nearBox(Poi poi) {
        int margin = Purpose.MEET.arrive();
        return Math.abs(poi.x() - anchor.getX()) <= radius - margin && Math.abs(poi.z() - anchor.getZ()) <= radius - margin
                && poi.y() >= minY + margin && poi.y() <= maxY - margin;
    }

    /** Matches the route step limit of the wire format: under 128 blocks on each axis. */
    private static boolean shortStep(BlockPoint from, BlockPoint to) {
        return Math.abs((long) to.x() - from.x()) < 128 && Math.abs((long) to.y() - from.y()) < 128
                && Math.abs((long) to.z() - from.z()) < 128;
    }

    private static BlockPoint point(BlockPos pos) { return new BlockPoint(pos.getX(), pos.getY(), pos.getZ()); }

    private static Point center(BlockPos pos) { return new Point(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5); }
}
