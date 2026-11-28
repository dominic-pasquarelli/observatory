package dev.observatory.server;

import dev.observatory.model.InspectionData.HorseView;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.horse.Horse;

final class HorseInspector {
    private HorseInspector() {}

    static HorseView sample(Mob mob) {
        if (mob.getType() != EntityType.HORSE || mob.getClass() != Horse.class) return null;
        Horse horse = (Horse)mob;
        var attributes = horse.getAttributes();
        if (!attributes.hasAttribute(Attributes.MAX_HEALTH) || !attributes.hasAttribute(Attributes.MOVEMENT_SPEED)
                || !attributes.hasAttribute(Attributes.JUMP_STRENGTH)) return null;
        double health = horse.getAttributeBaseValue(Attributes.MAX_HEALTH);
        double speed = horse.getAttributeBaseValue(Attributes.MOVEMENT_SPEED);
        double jump = horse.getAttributeBaseValue(Attributes.JUMP_STRENGTH);
        if (!Double.isFinite(health) || !Double.isFinite(speed) || !Double.isFinite(jump)
                || health < 0 || speed < 0 || jump < 0) return null;
        return new HorseView(health, speed, jump, horse.isTamed(), horse.getHealth() >= horse.getMaxHealth(),
                Math.max(0, horse.getInLoveTime()), horse.isVehicle() || horse.isPassenger());
    }
}
