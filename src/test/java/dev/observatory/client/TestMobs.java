package dev.observatory.client;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.WardenView;
import java.util.List;
import java.util.UUID;

/** Builds observation records for client text and ordering tests. */
final class TestMobs {
    static final String OVERWORLD = "minecraft:overworld";

    private TestMobs() {}

    static Builder mob(int id, String name) { return new Builder(new UUID(0, id), name); }

    static Snapshot snapshot(MobView... mobs) {
        return new Snapshot(100, 6000, OVERWORLD, "ok", "", List.of(mobs), List.of(), null);
    }

    static final class Builder {
        private final UUID id;
        private final String name;
        private Point position = new Point(0.5, 64, 0.5);
        private String type = "minecraft:cow";
        private String category = "livestock";
        private String navigation = "ground";
        private int age;
        private List<Destination> destinations = List.of();
        private List<ScheduleEntry> schedule = List.of();
        private List<Point> path = List.of();
        private TradeListing trades;
        private HorseView horse;
        private WardenView warden;
        private EntityTarget attackTarget;
        private BlockPoint targetBlock;

        private Builder(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        Builder at(double x, double y, double z) { position = new Point(x, y, z); return this; }
        Builder type(String value, String group) { type = value; category = group; return this; }
        Builder navigation(String value) { navigation = value; return this; }
        Builder age(int value) { age = value; return this; }
        Builder destinations(Destination... values) { destinations = List.of(values); return this; }
        Builder schedule(ScheduleEntry... values) { schedule = List.of(values); return this; }
        Builder path(Point... values) { path = List.of(values); return this; }
        Builder trades(TradeListing value) { trades = value; return this; }
        Builder horse(HorseView value) { horse = value; return this; }
        Builder warden(WardenView value) { warden = value; return this; }
        Builder attack(EntityTarget value) { attackTarget = value; return this; }
        Builder targetBlock(BlockPoint value) { targetBlock = value; return this; }

        MobView build() {
            return new MobView(id, id.hashCode(), name, "", position, "minecraft:idle", age, 0, false, false,
                    destinations, path, 0, schedule, List.of(), type, category, navigation, "", null,
                    10, 10, trades, null, horse, null, targetBlock, attackTarget, warden);
        }
    }
}
