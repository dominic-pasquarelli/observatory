package dev.observatory.server.pathing;

import dev.observatory.Observatory;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * {@link WalkRules} computes block path types itself to stay out of the server's shared cache.
 * This keeps that copy honest against the engine's own answer, neighbor checks included.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WalkRulesGameTests {
    private record Sample(BlockState state, Block ground) {}

    @GameTest(template = "empty", skyAccess = true)
    public static void blockPathTypesMatchTheEngine(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        List<Sample> samples = samples();
        // Two blocks apart, so the cells between samples see their neighbor checks.
        for (int i = 0; i < samples.size(); i++) {
            int x = 1 + (i % 7) * 2, z = 1 + (i / 7) * 2;
            Sample sample = samples.get(i);
            helper.setBlock(x, 0, z, sample.ground());
            helper.setBlock(x, 1, z, sample.state());
            if (sample.state().getBlock() instanceof DoorBlock) {
                helper.setBlock(x, 2, z, sample.state().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            }
        }
        var cow = helper.spawn(EntityType.COW, new BlockPos(14, 1, 14));
        cow.setNoAi(true);

        var terrain = new LoadedTerrain(helper.getLevel());
        var context = new PathfindingContext(helper.getLevel(), cow);
        var differences = new ArrayList<String>();
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z < 16; z++) {
                    BlockPos at = helper.absolutePos(new BlockPos(x, y, z));
                    PathType ours = WalkRules.blockType(terrain, at.getX(), at.getY(), at.getZ());
                    PathType engine = WalkNodeEvaluator.getPathTypeStatic(context, at.mutable());
                    if (ours != engine) differences.add(x + " " + y + " " + z + ": " + ours + " vs " + engine);
                }
            }
        }
        terrain.release();
        helper.assertTrue(differences.isEmpty(), "Path types differ from the engine: "
                + differences.subList(0, Math.min(6, differences.size())));
        helper.succeed();
    }

    private static List<Sample> samples() {
        var stone = Blocks.STONE;
        var gate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.NORTH);
        var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
        return List.of(
                new Sample(Blocks.RAIL.defaultBlockState(), stone),
                new Sample(Blocks.POWERED_RAIL.defaultBlockState(), stone),
                new Sample(Blocks.OAK_FENCE.defaultBlockState(), stone),
                new Sample(Blocks.COBBLESTONE_WALL.defaultBlockState(), stone),
                new Sample(gate, stone),
                new Sample(gate.setValue(FenceGateBlock.OPEN, true), stone),
                new Sample(door, stone),
                new Sample(door.setValue(DoorBlock.OPEN, true), stone),
                new Sample(Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH), stone),
                new Sample(Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true), stone),
                new Sample(Blocks.WATER.defaultBlockState(), stone),
                new Sample(Blocks.LAVA.defaultBlockState(), stone),
                new Sample(Blocks.CAMPFIRE.defaultBlockState(), stone),
                new Sample(Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false), stone),
                new Sample(Blocks.SWEET_BERRY_BUSH.defaultBlockState(), Blocks.GRASS_BLOCK),
                new Sample(Blocks.CACTUS.defaultBlockState(), Blocks.SAND),
                new Sample(Blocks.POWDER_SNOW.defaultBlockState(), stone),
                new Sample(Blocks.HONEY_BLOCK.defaultBlockState(), stone),
                new Sample(Blocks.OAK_TRAPDOOR.defaultBlockState(), stone),
                new Sample(Blocks.WHITE_CARPET.defaultBlockState(), stone),
                new Sample(Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3), stone),
                new Sample(Blocks.FIRE.defaultBlockState(), Blocks.NETHERRACK),
                new Sample(Blocks.MAGMA_BLOCK.defaultBlockState(), stone),
                new Sample(Blocks.STONE_SLAB.defaultBlockState(), stone),
                new Sample(Blocks.OAK_STAIRS.defaultBlockState(), stone),
                new Sample(Blocks.WITHER_ROSE.defaultBlockState(), Blocks.GRASS_BLOCK),
                new Sample(Blocks.SCAFFOLDING.defaultBlockState(), stone),
                new Sample(Blocks.COBWEB.defaultBlockState(), stone));
    }
}
