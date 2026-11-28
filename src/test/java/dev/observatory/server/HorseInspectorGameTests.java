package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class HorseInspectorGameTests {
    @GameTest(template = "empty")
    public static void reportsHorsePairWithoutChangingBreedingStateOrRandomSequence(GameTestHelper helper) {
        var first = helper.spawn(EntityType.HORSE, new BlockPos(5, 1, 5));
        first.setNoAi(true);
        first.setAge(0);
        first.setTamed(true);
        first.getAttribute(Attributes.MAX_HEALTH).setBaseValue(24.0);
        first.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.26);
        first.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(0.74);
        first.setHealth(19.0F);
        first.setInLoveTime(81);

        var second = helper.spawn(EntityType.HORSE, new BlockPos(7, 1, 5));
        second.setNoAi(true);
        second.setAge(220);
        var donkey = helper.spawn(EntityType.DONKEY, new BlockPos(9, 1, 5));
        donkey.setNoAi(true);

        long seed = 735029L;
        first.getRandom().setSeed(seed);
        var snapshot = MobInspector.snapshot(viewer(helper), 10, 8, first.getUUID(), null);
        helper.assertTrue(new HorseView(24.0, 0.26, 0.74, true, false, 81, false)
                        .equals(view(snapshot.mobs(), first.getUUID()).horse()),
                "The selected horse should expose unmodified base stats and individual breeding state");
        MobView other = view(snapshot.mobs(), second.getUUID());
        helper.assertTrue(other.horse() != null && other.age() == 220,
                "A nearby horse and its cooldown should remain available for comparison");
        helper.assertTrue(view(snapshot.mobs(), donkey.getUUID()).horse() == null,
                "Donkeys must not be passed to the vanilla horse-only comparison");
        helper.assertTrue(first.getInLoveTime() == 81 && first.getHealth() == 19.0F && second.getAge() == 220
                        && first.getRandom().nextLong() == RandomSource.create(seed).nextLong(),
                "Sampling must preserve love, health, age and the horse random sequence");
        helper.succeed();
    }

    private static MobView view(List<MobView> mobs, UUID id) {
        return mobs.stream().filter(mob -> mob.id().equals(id)).findFirst().orElseThrow();
    }

    private static ServerPlayer viewer(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(4, 1, 5));
        var viewer = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "observatory-test"),
                ClientInformation.createDefault());
        viewer.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        return viewer;
    }
}
