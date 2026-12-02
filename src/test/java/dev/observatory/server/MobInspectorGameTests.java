package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.monster.warden.AngerLevel;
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
        helper.assertTrue(new BlockPoint(requested.getX(), requested.getY(), requested.getZ()).equals(view.targetBlock()),
                "Requested block should still be visible when the active path stops short");
        helper.assertTrue(view.path().size() == 2 && view.pathIndex() == 1 && view.canBreed(),
                "Observation should include active path progress and livestock love mode");
        var mapProbe = new MapDiagnosticsProbe(helper.getLevel(), start, 8, false);
        var mapMob = mapProbe.mobs(helper.getLevel()).stream()
                .filter(mob -> mob.id().equals(cow.getUUID())).findFirst().orElseThrow();
        helper.assertTrue(mapMob.path().equals(view.path()) && mapMob.pathIndex() == view.pathIndex()
                && mapMob.target().equals(view.target()) && mapMob.partialPath() && !mapMob.pathTruncated(),
                "The map should preserve observed navigation and distinguish a partial path from its requested block");
        helper.assertTrue(eligibilityChecks.get() == 0 && running.isRunning()
                && cow.getNavigation().getPath() == partial && partial.getNextNodeIndex() == 1
                && cow.getInLoveTime() == 80, "Both observations must leave goal, path and love state unchanged");
        cow.getNavigation().stop();
        var idle = mapProbe.mobs(helper.getLevel()).stream()
                .filter(mob -> mob.id().equals(cow.getUUID())).findFirst().orElseThrow();
        helper.assertTrue(idle.path().isEmpty() && idle.target() == null && !mapMob.path().isEmpty(),
                "The map should clear inactive routes while previously captured paths remain unchanged");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void exposesAnOrdinaryMobConfrontationWithoutInventingAWalkBlock(GameTestHelper helper) {
        var zombie = helper.spawn(EntityType.ZOMBIE, new BlockPos(4, 1, 4));
        var cow = helper.spawn(EntityType.COW, new BlockPos(7, 1, 4));
        cow.setCustomName(Component.literal("Clover"));
        zombie.setTarget(cow);
        ServerPlayer viewer = viewer(helper, new BlockPos(4, 1, 3));

        MobView observed = get(MobInspector.snapshot(viewer, 10, 8, null, null).mobs(), zombie.getUUID());
        var attack = observed.attackTarget();
        helper.assertTrue(attack != null && attack.name().equals("Clover") && attack.type().equals("minecraft:cow")
                        && attack.position().equals(new Point(cow.getX(), cow.getY(), cow.getZ())),
                "An unselected nearby hostile should report the entity it currently targets");
        helper.assertTrue(observed.target() == null && observed.targetBlock() == null,
                "An attack entity must not be mistaken for a requested navigation block");

        zombie.setNoAi(true);
        MobView disabled = get(MobInspector.snapshot(viewer, 10, 8, null, null).mobs(), zombie.getUUID());
        helper.assertTrue(disabled.attackTarget() == null && disabled.intent().equals("AI disabled"),
                "A frozen AI target must not be displayed as an active confrontation");
        zombie.setNoAi(false);

        cow.discard();
        MobView removed = get(MobInspector.snapshot(viewer, 10, 8, null, null).mobs(), zombie.getUUID());
        helper.assertTrue(removed.attackTarget() == null,
                "A removed entity must not be displayed as an active combat target");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void separatesWardenAngerSuspectAttackAndWalkMemories(GameTestHelper helper) {
        var warden = helper.spawn(EntityType.WARDEN, new BlockPos(4, 1, 4));
        var suspect = helper.spawn(EntityType.COW, new BlockPos(6, 1, 4));
        var victim = helper.spawn(EntityType.PIG, new BlockPos(7, 1, 4));
        suspect.setCustomName(Component.literal("Noise source"));
        victim.setCustomName(Component.literal("Combat target"));
        var brain = warden.getBrain();
        var manager = warden.getAngerManagement();
        int threshold = AngerLevel.ANGRY.getMinimumAnger();
        int agitated = threshold - 1;
        manager.increaseAnger(suspect, agitated);
        BlockPos disturbance = helper.absolutePos(new BlockPos(8, 1, 6));
        brain.setMemory(MemoryModuleType.DISTURBANCE_LOCATION, disturbance);
        ServerPlayer viewer = viewer(helper, new BlockPos(4, 1, 3));

        MobView before = get(MobInspector.snapshot(viewer, 10, 8, null, null).mobs(), warden.getUUID());
        var listening = before.warden();
        helper.assertTrue(listening != null && listening.anger() == agitated && listening.angryThreshold() == threshold
                        && listening.state().equals("agitated") && listening.suspect() != null
                        && listening.suspect().name().equals("Noise source") && before.attackTarget() == null,
                "An agitated Warden should reveal its suspect before it commits to an attack");
        helper.assertTrue(new BlockPoint(disturbance.getX(), disturbance.getY(), disturbance.getZ())
                        .equals(listening.disturbance()),
                "The disturbance should be captured as its own remembered block");

        int attackAnger = threshold + 6;
        manager.increaseAnger(victim, attackAnger);
        manager.increaseAnger(suspect, 18);
        brain.setMemory(MemoryModuleType.ATTACK_TARGET, victim);
        BlockPos walkBlock = helper.absolutePos(new BlockPos(5, 1, 6));
        var walk = new WalkTarget(walkBlock, 1.0F, 0);
        brain.setMemory(MemoryModuleType.WALK_TARGET, walk);

        MobView after = get(MobInspector.snapshot(viewer, 10, 8, null, null).mobs(), warden.getUUID());
        var engaged = after.warden();
        helper.assertTrue(engaged.anger() == attackAnger && engaged.state().equals("angry")
                        && engaged.suspect().name().equals("Noise source")
                        && after.attackTarget() != null && after.attackTarget().name().equals("Combat target"),
                "Warden's active anger and combat target can differ from its leading suspect");
        helper.assertTrue(new BlockPoint(walkBlock.getX(), walkBlock.getY(), walkBlock.getZ()).equals(after.targetBlock())
                        && after.intent().equals("Remembered walk target"),
                "The same snapshot should retain the Warden's separate movement intent");
        helper.assertTrue(warden.getTarget() == victim && manager.getActiveAnger(victim) == attackAnger
                        && manager.getActiveEntity().orElseThrow() == suspect
                        && brain.getMemory(MemoryModuleType.WALK_TARGET).orElseThrow() == walk
                        && brain.getMemory(MemoryModuleType.DISTURBANCE_LOCATION).orElseThrow().equals(disturbance),
                "Inspection must leave combat memory, anger, movement memory and disturbance untouched");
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

    @GameTest(template = "empty")
    public static void unsupportedMobPlaceholderEncodes(GameTestHelper helper) {
        var cow = helper.spawn(net.minecraft.world.entity.EntityType.COW, new net.minecraft.core.BlockPos(2, 1, 2));
        var view = MobInspector.unsupportedView(cow);
        var snapshot = new dev.observatory.model.InspectionData.Snapshot(1, 1, "minecraft:overworld", "ok",
                "Live", java.util.List.of(view), java.util.List.of(), null);
        var buffer = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        dev.observatory.network.SnapshotCodec.write(buffer, snapshot);
        var decoded = dev.observatory.network.SnapshotCodec.read(buffer).mobs().getFirst();
        helper.assertTrue(decoded.id().equals(cow.getUUID()) && decoded.entityId() == cow.getId(),
                "The placeholder must keep the mob's identity for selection and highlighting");
        helper.assertTrue("minecraft:cow".equals(decoded.type()) && !decoded.notes().isEmpty(),
                "The placeholder must name the type and explain the missing details");
        helper.assertTrue(decoded.maxHealth() > 0, "Readable health should still be reported");
        helper.succeed();
    }
}
