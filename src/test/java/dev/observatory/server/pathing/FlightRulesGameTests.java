package dev.observatory.server.pathing;

import dev.observatory.Observatory;
import dev.observatory.bees.BeeRules;
import dev.observatory.flight.Airspace;
import dev.observatory.flight.FlightSearch;
import dev.observatory.flight.RandomTargets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.entity.ai.util.GoalUtils;
import net.minecraft.world.entity.ai.util.HoverRandomPos;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The bee model replays flight with its own copies of the engine's rules, so these tests hold
 * each copy to the engine's answer on the same blocks: cell costs ({@link FlyRules}), routes
 * ({@link FlightSearch}) and random flight targets ({@link RandomTargets}).
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FlightRulesGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger(FlightRulesGameTests.class);
    private static final int MARGIN = 3;

    @GameTest(template = "empty", skyAccess = true)
    public static void flightCostsMatchTheEngine(GameTestHelper helper) {
        whenMarginTicks(helper, () -> checkFlightCostsMatchTheEngine(helper));
    }

    private static void checkFlightCostsMatchTheEngine(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        List<BlockState> samples = samples();
        // Two blocks apart, so the air between samples sees their neighbour checks; every other row floats.
        for (int i = 0; i < samples.size(); i++) {
            int x = 1 + (i % 7) * 2, z = 1 + (i / 7) * 2;
            int y = (i / 7) % 2 == 0 ? 1 : 3;
            BlockState state = samples.get(i);
            helper.setBlock(x, y, z, state);
            if (state.getBlock() instanceof DoorBlock) {
                helper.setBlock(x, y + 1, z, state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            }
            if (state.getBlock() instanceof CocoaBlock) {
                helper.setBlock(x + 1, y, z, Blocks.JUNGLE_LOG);
            }
        }
        Bee bee = helper.spawn(EntityType.BEE, new BlockPos(14, 6, 14));
        bee.setNoAi(true);

        Airspace airspace = airspace(helper, bee, 0, 0, 0, 15, 7, 15);
        BlockPos min = helper.absolutePos(BlockPos.ZERO);
        var region = new PathNavigationRegion(helper.getLevel(), min.offset(-MARGIN, -MARGIN, -MARGIN),
                min.offset(15 + MARGIN, 7 + MARGIN, 15 + MARGIN));
        var evaluator = (FlyNodeEvaluator) bee.getNavigation().getNodeEvaluator();
        var differences = new ArrayList<String>();
        evaluator.prepare(region, bee);
        try {
            var context = new PathfindingContext(region, bee);
            for (int x = 0; x < 16; x++) {
                for (int y = 1; y <= 6; y++) {
                    for (int z = 0; z < 16; z++) {
                        BlockPos at = helper.absolutePos(new BlockPos(x, y, z));
                        PathType body = evaluator.getPathTypeOfMob(context, at.getX(), at.getY(), at.getZ(), bee);
                        float malus = bee.getPathfindingMalus(body);
                        float expected = malus < 0 ? -1 : malus;
                        int index = airspace.index(at.getX(), at.getY(), at.getZ());
                        float ours = airspace.malusAt(index);
                        boolean walkable = (airspace.flagsAt(index) & Airspace.WALKABLE) != 0;
                        boolean targetMalus = (airspace.flagsAt(index) & Airspace.TARGET_MALUS) != 0;
                        if (ours != expected || walkable != (body == PathType.WALKABLE)
                                || targetMalus != GoalUtils.hasMalus(bee, at)) {
                            differences.add(x + " " + y + " " + z + " " + helper.getBlockState(new BlockPos(x, y, z))
                                    + ": cost " + ours + " vs " + expected + " (" + body + "), walkable " + walkable
                                    + ", target malus " + targetMalus);
                        }
                    }
                }
            }
        } finally {
            evaluator.done();
        }
        helper.assertTrue(differences.isEmpty(), differences.size() + " flight costs differ from the engine: "
                + differences.subList(0, Math.min(6, differences.size())));
        helper.succeed();
    }

    /**
     * Routes around a wall inside a closed glass room, from short detours to long ones. A long
     * detour can defeat the engine's search: a node's walked distance is overwritten before the
     * comparison that would keep the shorter one, so open air inflates it past the follow range.
     * The copy must fail exactly where the engine fails.
     */
    @GameTest(template = "empty", skyAccess = true)
    public static void routesMatchTheEngine(GameTestHelper helper) {
        whenMarginTicks(helper, () -> checkRoutesMatchTheEngine(helper));
    }

    private static void checkRoutesMatchTheEngine(GameTestHelper helper) {
        room(helper);
        Bee bee = helper.spawn(EntityType.BEE, new BlockPos(4, 2, 3));
        bee.setNoAi(true);
        BlockPos start = bee.blockPosition();
        var differences = new ArrayList<String>();
        int reached = 0, failed = 0;
        for (int wallEnd : new int[] {0, 3, 6, 9, 12, 13}) {
            for (int z = 1; z <= 14; z++) {
                for (int y = 1; y <= 6; y++) helper.setBlock(8, y, z, z <= wallEnd ? Blocks.STONE : Blocks.AIR);
            }
            Airspace airspace = airspace(helper, bee, 0, 0, 0, 15, 7, 15);
            var search = new FlightSearch(airspace);
            for (int accuracy : new int[] {1, 2}) {
                for (BlockPos relative : List.of(new BlockPos(12, 2, 3), new BlockPos(12, 5, 12), new BlockPos(2, 6, 13))) {
                    BlockPos target = helper.absolutePos(relative);
                    Path engine = bee.getNavigation().createPath(target, accuracy);
                    var ours = search.find(start.getX(), start.getY(), start.getZ(), target.getX(), target.getY(),
                            target.getZ(), accuracy, BeeRules.MAX_VISITED_NODES, BeeRules.FOLLOW_RANGE);
                    String difference = compare(engine, ours);
                    if (difference != null) differences.add("wall to z " + wallEnd + ", to " + relative.toShortString()
                            + " within " + accuracy + ": " + difference);
                    if (engine != null && engine.canReach()) reached++;
                    else failed++;
                }
            }
        }
        helper.assertTrue(differences.isEmpty(), differences.size() + " routes differ from the engine: "
                + differences.subList(0, Math.min(4, differences.size())));
        helper.assertTrue(reached > 0, "Some routes must reach their target; " + failed + " failed");
        LOGGER.info("Observatory flight parity: {} routes reached, {} fell short, all as the engine", reached, failed);
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void hoverTargetsMatchTheEngine(GameTestHelper helper) {
        whenMarginTicks(helper, () -> checkHoverTargetsMatchTheEngine(helper));
    }

    private static void checkHoverTargetsMatchTheEngine(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.GRASS_BLOCK);
        for (int y = 1; y <= 4; y++) helper.setBlock(3, y, 11, Blocks.STONE);
        for (int x = 10; x <= 13; x++) for (int z = 2; z <= 5; z++) helper.setBlock(x, 0, z, Blocks.WATER);
        helper.setBlock(5, 1, 5, Blocks.CACTUS);
        helper.setBlock(6, 0, 5, Blocks.SAND);
        helper.setBlock(5, 0, 5, Blocks.SAND);
        helper.setBlock(9, 1, 12, Blocks.SWEET_BERRY_BUSH);
        helper.setBlock(12, 3, 12, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
        Bee bee = helper.spawn(EntityType.BEE, new Vec3(8.5, 3.0, 8.5));
        bee.setNoAi(true);
        // Targets land within 8 blocks of the bee; the margin covers the cells their checks read.
        Airspace airspace = airspace(helper, bee, 0, -10, 0, 15, 20, 15);
        var targets = new RandomTargets(airspace, Mth::atan2);
        var mover = new Mover(bee);
        var differences = new ArrayList<String>();
        int found = 0;
        for (int seed = 0; seed < 300; seed++) {
            double angle = seed * 0.7;
            double dirX = Math.cos(angle), dirZ = Math.sin(angle);
            bee.getRandom().setSeed(seed);
            Vec3 engine = HoverRandomPos.getPos(bee, 8, 7, dirX, dirZ, (float) (Math.PI / 2), 3, 1);
            var random = RandomSource.create(seed);
            RandomTargets.Cell ours = targets.hover(new Rng(random), mover, 8, 7, dirX, dirZ, (float) (Math.PI / 2), 3, 1);
            BlockPos engineCell = engine == null ? null : BlockPos.containing(engine);
            BlockPos ourCell = ours == null ? null : new BlockPos(ours.x(), ours.y(), ours.z());
            if (!java.util.Objects.equals(engineCell, ourCell)) {
                differences.add("seed " + seed + ": " + ourCell + " vs " + engineCell);
            }
            if (engineCell != null) found++;
        }
        helper.assertTrue(differences.isEmpty(), differences.size() + " hover targets differ from the engine: "
                + differences.subList(0, Math.min(6, differences.size())));
        helper.assertTrue(found > 100, "Most draws should find a target, found " + found);
        helper.succeed();
    }

    /**
     * Runs a test once every chunk within the margin of the test area ticks entities, as the
     * capture requires. The runner loads only the area's own chunks, so the margin crosses into
     * an unloaded chunk whenever the area starts on a chunk edge, which depends on how many
     * tests there are. Chunks forced here are released afterwards.
     */
    private static void whenMarginTicks(GameTestHelper helper, Runnable body) {
        ServerLevel level = helper.getLevel();
        BlockPos min = helper.absolutePos(BlockPos.ZERO).offset(-MARGIN, 0, -MARGIN);
        BlockPos max = helper.absolutePos(new BlockPos(15, 0, 15)).offset(MARGIN, 0, MARGIN);
        var chunks = new ArrayList<ChunkPos>();
        var forced = new ArrayList<ChunkPos>();
        for (int cx = min.getX() >> 4; cx <= max.getX() >> 4; cx++) {
            for (int cz = min.getZ() >> 4; cz <= max.getZ() >> 4; cz++) {
                chunks.add(new ChunkPos(cx, cz));
                if (level.setChunkForced(cx, cz, true)) forced.add(new ChunkPos(cx, cz));
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (ChunkPos chunk : chunks) {
                        helper.assertTrue(level.isPositionEntityTicking(chunk.getWorldPosition()), "Chunk " + chunk + " ticks");
                    }
                })
                .thenExecute(() -> {
                    try {
                        body.run();
                    } finally {
                        for (ChunkPos chunk : forced) level.setChunkForced(chunk.x, chunk.z, false);
                    }
                });
    }

    /** Captures a box given relative to the test, with a margin, and builds the bee's airspace. */
    static Airspace airspace(GameTestHelper helper, Bee bee, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        BlockPos min = helper.absolutePos(new BlockPos(minX, minY, minZ)).offset(-MARGIN, -MARGIN, -MARGIN);
        BlockPos max = helper.absolutePos(new BlockPos(maxX, maxY, maxZ)).offset(MARGIN, MARGIN, MARGIN);
        var terrain = new LoadedTerrain(helper.getLevel());
        var capture = new AirspaceCapture(terrain, min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ(),
                (level, pos, state) -> 0);
        capture.advance(Long.MAX_VALUE);
        helper.assertTrue(capture.complete(), "Capture finished");
        helper.assertTrue(capture.unknownChunks() == 0, "The test area is loaded and ticking");
        float[] malus = new float[PathType.values().length];
        for (PathType type : PathType.values()) malus[type.ordinal()] = bee.getPathfindingMalus(type);
        Airspace airspace = FlyRules.airspace(capture, new FlyRules.Profile(malus, false, true), () -> false);
        helper.assertTrue(airspace != null, "Airspace built");
        return airspace;
    }

    private static String compare(Path engine, FlightSearch.FlightPath ours) {
        if (engine == null || ours == null) {
            return engine == null && ours == null ? null : "engine " + engine + ", ours " + (ours == null ? "none" : ours.size() + " nodes");
        }
        if (engine.canReach() != ours.reached()) return "reached " + ours.reached() + " vs " + engine.canReach();
        if (engine.getNodeCount() != ours.size()) return ours.size() + " nodes vs " + engine.getNodeCount();
        for (int index = 0; index < ours.size(); index++) {
            Node node = engine.getNode(index);
            if (node.x != ours.x(index) || node.y != ours.y(index) || node.z != ours.z(index)) {
                return "node " + index + " at " + ours.x(index) + " " + ours.y(index) + " " + ours.z(index)
                        + " vs " + node.x + " " + node.y + " " + node.z;
            }
        }
        return null;
    }

    /** A closed glass room filling the template, so no route leaves the captured blocks. */
    private static void room(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                helper.setBlock(x, 7, z, Blocks.GLASS);
                if (x == 0 || x == 15 || z == 0 || z == 15) {
                    for (int y = 1; y <= 6; y++) helper.setBlock(x, y, z, Blocks.GLASS);
                }
            }
        }
    }

    private static List<BlockState> samples() {
        var gate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.NORTH);
        var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
        return List.of(
                Blocks.RAIL.defaultBlockState(),
                Blocks.OAK_FENCE.defaultBlockState(),
                Blocks.COBBLESTONE_WALL.defaultBlockState(),
                gate,
                gate.setValue(FenceGateBlock.OPEN, true),
                door,
                door.setValue(DoorBlock.OPEN, true),
                Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true),
                Blocks.WATER.defaultBlockState(),
                Blocks.LAVA.defaultBlockState(),
                Blocks.CAMPFIRE.defaultBlockState(),
                Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false),
                Blocks.CACTUS.defaultBlockState(),
                Blocks.POWDER_SNOW.defaultBlockState(),
                Blocks.HONEY_BLOCK.defaultBlockState(),
                Blocks.OAK_TRAPDOOR.defaultBlockState(),
                Blocks.WHITE_CARPET.defaultBlockState(),
                Blocks.MAGMA_BLOCK.defaultBlockState(),
                Blocks.STONE_SLAB.defaultBlockState(),
                Blocks.WITHER_ROSE.defaultBlockState(),
                Blocks.POPPY.defaultBlockState(),
                Blocks.COBWEB.defaultBlockState(),
                Blocks.COCOA.defaultBlockState().setValue(CocoaBlock.FACING, Direction.EAST),
                Blocks.BEEHIVE.defaultBlockState(),
                Blocks.SWEET_BERRY_BUSH.defaultBlockState(),
                Blocks.GLASS.defaultBlockState(),
                Blocks.SCAFFOLDING.defaultBlockState(),
                Blocks.STONE.defaultBlockState());
    }

    private record Mover(Bee bee) implements RandomTargets.Mover {
        @Override public double x() { return bee.getX(); }
        @Override public double y() { return bee.getY(); }
        @Override public double z() { return bee.getZ(); }
        @Override public boolean stableDestination(Airspace space, int x, int y, int z) {
            return BeeRules.stableDestination(space, x, y, z);
        }
        @Override public double walkTargetValue(Airspace space, int x, int y, int z) {
            return BeeRules.walkTargetValue(space, x, y, z);
        }
    }

    private record Rng(RandomSource random) implements RandomTargets.Rng {
        @Override public int nextInt(int bound) { return random.nextInt(bound); }
        @Override public float nextFloat() { return random.nextFloat(); }
        @Override public double nextDouble() { return random.nextDouble(); }
    }
}
