package dev.observatory.server.pathing;

import dev.observatory.Observatory;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The village check plans villager routes with {@link WalkSearch}, its own copy of the engine's
 * path search. This holds the copy to the engine's answer node by node: around a wall with a
 * door, up stairs and a slab, past a pool, a fenced pen and damaging plants, with a door the
 * villager can open and one it can't, and with a follow range short enough that the search's
 * range limits cut routes off inside the test area.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WalkSearchGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger(WalkSearchGameTests.class);
    private static final int GROUND = 2;
    private static final List<BlockPos> STARTS = List.of(
            new BlockPos(1, GROUND, 8), new BlockPos(6, GROUND, 1), new BlockPos(12, GROUND + 1, 4),
            new BlockPos(14, GROUND, 10));
    // Ground, the top of a solid block, a stair, open air above the pool, inside the pen and across the wall.
    private static final List<BlockPos> TARGETS = List.of(
            new BlockPos(1, GROUND, 14), new BlockPos(14, GROUND, 14), new BlockPos(14, GROUND, 1),
            new BlockPos(12, GROUND + 1, 4), new BlockPos(12, GROUND, 4), new BlockPos(10, GROUND, 4),
            new BlockPos(3, 6, 3), new BlockPos(3, GROUND, 14), new BlockPos(14, 7, 14), new BlockPos(7, GROUND, 15),
            new BlockPos(6, GROUND, 1));

    @GameTest(template = "empty", skyAccess = true)
    public static void villagerRoutesMatchTheEngine(GameTestHelper helper) {
        arena(helper);
        Villager villager = helper.spawn(EntityType.VILLAGER, STARTS.get(0));
        villager.setNoAi(true);
        var differences = new ArrayList<String>();
        int reached = 0, failed = 0;
        String[] scenarios = {"wooden door", "iron door", "follow range 9"};
        for (int scenario = 0; scenario < scenarios.length; scenario++) {
            if (scenario == 1) door(helper, Blocks.IRON_DOOR);
            if (scenario == 2) {
                door(helper, Blocks.OAK_DOOR);
                villager.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(9);
            }
            place(helper, villager, STARTS.get(0));
            var terrain = new LoadedTerrain(helper.getLevel());
            WalkRules rules = WalkRules.of(villager, terrain);
            helper.assertTrue(rules != null, "Villagers walk by vanilla ground rules");
            for (BlockPos start : STARTS) {
                place(helper, villager, start);
                BlockPos at = helper.absolutePos(start);
                for (int accuracy : new int[] {0, 1}) {
                    for (BlockPos relative : TARGETS) {
                        BlockPos target = helper.absolutePos(relative);
                        Path engine = villager.getNavigation().createPath(target, accuracy);
                        float range = WalkSearch.range(villager);
                        int budget = WalkSearch.budget(villager);
                        String where = scenarios[scenario] + ", " + start.toShortString() + " to " + relative.toShortString()
                                + " within " + accuracy;
                        String difference = compare(engine, WalkSearch.fromMob(rules, target, range, accuracy, budget));
                        if (difference != null) differences.add(where + ", from the villager: " + difference);
                        difference = compare(engine, WalkSearch.from(rules, at, target, range, accuracy, budget));
                        if (difference != null) differences.add(where + ", from a position: " + difference);
                        if (engine != null && engine.canReach()) reached++;
                        else failed++;
                    }
                }
            }
            terrain.release();
        }
        helper.assertTrue(differences.isEmpty(), differences.size() + " routes differ from the engine: "
                + differences.subList(0, Math.min(4, differences.size())));
        helper.assertTrue(reached > 0 && failed > 0, "Routes must both reach and fall short: " + reached + " reached, "
                + failed + " fell short");
        LOGGER.info("Observatory walk parity: {} routes reached, {} fell short, all as the engine", reached, failed);
        helper.succeed();
    }

    @Nullable
    private static String compare(@Nullable Path engine, @Nullable WalkSearch.Route ours) {
        if (engine == null || ours == null) {
            return engine == null && ours == null ? null
                    : "engine " + (engine == null ? "found none" : "found a path") + ", ours " + (ours == null ? "found none" : "found a route");
        }
        if (engine.canReach() != ours.reached()) return "reached " + ours.reached() + " vs " + engine.canReach();
        if (!engine.getTarget().equals(ours.target())) {
            return "target " + ours.target().toShortString() + " vs " + engine.getTarget().toShortString();
        }
        var nodes = new ArrayList<BlockPos>();
        for (int i = 0; i < engine.getNodeCount(); i++) nodes.add(engine.getNode(i).asBlockPos());
        if (!nodes.equals(ours.nodes())) {
            return ours.nodes().size() + " nodes ending " + ours.end().toShortString() + " vs " + nodes.size()
                    + " ending " + (nodes.isEmpty() ? "nowhere" : nodes.get(nodes.size() - 1).toShortString());
        }
        return null;
    }

    /** Stands the villager on a block, on the ground, as a walking villager would be. */
    private static void place(GameTestHelper helper, Villager villager, BlockPos relative) {
        BlockPos at = helper.absolutePos(relative);
        villager.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        villager.setOnGround(true);
    }

    /**
     * Two layers of stone with a pool in the top one; a wall across the area with one door; a
     * platform reached by a stair or a slab; a fenced pen; a cactus and a berry bush.
     */
    private static void arena(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                boolean pool = x >= 2 && x <= 4 && z >= 2 && z <= 4;
                helper.setBlock(x, 1, z, pool ? Blocks.WATER : Blocks.STONE);
            }
        }
        for (int z = 0; z < 16; z++) {
            for (int y = GROUND; y <= GROUND + 1; y++) helper.setBlock(8, y, z, Blocks.COBBLESTONE);
        }
        door(helper, Blocks.OAK_DOOR);
        for (int x = 11; x <= 14; x++) for (int z = 2; z <= 6; z++) helper.setBlock(x, GROUND, z, Blocks.STONE);
        helper.setBlock(10, GROUND, 4, Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
        helper.setBlock(10, GROUND, 6, Blocks.OAK_SLAB);
        for (int x = 2; x <= 5; x++) helper.setBlock(x, GROUND, 12, Blocks.OAK_FENCE);
        for (int z = 13; z <= 15; z++) {
            helper.setBlock(2, GROUND, z, Blocks.OAK_FENCE);
            helper.setBlock(5, GROUND, z, Blocks.OAK_FENCE);
        }
        helper.setBlock(12, 1, 12, Blocks.SAND);
        helper.setBlock(12, GROUND, 12, Blocks.CACTUS);
        helper.setBlock(13, 1, 13, Blocks.GRASS_BLOCK);
        helper.setBlock(13, GROUND, 13, Blocks.SWEET_BERRY_BUSH);
        helper.setBlock(6, GROUND, 6, Blocks.WHITE_CARPET);
    }

    private static void door(GameTestHelper helper, Block door) {
        var lower = door.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
        helper.setBlock(8, GROUND, 11, lower);
        helper.setBlock(8, GROUND + 1, 11, lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }
}
