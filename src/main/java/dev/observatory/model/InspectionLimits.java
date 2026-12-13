package dev.observatory.model;

/** Protocol limits are fixed; configurable server limits may only narrow them. */
public final class InspectionLimits {
    public static final int PROTOCOL = 17;
    public static final int MAX_RADIUS = 64;
    public static final int MAX_MOBS = 48;
    public static final int MAX_PATH_NODES = 256;
    public static final int MAX_POIS = 256;
    /** Spawner rows in one snapshot: the nearest this many; a longer list is marked truncated. */
    public static final int MAX_SPAWNER_ROWS = 32;
    public static final int MAX_SCAN_RADIUS = 24;
    public static final int MAX_TILES = 4096;
    public static final int MAX_WORLD_RADIUS = 24;
    public static final int MAX_WORLD_TILES = (2 * MAX_WORLD_RADIUS + 1) * (2 * MAX_WORLD_RADIUS + 1);
    public static final int MAX_WORLD_OFFSET = 64;
    public static final int GOLEM_RADIUS = 8;
    public static final int GOLEM_VERTICAL_RANGE = 6;
    public static final int MAX_STRUCTURE_BOXES = 96;
    /** A spawner check covers three feet heights of the World layer's square. */
    public static final int MAX_SPAWNER_CELLS = 3 * MAX_WORLD_TILES;
    /** Spawners listed for planning where to stand, nearest first. */
    public static final int MAX_SPAWNER_SITES = 16;
    /** Mobs drawn in a spawner's count box; the count itself is not capped by this. */
    public static final int MAX_SPAWNER_BODIES = 32;
    public static final int MAX_ENCLOSURE_RADIUS = 24;
    public static final int MAX_ENCLOSURE_CELLS = (2 * MAX_ENCLOSURE_RADIUS + 1) * (2 * MAX_ENCLOSURE_RADIUS + 1);
    public static final int MAX_ENCLOSURE_ANIMALS = 96;
    public static final int MAX_ENCLOSURE_EDGES = 4096;
    public static final int MAX_ENCLOSURE_CHECKS = 6;
    public static final int MAX_ROUTE_POINTS = 160;
    public static final int MAX_WEAK_SPOTS = 8;
    public static final int MAX_TEXT = 256;
    public static final int MAX_DESTINATIONS = 8;
    public static final int MAX_SCHEDULE = 64;
    public static final int MAX_NOTES = 8;
    public static final int MAX_TRADE_OFFERS = 24;
    /** Horizontal radius of a bee check's surveyed box around the clicked hive. */
    public static final int MAX_APIARY_RADIUS = 48;
    /** The box spans this far below and above the clicked hive. */
    public static final int APIARY_BELOW = 16;
    public static final int APIARY_ABOVE = 24;
    public static final int MAX_APIARY_COLUMNS = (2 * MAX_APIARY_RADIUS + 1) * (2 * MAX_APIARY_RADIUS + 1);
    public static final int MAX_APIARY_HIVES = 16;
    public static final int MAX_APIARY_BEES = 48;
    public static final int MAX_APIARY_MARKERS = 1024;
    public static final int MAX_APIARY_TRAILS = 4;
    /** Horizontal radius of a village check's box around the bell or villager. */
    public static final int MAX_VILLAGE_RADIUS = 48;
    /** The box spans this far below and above its anchor. */
    public static final int VILLAGE_BELOW = 24;
    public static final int VILLAGE_ABOVE = 24;
    /** Standing spots the walk area may hold; past this it stops and reports itself unfinished. */
    public static final int MAX_VILLAGE_AREA = 65_536;
    /** Standing spots sent; a larger walk area is sent in part and marked so. */
    public static final int MAX_VILLAGE_CELLS = 32_768;
    public static final int MAX_VILLAGE_RESIDENTS = 48;
    public static final int MAX_VILLAGE_POIS = 512;
    /** Distinct POI type ids in one check; a place of a further type is sent without its id. */
    public static final int MAX_VILLAGE_POI_TYPES = 64;
    public static final int MAX_VILLAGE_SCHEDULES = 8;
    public static final int MAX_VILLAGE_SPANS = 32;
    /** Three routes from now and three through a day for every resident. */
    public static final int MAX_VILLAGE_ROUTES = 6 * MAX_VILLAGE_RESIDENTS;
    public static final int MAX_VILLAGE_ROUTE_NODES = 256;
    public static final int MAX_VILLAGE_MARKERS = 512;
    public static final int MAX_VILLAGE_FINDINGS = 12;
    /** Horizontal radius of a wander check's box around the mob. */
    public static final int MAX_WANDER_RADIUS = 24;
    /** The box spans this far below and above the mob. */
    public static final int WANDER_BELOW = 12;
    public static final int WANDER_ABOVE = 12;
    /** Standing spots the area may hold; past this the area pull is left out and marked unfinished. */
    public static final int MAX_WANDER_AREA = 32_768;
    /**
     * Spots sent; the ones with the lowest odds are left out past this, and the view says so.
     * Kept small enough that a snapshot with every overlay at its largest fits the 1 MiB packet.
     */
    public static final int MAX_WANDER_CELLS = 6_144;
    public static final int MAX_WANDER_NOTES = 8;
    /** A wander box is at most 15 blocks to each side of the mob and 7 above and below. */
    public static final int MAX_WANDER_HORIZONTAL = 15;
    public static final int MAX_WANDER_VERTICAL = 7;
    /** How far across a wander cell may lie from the mob: the box, a draw box and a wide body. */
    public static final int WANDER_CELL_REACH = MAX_WANDER_RADIUS + MAX_WANDER_HORIZONTAL + 2;
    /**
     * Random-teleport landing blocks sent; the ones with the lowest odds are left out past this, and the
     * view says so. A random teleport reaches about 4,200 columns, most with one or two floors.
     */
    public static final int MAX_TELEPORT_CELLS = 4_096;
    /** Chase-teleport landing blocks sent: its square is 8 blocks across. */
    public static final int MAX_CHASE_CELLS = 1_024;
    public static final int MAX_TELEPORT_NOTES = 8;
    /** How far across a landing block may lie from the enderman: the random square and a chase's reach. */
    public static final int TELEPORT_CELL_REACH = 40;
    /** How far below its lowest draw a column is followed down; deeper drops count as unknown. */
    public static final int MAX_TELEPORT_DESCENT = 384;
    /** Blocks an enderman could pick up, or spots it could place, sent with its details. */
    public static final int MAX_ENDERMAN_BLOCKS = 16;
    private InspectionLimits() {}

    public static int radius(int requested) { return Math.clamp(requested, 8, MAX_RADIUS); }
    public static int scanRadius(int requested) { return Math.clamp(requested, 4, MAX_SCAN_RADIUS); }
    public static String text(String value) {
        if (value == null) return "";
        return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value;
    }
}
