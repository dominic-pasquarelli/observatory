package dev.observatory.client;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerRow;

/** One row of the Nearby list: an observed mob or a loaded monster spawner. */
sealed interface NearbyRow {
    /** The identity that survives a refresh: a mob's UUID or a spawner's block. */
    Object key();
    /** The first line of the row, which the name sort and the search use. */
    String name();
    /** A registry id: the mob's type, or the type a spawner makes next (blank when unknown). */
    String type();
    Point position();

    record OfMob(MobView mob) implements NearbyRow {
        @Override public Object key() { return mob.id(); }
        @Override public String name() { return mob.name(); }
        @Override public String type() { return mob.type(); }
        @Override public Point position() { return mob.position(); }
    }

    record OfSpawner(SpawnerRow spawner) implements NearbyRow {
        @Override public Object key() { return spawner.block(); }
        @Override public String name() { return SpawnerText.name(spawner); }
        @Override public String type() { return spawner.entityId(); }
        @Override public Point position() { return spawner.center(); }
    }
}
