package dev.observatory.client;

import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WardenView;
import dev.observatory.model.InspectionLimits;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.AngerLevel;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.entity.EntityTypeTest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Builds a readout from entity data the active client has already received. */
final class ClientObservation {
    private static final int MAX_CANDIDATES = InspectionLimits.MAX_MOBS * 8;

    private ClientObservation() {}

    static Snapshot snapshot(Minecraft game, int requestedRadius, UUID selected) {
        ClientLevel level = game.level;
        LocalPlayer player = game.player;
        if (level == null || player == null) return Snapshot.message("waiting", "Waiting for world data.");

        int radius = InspectionLimits.radius(requestedRadius);
        double radiusSquared = (double) radius * radius;
        var area = player.getBoundingBox().inflate(radius);
        var tracked = new ArrayList<Mob>();
        level.getEntities(EntityTypeTest.forClass(Mob.class), area,
                mob -> visible(level, player, mob, radiusSquared), tracked, MAX_CANDIDATES);

        boolean truncated = tracked.size() > InspectionLimits.MAX_MOBS;
        if (tracked.size() >= MAX_CANDIDATES && selected != null
                && tracked.stream().noneMatch(mob -> mob.getUUID().equals(selected))) {
            var requested = new ArrayList<Mob>(1);
            level.getEntities(EntityTypeTest.forClass(Mob.class), area,
                    mob -> mob.getUUID().equals(selected) && visible(level, player, mob, radiusSquared), requested, 1);
            tracked.addAll(requested);
        }
        tracked.sort(Comparator.comparing((Mob mob) -> !mob.getUUID().equals(selected))
                .thenComparingDouble(mob -> mob.distanceToSqr(player))
                .thenComparing(Mob::getUUID));

        List<MobView> views = tracked.stream().limit(InspectionLimits.MAX_MOBS).map(ClientObservation::view).toList();
        String message = "Mobs tracked by this client.";
        if (truncated) message += " Nearby list limited to " + InspectionLimits.MAX_MOBS + " mobs.";
        return new Snapshot(level.getGameTime(), level.getDayTime(), level.dimension().location().toString(),
                "ok", message, views, List.of(), null);
    }

    private static boolean visible(ClientLevel level, LocalPlayer player, Mob mob, double radiusSquared) {
        if (!mob.isAlive() || mob.isInvisibleTo(player) || !(mob.distanceToSqr(player) <= radiusSquared)) return false;
        var chunk = mob.chunkPosition();
        return level.getChunkSource().getChunk(chunk.x, chunk.z, ChunkStatus.FULL, false) != null;
    }

    private static MobView view(Mob mob) {
        var pos = mob.position();
        String profession = mob instanceof Villager villager
                ? InspectionLimits.text(BuiltInRegistries.VILLAGER_PROFESSION
                        .getKey(villager.getVillagerData().getProfession()).toString()) : "";
        // The client has the baby flag, but no server-side age or breeding timer.
        int age = mob.isBaby() ? -1 : 0;
        WardenView anger = null;
        if (mob instanceof Warden warden) {
            int score = warden.getClientAngerLevel();
            anger = new WardenView(score, AngerLevel.ANGRY.getMinimumAnger(),
                    AngerLevel.byAnger(score).name().toLowerCase(Locale.ROOT), null, null);
        }
        return new MobView(mob.getUUID(), mob.getId(), InspectionLimits.text(mob.getName().getString()),
                profession, new Point(pos.x, pos.y, pos.z), "", age, 0, mob.isSleeping(), false,
                List.of(), List.of(), 0, List.of(), List.of(),
                InspectionLimits.text(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString()),
                category(mob), "", "", null, mob.getHealth(), mob.getMaxHealth(), null, null, null, null,
                null, null, anger);
    }

    private static String category(Mob mob) {
        if (mob instanceof Villager) return "villager";
        if (mob instanceof Enemy || mob.getType().getCategory() == MobCategory.MONSTER) return "hostile";
        return mob instanceof Animal ? "livestock" : "other";
    }
}
