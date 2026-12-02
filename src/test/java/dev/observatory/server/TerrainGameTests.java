package dev.observatory.server;

import dev.observatory.model.InspectionData.AreaScan;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class TerrainGameTests {
    @GameTest(template = "empty")
    public static void closedPenComparedWithOpenGate(GameTestHelper helper) {
        for (int x = 3; x <= 13; x++) {
            for (int z = 3; z <= 13; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        }
        for (int edge = 5; edge <= 9; edge++) {
            helper.setBlock(5, 1, edge, Blocks.OAK_FENCE);
            helper.setBlock(9, 1, edge, Blocks.OAK_FENCE);
            helper.setBlock(edge, 1, 5, Blocks.OAK_FENCE);
            helper.setBlock(edge, 1, 9, Blocks.OAK_FENCE);
        }
        BlockPos gate = new BlockPos(9, 1, 7);
        helper.setBlock(gate, Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(FenceGateBlock.FACING, Direction.EAST));
        var cow = helper.spawn(EntityType.COW, new BlockPos(7, 1, 7));
        cow.setNoAi(true);
        cow.setOnGround(true);
        var level = helper.getLevel();
        var position = cow.position();
        var originalPath = cow.getNavigation().getPath();
        BlockPos origin = cow.blockPosition();
        BlockPos outside = helper.absolutePos(new BlockPos(10, 1, 7));
        BlockPos gatePosition = helper.absolutePos(gate);

        var current = finish(helper, new GeometryScan(level, cow, 5, origin, 16));
        helper.assertTrue(has(current, gatePosition, 1), "Closed gate must stop the current route");
        helper.assertTrue(!has(current, outside, 0), "Cow must remain inside the current pen estimate");

        var comparison = finish(helper, new GeometryScan(level, cow, 5, origin, 16, true));
        helper.assertTrue(comparison.comparisonAvailable(), "A fully sampled pen must report a gate comparison");
        helper.assertTrue(comparison.connected() == current.connected(),
                "Comparison must retain the current pen area");
        helper.assertTrue(comparison.additional() > 0 && comparison.gates() == 1,
                "Opening the gate should expose an additional area through one gate");
        helper.assertTrue(has(comparison, outside, 3),
                "Ground outside the gate must be distinguished from current access");
        helper.assertTrue(!level.getBlockState(gatePosition).getValue(FenceGateBlock.OPEN),
                "Open-gate preview must leave the world gate closed");
        helper.assertTrue(cow.position().equals(position) && cow.getNavigation().getPath() == originalPath,
                "Preview must preserve the cow's position and navigation");
        cow.setOnGround(false);
        var airborne = finish(helper, new GeometryScan(level, cow, 5, origin, 16, true));
        helper.assertTrue(!airborne.comparisonAvailable(),
                "An ungrounded starting position must report unavailable rather than zero access");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void loweredPathConnectsAcrossDeepCut(GameTestHelper helper) {
        // Isolated elevated surfaces make the route independent of world generation.
        for (int x = 4; x <= 12; x++) {
            for (int z = 6; z <= 10; z++) {
                if (x != 8) helper.setBlock(x, 4, z, Blocks.STONE);
            }
        }
        helper.setBlock(8, 2, 7, Blocks.STONE);
        helper.setBlock(8, 4, 8, Blocks.DIRT_PATH);
        var sheep = helper.spawn(EntityType.SHEEP, new BlockPos(7, 5, 8));
        sheep.setNoAi(true);
        sheep.setOnGround(true);
        BlockPos origin = sheep.blockPosition();

        var scan = finish(helper, new GeometryScan(helper.getLevel(), sheep, 5, origin, 16));
        helper.assertTrue(has(scan, helper.absolutePos(new BlockPos(8, 5, 8)), 0),
                "The slightly lowered dirt path should bridge the cut");
        helper.assertTrue(has(scan, helper.absolutePos(new BlockPos(9, 5, 8)), 0),
                "Ground across the dirt path should be connected");
        helper.assertTrue(has(scan, helper.absolutePos(new BlockPos(8, 5, 7)), 1),
                "The deep cut alongside the route should stop the estimate at its edge");
        helper.assertTrue(!has(scan, helper.absolutePos(new BlockPos(8, 3, 7)), 0),
                "A deeper drop must remain outside the one-block movement model");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void failingModdedCollisionStaysLocalAndUnknown(GameTestHelper helper) {
        for (int x = 3; x <= 11; x++) {
            for (int z = 3; z <= 11; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        }
        // Stand in for a modded block whose collision hook needs a live Level and throws.
        BlockPos broken = new BlockPos(9, 0, 7);
        helper.setBlock(broken, Blocks.LODESTONE);
        GeometryScan.ShapeReader failing = (state, view, pos) -> {
            if (state.is(Blocks.LODESTONE)) throw new IllegalStateException("fixture collision failure");
            return GeometryScan.WORLD_SHAPES.read(state, view, pos);
        };
        var cow = helper.spawn(EntityType.COW, new BlockPos(6, 1, 7));
        cow.setNoAi(true);
        cow.setOnGround(true);
        var level = helper.getLevel();
        BlockPos brokenAbsolute = helper.absolutePos(broken);
        var before = level.getBlockState(brokenAbsolute);

        ScanFailures.reset();
        var scan = finish(helper, new GeometryScan(level, cow, 6, cow.blockPosition(), 16, false, failing));
        helper.assertTrue(has(scan, helper.absolutePos(new BlockPos(9, 1, 7)), 2),
                "Standing space over the failing block must be unknown, not open or blocked");
        helper.assertTrue(has(scan, helper.absolutePos(new BlockPos(6, 1, 5)), 0),
                "Ordinary terrain beside the failing block must still be estimated");
        helper.assertTrue(scan.note().contains("minecraft:lodestone"),
                "The note should name the block that couldn't be read: " + scan.note());
        helper.assertTrue(scan.note().length() <= dev.observatory.model.InspectionLimits.MAX_TEXT,
                "The note must stay within the protocol text limit");
        helper.assertTrue(level.getBlockState(brokenAbsolute) == before,
                "Inspection must leave the failing block unchanged");
        helper.succeed();
    }

    private static AreaScan finish(GameTestHelper helper, GeometryScan scan) {
        for (int batch = 0; batch < 128 && !scan.complete(); batch++) {
            scan.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        helper.assertTrue(scan.complete(), "The bounded fixture scan should finish");
        return scan.snapshot();
    }

    private static boolean has(AreaScan scan, BlockPos pos, int status) {
        return scan.tiles().stream().anyMatch(tile -> tile.x() == pos.getX()
                && tile.y() == pos.getY() && tile.z() == pos.getZ() && tile.status() == status);
    }
}
