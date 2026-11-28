package dev.observatory.model;

import java.util.List;
import java.util.UUID;

/** Immutable data shared by collectors, transport, UI, and future loader adapters. */
public final class InspectionData {
    private InspectionData() {}

    public record Point(double x, double y, double z) {}
    public record Destination(String kind, String dimension, int x, int y, int z) {}
    public record ScheduleEntry(int tick, String activity) {}
    public record VillagerView(UUID id, int entityId, String name, String profession,
            Point position, String activity, int age, int inventoryFoodUnits,
            boolean sleeping, boolean canBreed, List<Destination> destinations,
            List<Point> path, int pathIndex, List<ScheduleEntry> schedule, List<String> notes) {
        public VillagerView {
            destinations = List.copyOf(destinations);
            path = List.copyOf(path);
            schedule = List.copyOf(schedule);
            notes = List.copyOf(notes);
        }
    }
    public record PoiView(String kind, int x, int y, int z, int freeTickets) {}
    /** 0 = estimated connected walking surface, 1 = blocked frontier, 2 = unknown frontier. */
    public record Tile(int x, int y, int z, int status) {}
    public record AreaScan(UUID villager, Point origin, int radius, List<Tile> tiles,
            boolean truncated, String note) {
        public AreaScan { tiles = List.copyOf(tiles); }
    }
    public record Snapshot(long gameTick, long dayTime, String dimension,
            String status, String message, List<VillagerView> villagers,
            List<PoiView> pois, AreaScan scan) {
        public Snapshot {
            villagers = List.copyOf(villagers);
            pois = List.copyOf(pois);
        }
        public static Snapshot message(String status, String message) {
            return new Snapshot(0, 0, "", status, message, List.of(), List.of(), null);
        }
    }
}
