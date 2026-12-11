package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * A bee check end to end on a real hive: it must leave the hive, its bees and the world exactly
 * as they were, then finish on the background thread with a result that keeps what is there now
 * apart from the model.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ApiaryGameTests {
    private static final BlockPos HIVE = new BlockPos(7, 1, 7);

    @GameTest(template = "empty", skyAccess = true, timeoutTicks = 1200)
    public static void beeCheckChangesNothingAndFinishes(GameTestHelper helper) {
        meadow(helper);
        helper.setBlock(3, 1, 11, Blocks.WITHER_ROSE);
        var level = helper.getLevel();
        BeehiveBlockEntity hive = hive(helper, 3);
        hive.storeBee(BeehiveBlockEntity.Occupant.create(0));
        hive.storeBee(BeehiveBlockEntity.Occupant.create(0));
        BlockPos hivePos = helper.absolutePos(HIVE);
        Bee bee = helper.spawn(EntityType.BEE, new BlockPos(10, 3, 10));
        bee.setNoAi(true);
        bee.setHivePos(hivePos);
        bee.setSavedFlowerPos(helper.absolutePos(new BlockPos(12, 1, 4)));

        CompoundTag hiveBefore = hive.saveWithoutMetadata(level.registryAccess());
        BlockState stateBefore = level.getBlockState(hivePos);
        CompoundTag beeBefore = bee.saveWithoutId(new CompoundTag());
        Path pathBefore = bee.getNavigation().getPath();
        long dayTime = level.getDayTime();
        int chunks = level.getChunkSource().getLoadedChunksCount();

        var scan = new ApiaryScan(level, hivePos, 16, false);
        scan.advance(Long.MAX_VALUE);

        // Same tick: nothing has ticked since the readings above, so any difference is the check's.
        helper.assertTrue(hive.saveWithoutMetadata(level.registryAccess()).equals(hiveBefore),
                "The hive's bees, honey and saved flower are unchanged");
        helper.assertTrue(level.getBlockState(hivePos) == stateBefore, "The hive block is unchanged");
        helper.assertTrue(bee.saveWithoutId(new CompoundTag()).equals(beeBefore), "The loaded bee is unchanged");
        helper.assertTrue(bee.getNavigation().getPath() == pathBefore, "The bee's navigation is untouched");
        helper.assertTrue(level.getDayTime() == dayTime, "Time is unchanged");
        helper.assertTrue(level.getChunkSource().getLoadedChunksCount() == chunks, "No chunk was loaded");
        helper.assertTrue(scan.snapshot().status() == Status.SIMULATING, "The model runs off the server thread");

        helper.succeedWhen(() -> {
            helper.assertTrue(scan.complete(), "Model still running");
            View view = scan.snapshot();
            helper.assertTrue(view.status() == Status.READY, "Finished as " + view.status() + ": " + view.note());
            ApiaryData.Hive clicked = view.hives().getFirst();
            helper.assertTrue(clicked.has(ApiaryData.HIVE_CLICKED) && clicked.inside() == 2 && clicked.outside() == 1
                    && clicked.honey() == 3 && !clicked.has(ApiaryData.HIVE_FRONT_BLOCKED),
                    "Reads the hive as it is: " + clicked);
            helper.assertTrue(view.bees().size() == 1 && view.bees().getFirst().hive() == 0, "Links the bee to its hive");
            helper.assertTrue(view.stats().runs() >= 2 && view.stats().bees() == 3, "Models the three bees: " + view.stats());
            helper.assertTrue(view.reachCells() > 0, "Air in front of the hive is reachable");
            helper.assertTrue(view.markers().stream().anyMatch(marker -> marker.kind() == MarkerKind.WITHER_ROSE),
                    "The reachable wither rose is marked");
            helper.assertTrue(view.findings().stream().anyMatch(finding -> !finding.modelled()
                    && finding.text().contains("wither rose")), "And reported as seen now");
            helper.assertTrue(view.findings().stream().anyMatch(ApiaryData.Finding::modelled), "The model reports too");
        });
    }

    @GameTest(template = "empty", skyAccess = true, timeoutTicks = 1200)
    public static void aBlockedFrontKeepsEveryBeeInside(GameTestHelper helper) {
        meadow(helper);
        hive(helper, 0);
        helper.setBlock(HIVE.south(), Blocks.STONE);
        var level = helper.getLevel();
        var notAHive = new ApiaryScan(level, helper.absolutePos(new BlockPos(2, 0, 2)), 16, false);
        helper.assertTrue(notAHive.complete() && notAHive.snapshot().status() == Status.UNKNOWN,
                "A block that isn't a hive is refused at once");

        var scan = new ApiaryScan(level, helper.absolutePos(HIVE), 8, true);
        scan.advance(Long.MAX_VALUE);
        helper.succeedWhen(() -> {
            helper.assertTrue(scan.complete(), "Model still running");
            View view = scan.snapshot();
            helper.assertTrue(view.status() == Status.READY, "Finished as " + view.status() + ": " + view.note());
            helper.assertTrue(view.hives().getFirst().has(ApiaryData.HIVE_FRONT_BLOCKED), "The blocked front is seen");
            helper.assertTrue(view.findings().stream().anyMatch(finding -> !finding.modelled()
                    && finding.text().contains("is blocked")), "And reported");
            helper.assertTrue(view.reachCells() == 0, "No airspace is reachable from a blocked front");
            var stats = view.stats();
            helper.assertTrue(stats.bees() == 3 && stats.home() == stats.runs() * 3 && stats.died() == 0,
                    "Full hives model three bees that never get out: " + stats);
        });
    }

    private static void meadow(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.GRASS_BLOCK);
        helper.setBlock(12, 1, 4, Blocks.POPPY);
        helper.setBlock(4, 1, 12, Blocks.DANDELION);
        helper.setBlock(11, 1, 11, Blocks.CORNFLOWER);
    }

    private static BeehiveBlockEntity hive(GameTestHelper helper, int honey) {
        helper.setBlock(HIVE, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.FACING, Direction.SOUTH)
                .setValue(BeehiveBlock.HONEY_LEVEL, honey));
        return (BeehiveBlockEntity) helper.getBlockEntity(HIVE);
    }
}
