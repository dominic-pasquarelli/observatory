package dev.observatory.model;

/** Protocol limits are fixed; configurable server limits may only narrow them. */
public final class InspectionLimits {
    public static final int PROTOCOL = 11;
    public static final int MAX_RADIUS = 64;
    public static final int MAX_MOBS = 48;
    public static final int MAX_PATH_NODES = 256;
    public static final int MAX_POIS = 256;
    public static final int MAX_SCAN_RADIUS = 24;
    public static final int MAX_TILES = 4096;
    public static final int MAX_WORLD_RADIUS = 24;
    public static final int MAX_WORLD_TILES = (2 * MAX_WORLD_RADIUS + 1) * (2 * MAX_WORLD_RADIUS + 1);
    public static final int MAX_WORLD_OFFSET = 64;
    public static final int GOLEM_RADIUS = 8;
    public static final int GOLEM_VERTICAL_RANGE = 6;
    public static final int MAX_STRUCTURE_BOXES = 96;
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
    private InspectionLimits() {}

    public static int radius(int requested) { return Math.clamp(requested, 8, MAX_RADIUS); }
    public static int scanRadius(int requested) { return Math.clamp(requested, 4, MAX_SCAN_RADIUS); }
    public static String text(String value) {
        if (value == null) return "";
        return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value;
    }
}
