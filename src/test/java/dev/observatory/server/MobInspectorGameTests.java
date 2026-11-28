package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class MobInspectorGameTests {
    @GameTest(template = "empty")
    public static void reportsMixedMobsAndPreservesSelectedMobUnderCap(GameTestHelper helper) {
        var cow = helper.spawn(EntityType.COW, new BlockPos(8, 1, 4));
        var zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(3, 1, 4));
        var bat = helper.spawn(EntityType.BAT, new BlockPos(5, 2, 4));
        ServerPlayer viewer = viewer(helper, new BlockPos(2, 1, 4));

        var mixed = MobInspector.snapshot(viewer, 10, 8, null, null);
        MobView livestock = get(mixed.mobs(), cow.getUUID());
        helper.assertTrue(livestock.type().equals("minecraft:cow") && livestock.category().equals("livestock")
                && livestock.navigation().equals("ground"), "Cow should be inspected as ground livestock");
        helper.assertTrue(get(mixed.mobs(), zombie.getUUID()).category().equals("hostile"),
                "Zombie should be inspected as hostile");
        helper.assertTrue(get(mixed.mobs(), bat.getUUID()).navigation().equals("other"),
                "Bat must not advertise a ground scan based on its inherited navigator");

        var capped = MobInspector.snapshot(viewer, 10, 1, cow.getUUID(), null);
        helper.assertTrue(capped.mobs().size() == 1 && capped.mobs().getFirst().id().equals(cow.getUUID()),
                "Selected livestock should survive the nearby cap even with a nearer hostile");
        helper.assertTrue(MobInspector.selected(viewer, cow.getUUID(), 10) == cow,
                "Direct UUID selection should resolve livestock");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void observesWanderGoalAndRequestedDestinationWithoutProbingAi(GameTestHelper helper) {
        var cow = helper.spawn(EntityType.COW, new BlockPos(4, 1, 4));
        cow.setOnGround(true);
        cow.setInLoveTime(80);
        for (int x = 3; x <= 6; x++) helper.setBlock(x, 0, 4, Blocks.STONE);

        BlockPos start = helper.absolutePos(new BlockPos(4, 1, 4));
        BlockPos end = helper.absolutePos(new BlockPos(5, 1, 4));
        BlockPos requested = helper.absolutePos(new BlockPos(8, 1, 4));
        Path partial = new Path(List.of(new Node(start.getX(), start.getY(), start.getZ()),
                new Node(end.getX(), end.getY(), end.getZ())), requested, false);
        partial.setNextNodeIndex(1);
        helper.assertTrue(cow.getNavigation().moveTo(partial, 1), "Fixture needs an active partial path");

        AtomicInteger eligibilityChecks = new AtomicInteger();
        RandomStrollGoal wander = new RandomStrollGoal(cow, 1) {
            @Override public boolean canUse() {
                eligibilityChecks.incrementAndGet();
                return false;
            }

            @Override public void start() {
                // Keep the fixture's partial route instead of generating a random destination.
            }
        };
        cow.goalSelector.addGoal(0, wander);
        var running = cow.goalSelector.getAvailableGoals().stream()
                .filter(goal -> goal.getGoal() == wander).findFirst().orElseThrow();
        running.start();

        ServerPlayer viewer = viewer(helper, new BlockPos(4, 1, 4));
        MobView view = get(MobInspector.snapshot(viewer, 10, 1, cow.getUUID(), null).mobs(), cow.getUUID());
        helper.assertTrue(view.intent().contains("Wandering") && view.intent().contains("partial path"),
                "Inspector should identify the running wander goal and the incomplete route");
        helper.assertTrue(new Point(requested.getX() + 0.5, requested.getY(), requested.getZ() + 0.5).equals(view.target()),
                "Requested destination should remain separate from the route endpoint");
        helper.assertTrue(view.path().size() == 2 && view.pathIndex() == 1 && view.canBreed(),
                "Observation should include active path progress and livestock love mode");
        helper.assertTrue(eligibilityChecks.get() == 0 && running.isRunning()
                && cow.getNavigation().getPath() == partial && partial.getNextNodeIndex() == 1
                && cow.getInLoveTime() == 80, "Inspection must leave goal, path and love state unchanged");
        helper.succeed();
    }

    private static MobView get(List<MobView> views, UUID id) {
        return views.stream().filter(view -> view.id().equals(id)).findFirst().orElseThrow();
    }

    private static ServerPlayer viewer(GameTestHelper helper, BlockPos relative) {
        BlockPos pos = helper.absolutePos(relative);
        ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(),
                new GameProfile(UUID.randomUUID(), "observatory-test"), ClientInformation.createDefault());
        player.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        return player;
    }
}
