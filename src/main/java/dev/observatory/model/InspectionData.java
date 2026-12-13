package dev.observatory.model;

import java.util.List;
import java.util.UUID;

/** Immutable data shared by collectors, transport, UI, and future loader adapters. */
public final class InspectionData {
    private InspectionData() {}

    public record Point(double x, double y, double z) {}
    public record BlockPoint(int x, int y, int z) {}
    public record EntityTarget(String name, String type, Point position) {}
    public record WardenView(int anger, int angryThreshold, String state, EntityTarget suspect, BlockPoint disturbance) {}
    /**
     * A block an enderman could pick up or set down now, with the chance one pickup or placing try chooses it.
     * See docs/ENDERMEN.md.
     */
    public record EndermanBlock(int x, int y, int z, String block, float chance) {}
    /**
     * An enderman's teleport triggers, stare check and griefing, as observed. See docs/ENDERMEN.md and ADR 0034.
     *
     * @param carried the block it carries, or null
     * @param creepy whether it has a target and screams
     * @param staredAt whether a player's stare started its current anger
     * @param day whether the level counts as day for the daylight teleport
     * @param daylightWaitTicks ticks until the daylight teleport may roll again after its last target change; 0 when it may
     * @param light the light value the daylight roll reads at its eyes, from 0 to 1
     * @param sky whether its block sees the sky
     * @param daylightChance the chance per tick of a daylight teleport now, 0 when it can't
     * @param wet whether water, rain or a bubble column touches it: it takes damage and almost surely teleports each tick
     * @param viewerDistance the viewing player's distance, or -1 when not in the same level
     * @param viewerLooking whether the viewer is looking at it closely enough to anger it now
     * @param viewerMasked whether the viewer wears a carved pumpkin or another ender mask
     * @param viewerSight whether it is in the viewer's line of sight
     * @param stareCone how far off-centre, in degrees, the viewer's look may be at this distance and still count
     * @param chaseTarget the name of what it is chasing, or null
     * @param chaseDistance the distance to that target, or -1
     * @param chasePlayer whether that target is a player: only a chased player draws chase teleports
     * @param griefing whether the mobGriefing rule lets it take and place blocks
     * @param pickupChance the chance one pickup try takes a block, from where it stands
     * @param holdable blocks a pickup try could take now
     * @param placeSpots spots where a placing try could set its block down now
     */
    public record EndermanView(String carried, boolean creepy, boolean staredAt, boolean day, int daylightWaitTicks,
            float light, boolean sky, float daylightChance, boolean wet, float viewerDistance, boolean viewerLooking,
            boolean viewerMasked, boolean viewerSight, float stareCone, String chaseTarget, float chaseDistance,
            boolean chasePlayer, boolean griefing, float pickupChance, List<EndermanBlock> holdable, List<EndermanBlock> placeSpots) {
        public EndermanView {
            holdable = List.copyOf(holdable);
            placeSpots = List.copyOf(placeSpots);
        }
    }
    public record BellView(Point center, double hearingRadius) {}
    public record HorseView(double baseHealth, double baseSpeed, double baseJump, boolean tamed,
            boolean fullHealth, int loveTicks, boolean mounted) {}
    public record AllayView(boolean dancing, boolean canDuplicate, long cooldownTicks) {}
    /** Block coordinates of an inclusive world volume. */
    public record BlockBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}
    public record StructureBox(String kind, BlockBounds bounds, boolean piece, boolean allaySource) {
        public StructureBox(String kind, BlockBounds bounds, boolean piece) {
            this(kind, bounds, piece, false);
        }
    }
    public record Destination(String kind, String dimension, int x, int y, int z) {}
    public record ScheduleEntry(int tick, String activity) {}
    public enum ScanMode { NONE, CURRENT, OPEN_GATES }
    public enum WorldLayer {
        NONE, HOSTILE_SPAWN, BLOCK_LIGHT, CHUNKS, SKY_LIGHT, SLIME_CHUNKS, GOLEM_SPAWN, STRUCTURES,
        GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN, SPAWNER;

        public boolean chunkTiles() { return this == CHUNKS || this == SLIME_CHUNKS; }
        public boolean farmTiles() {
            return this == GUARDIAN_SPAWN || this == PILLAGER_SPAWN || this == PASSIVE_SPAWN || this == SPAWNER;
        }
    }
    /** One exact block the viewer chose, named with the dimension the viewer saw it in. */
    public record WorldTarget(String dimension, int x, int y, int z) {
        public WorldTarget {
            if (dimension == null) throw new IllegalArgumentException("A world target needs its dimension");
        }
        public BlockPoint block() { return new BlockPoint(x, y, z); }
    }
    /**
     * An explicit refresh or removal of the viewer's world overlay. {@code target} is only used by
     * {@link WorldLayer#SPAWNER}: the spawner to check, or null for the nearest loaded one.
     */
    public record WorldRequest(WorldLayer layer, int yOffset, int requestId, WorldTarget target) {
        public WorldRequest {
            if (target != null && layer != WorldLayer.SPAWNER) {
                throw new IllegalArgumentException("Only the spawner layer takes a target block");
            }
        }
        public WorldRequest(WorldLayer layer, int yOffset, int requestId) { this(layer, yOffset, requestId, null); }
    }
    /** A fence anchor and clicked face, or an explicit removal of the current enclosure. */
    public record EnclosureRequest(int x, int y, int z, int face, int requestId, boolean clear) {}
    /**
     * CLOSED: every edge stops movement (a wall, fence, or closed gate). CLOSED_TO_WANDERING: the
     * walking rules can't leave, but at least one edge only stops path choice, such as rails or
     * a deep drop, which a pushed or led animal can still cross.
     */
    public enum EnclosureStatus {
        SCANNING, CLOSED, OPEN, UNKNOWN, AMBIGUOUS, CLOSED_TO_WANDERING;

        /** Whether the walking rules found no way out, physically or only by AI avoidance. */
        public boolean enclosed() { return this == CLOSED || this == CLOSED_TO_WANDERING; }
    }
    /** Why the walking rules stop at a pen edge. Only walls and gates also stop a pushed animal. */
    public enum BarrierKind {
        WALL, GATE, DROP, RAIL, HAZARD, AVOIDED, UNKNOWN;

        public boolean physical() { return this == WALL || this == GATE; }
    }
    /** The notable feature of one step on an escape route. */
    public enum RouteStep { GAP, GATE, DOOR, JUMP, DROP, SWIM, DIAGONAL }
    public record EnclosureCell(int x, int y, int z) {}
    /** One face of a boundary cell. {@code side} is a horizontal Direction's 2D data value. */
    public record EnclosureEdge(int x, int y, int z, int side, BarrierKind kind) {
        public EnclosureEdge {
            if (side < 0 || side > 3) throw new IllegalArgumentException("Edge side must be a horizontal 2D value");
        }
    }
    public record WeakSpot(int x, int y, int z, RouteStep kind) {}
    /**
     * One species' walking-rule result for a pen: its status, a note, and for a species that can
     * walk out, the shortest route found and its notable steps, the step most likely to cross the
     * boundary first. A view's first check traced the pen outline; later ones are other species
     * found inside.
     */
    public record EnclosureCheck(String type, boolean baby, int inside, EnclosureStatus status, String note,
            List<BlockPoint> route, List<WeakSpot> spots) {
        public EnclosureCheck {
            route = List.copyOf(route);
            spots = List.copyOf(spots);
        }
    }
    /**
     * {@code loveTicks} counts down while the animal is in love mode. {@code activity} names its
     * current movement behavior; {@code wantsOut} means its movement target lies outside the pen.
     */
    public record EnclosureAnimal(UUID id, int entityId, String name, String type, Point position, int age, HorseView horse,
            int loveTicks, String activity, boolean wantsOut) {
        public EnclosureAnimal(UUID id, int entityId, String name, String type, Point position, int age, HorseView horse) {
            this(id, entityId, name, type, position, age, horse, horse == null ? 0 : horse.loveTicks(), "", false);
        }
        public EnclosureAnimal(UUID id, String name, String type, Point position, int age, HorseView horse) {
            this(id, -1, name, type, position, age, horse);
        }
    }
    public record EnclosureView(EnclosureStatus status, Point anchor, List<EnclosureCell> cells,
            List<EnclosureAnimal> animals, int totalAnimals, String note, int requestId, long sampledAt,
            List<EnclosureEdge> edges, List<EnclosureCheck> checks) {
        public EnclosureView {
            cells = List.copyOf(cells);
            animals = List.copyOf(animals);
            edges = List.copyOf(edges);
            checks = List.copyOf(checks);
        }
        public EnclosureView(EnclosureStatus status, Point anchor, List<EnclosureCell> cells,
                List<EnclosureAnimal> animals, int totalAnimals, String note, int requestId, long sampledAt) {
            this(status, anchor, cells, animals, totalAnimals, note, requestId, sampledAt, List.of(), List.of());
        }
        public EnclosureView(EnclosureStatus status, Point anchor, List<EnclosureCell> cells,
                List<EnclosureAnimal> animals, int totalAnimals, String note) {
            this(status, anchor, cells, animals, totalAnimals, note, 0, 0);
        }
        public EnclosureView withRequest(int id, long at) {
            return new EnclosureView(status, anchor, cells, animals, totalAnimals, note, id, at, edges, checks);
        }
    }
    public record WorldTile(int x, int y, int z, int value) {}
    /**
     * nearbyCount is -1 when the loaded population is unavailable. {@code check} holds the attempt blocks at
     * every feet height, the nearby count's box, the attempt odds and nearby spawners; null when not inspected.
     */
    public record SpawnerView(Point center, String entityId, int delay, int minDelay, int maxDelay, int spawnCount,
            int spawnRange, int activationRange, int nearbyCount, int nearbyLimit, boolean active,
            boolean customPosition, boolean customRules, SpawnerData.Check check) {
        public SpawnerView(Point center, String entityId, int delay, int minDelay, int maxDelay, int spawnCount,
                int spawnRange, int activationRange, int nearbyCount, int nearbyLimit, boolean active,
                boolean customPosition, boolean customRules) {
            this(center, entityId, delay, minDelay, maxDelay, spawnCount, spawnRange, activationRange, nearbyCount,
                    nearbyLimit, active, customPosition, customRules, null);
        }
    }
    /**
     * A loaded ordinary monster spawner as a Nearby row. {@code entityId} is blank when the next
     * entry has no stored type; {@code delay} is -1 while the timer is being reset. {@code active}
     * means a player stood within {@code activationRange} when the row was read.
     */
    public record SpawnerRow(BlockPoint block, String entityId, int delay, int activationRange, boolean active) {
        public Point center() { return new Point(block.x() + 0.5, block.y() + 0.5, block.z() + 0.5); }
    }
    /**
     * Spawner rows nearest the viewer first. {@code truncated} means more loaded spawners were in
     * range than the rows hold, or a chunk had too many block entities to read them all.
     */
    public record SpawnerList(List<SpawnerRow> rows, boolean truncated) {
        public static final SpawnerList EMPTY = new SpawnerList(List.of(), false);
        public SpawnerList { rows = List.copyOf(rows); }
    }
    public record WorldOverlay(WorldLayer layer, Point origin, int radius, List<WorldTile> tiles,
            boolean complete, String note, int requestId, long sampledAt, BlockBounds attemptBounds,
            List<StructureBox> structures, SpawnerView spawner) {
        public WorldOverlay {
            tiles = List.copyOf(tiles);
            structures = List.copyOf(structures);
        }
        public WorldOverlay(WorldLayer layer, Point origin, int radius, List<WorldTile> tiles,
                boolean complete, String note) {
            this(layer, origin, radius, tiles, complete, note, 0, 0);
        }
        public WorldOverlay(WorldLayer layer, Point origin, int radius, List<WorldTile> tiles,
                boolean complete, String note, int requestId, long sampledAt) {
            this(layer, origin, radius, tiles, complete, note, requestId, sampledAt, null, List.of(), null);
        }
        public WorldOverlay withRequest(int id, long sampledAt) {
            return new WorldOverlay(layer, origin, radius, tiles, complete, note, id, sampledAt, attemptBounds, structures, spawner);
        }
        public WorldOverlay withAttemptBounds(BlockBounds bounds) {
            return new WorldOverlay(layer, origin, radius, tiles, complete, note, requestId, sampledAt, bounds, structures, spawner);
        }
        public WorldOverlay withStructures(List<StructureBox> boxes) {
            return new WorldOverlay(layer, origin, radius, tiles, complete, note, requestId, sampledAt, attemptBounds, boxes, spawner);
        }
        public WorldOverlay withSpawner(SpawnerView view) {
            return new WorldOverlay(layer, origin, radius, tiles, complete, note, requestId, sampledAt, attemptBounds, structures, view);
        }
    }
    public record TradeItem(String item, int count, String detail) {}
    public record TradeOffer(TradeItem first, TradeItem second, TradeItem result, int uses, int maxUses) {
        public boolean outOfStock() { return uses >= maxUses; }
    }
    public record TradeListing(int level, int experience, boolean generated, boolean truncated, List<TradeOffer> offers) {
        public TradeListing { offers = List.copyOf(offers); }
    }
    public record MobView(UUID id, int entityId, String name, String profession,
            Point position, String activity, int age, int inventoryFoodUnits,
            boolean sleeping, boolean canBreed, List<Destination> destinations,
            List<Point> path, int pathIndex, List<ScheduleEntry> schedule, List<String> notes,
            String type, String category, String navigation, String intent, Point target,
            float health, float maxHealth, TradeListing trades, BellView bell, HorseView horse, AllayView allay,
            BlockPoint targetBlock, EntityTarget attackTarget, WardenView warden, EndermanView enderman) {
        public MobView {
            destinations = List.copyOf(destinations);
            path = List.copyOf(path);
            schedule = List.copyOf(schedule);
            notes = List.copyOf(notes);
        }
        public MobView(UUID id, int entityId, String name, String profession,
                Point position, String activity, int age, int inventoryFoodUnits,
                boolean sleeping, boolean canBreed, List<Destination> destinations,
                List<Point> path, int pathIndex, List<ScheduleEntry> schedule, List<String> notes,
                String type, String category, String navigation, String intent, Point target,
                float health, float maxHealth, TradeListing trades, BellView bell, HorseView horse, AllayView allay,
                BlockPoint targetBlock, EntityTarget attackTarget, WardenView warden) {
            this(id, entityId, name, profession, position, activity, age, inventoryFoodUnits, sleeping, canBreed,
                    destinations, path, pathIndex, schedule, notes, type, category, navigation, intent, target, health,
                    maxHealth, trades, bell, horse, allay, targetBlock, attackTarget, warden, null);
        }
        public MobView withEnderman(EndermanView view) {
            return new MobView(id, entityId, name, profession, position, activity, age, inventoryFoodUnits, sleeping,
                    canBreed, destinations, path, pathIndex, schedule, notes, type, category, navigation, intent, target,
                    health, maxHealth, trades, bell, horse, allay, targetBlock, attackTarget, warden, view);
        }
    }
    public record PoiView(String kind, int x, int y, int z, int freeTickets) {}
    /** 0 = connected surface, 1 = blocked frontier, 2 = unknown, 3 = connected with gates open. */
    public record Tile(int x, int y, int z, int status) {}
    public record AreaScan(UUID mob, Point origin, int radius, List<Tile> tiles,
            boolean truncated, String note, String mode, boolean complete, boolean comparisonAvailable,
            int connected, int additional, int gates) {
        public AreaScan { tiles = List.copyOf(tiles); }
    }
    public record Snapshot(long gameTick, long dayTime, String dimension,
            String status, String message, List<MobView> mobs,
            List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure, ApiaryData.View apiary,
            VillageData.View village, WanderData.View wander, SpawnerList spawners, TeleportData.View teleport) {
        public Snapshot {
            mobs = List.copyOf(mobs);
            pois = List.copyOf(pois);
            if (spawners == null) spawners = SpawnerList.EMPTY;
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure,
                ApiaryData.View apiary, VillageData.View village, WanderData.View wander, SpawnerList spawners) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, wander,
                    spawners, null);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure,
                ApiaryData.View apiary, VillageData.View village, WanderData.View wander) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, wander,
                    SpawnerList.EMPTY);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure,
                ApiaryData.View apiary, VillageData.View village) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, null);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure,
                ApiaryData.View apiary) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, null, null);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, null);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, null);
        }
        public Snapshot(long gameTick, long dayTime, String dimension, String status, String message,
                List<MobView> mobs, List<PoiView> pois, AreaScan scan, WorldOverlay world, EnclosureView enclosure) {
            this(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, null);
        }
        public Snapshot withScan(AreaScan area) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, area, world, enclosure, apiary, village, wander, spawners, teleport);
        }
        public Snapshot withWorld(WorldOverlay overlay) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, overlay, enclosure, apiary, village, wander, spawners, teleport);
        }
        public Snapshot withEnclosure(EnclosureView view) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, view, apiary, village, wander, spawners, teleport);
        }
        public Snapshot withApiary(ApiaryData.View view) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, view, village, wander, spawners, teleport);
        }
        public Snapshot withVillage(VillageData.View view) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, view, wander, spawners, teleport);
        }
        public Snapshot withWander(WanderData.View view) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, view, spawners, teleport);
        }
        public Snapshot withSpawners(SpawnerList list) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, wander, list, teleport);
        }
        public Snapshot withTeleport(TeleportData.View view) {
            return new Snapshot(gameTick, dayTime, dimension, status, message, mobs, pois, scan, world, enclosure, apiary, village, wander, spawners, view);
        }
        public Snapshot withMessage(String text) {
            return new Snapshot(gameTick, dayTime, dimension, status, text, mobs, pois, scan, world, enclosure, apiary, village, wander, spawners, teleport);
        }
        public static Snapshot message(String status, String message) {
            return new Snapshot(0, 0, "", status, message, List.of(), List.of(), null);
        }
    }
}
