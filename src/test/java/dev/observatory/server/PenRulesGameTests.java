package dev.observatory.server;

import static dev.observatory.server.PenFixtures.finish;
import static dev.observatory.server.PenFixtures.floor;
import static dev.observatory.server.PenFixtures.relative;
import static dev.observatory.server.PenFixtures.ring;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.EnclosureCheck;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.RouteStep;
import dev.observatory.model.InspectionData.WeakSpot;
import it.unimi.dsi.fastutil.HashCommon;
import java.lang.reflect.Field;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Pens judged by walking rules: what each edge stops, which species walk out and how, and that
 * probing leaves the server's own pathfinding state alone. Pens span x and z 4 to 10; the anchor
 * is a fence post on the west side, clicked from inside.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PenRulesGameTests {
    private static final BlockPos WEST_POST = new BlockPos(4, 1, 7);
    private static final int RADIUS = 6;

    @GameTest(template = "empty", skyAccess = true)
    public static void railEdgeHoldsOnlyWanderingAnimals(GameTestHelper helper) {
        floor(helper);
        ring(helper, 4, 10, 4, 10, Blocks.OAK_FENCE);
        for (int z = 5; z <= 9; z++) helper.setBlock(10, 1, z, Blocks.RAIL);
        still(helper.spawn(EntityType.COW, new BlockPos(7, 1, 7)));

        var view = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.CLOSED_TO_WANDERING,
                "Rails stop a cow's path choice but not a push: " + view.status() + " " + view.note());
        helper.assertTrue(kinds(view).equals(Set.of(BarrierKind.WALL, BarrierKind.RAIL)),
                "Edges should be fences and rails only: " + kinds(view));
        helper.assertTrue(view.totalAnimals() == 1 && view.checks().getFirst().type().equals("minecraft:cow"),
                "The cow inside supplies the rules and is listed");

        for (int z = 5; z <= 9; z++) helper.setBlock(10, 1, z, Blocks.OAK_FENCE);
        var fenced = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(fenced.status() == EnclosureStatus.CLOSED && kinds(fenced).equals(Set.of(BarrierKind.WALL)),
                "Fencing the rail side should close the pen physically: " + kinds(fenced));
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void oneBlockWallIsJumpedOut(GameTestHelper helper) {
        floor(helper);
        ring(helper, 4, 10, 4, 10, Blocks.DIRT);
        helper.setBlock(WEST_POST, Blocks.OAK_FENCE);
        still(helper.spawn(EntityType.COW, new BlockPos(7, 1, 7)));

        var view = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.OPEN && view.animals().isEmpty(),
                "A cow can jump a one-block wall: " + view.status() + " " + view.note());
        EnclosureCheck check = view.checks().getFirst();
        helper.assertTrue(check.status() == EnclosureStatus.OPEN && !check.route().isEmpty() && !check.spots().isEmpty(),
                "An open pen should carry its way out: " + view.checks());
        WeakSpot first = check.spots().getFirst();
        BlockPos spot = relative(helper, first.x(), first.y(), first.z());
        boolean onWall = spot.getX() == 4 || spot.getX() == 10 || spot.getZ() == 4 || spot.getZ() == 10;
        helper.assertTrue(first.kind() == RouteStep.JUMP && onWall && spot.getY() == 2,
                "The way out should be the jump onto the wall, not a step inside: " + first + " at " + spot);
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void tallDropHoldsWanderingButNotPushedAnimals(GameTestHelper helper) {
        floor(helper);
        // A platform four blocks high: walking off it is a fall the AI refuses but a push isn't.
        for (int x = 4; x <= 10; x++) {
            for (int z = 4; z <= 10; z++) for (int y = 1; y <= 4; y++) helper.setBlock(x, y, z, Blocks.STONE);
        }
        BlockPos post = new BlockPos(4, 5, 7);
        helper.setBlock(post, Blocks.OAK_FENCE);
        still(helper.spawn(EntityType.COW, new BlockPos(7, 5, 7)));

        var view = finish(helper, post, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.CLOSED_TO_WANDERING,
                "A four-block drop holds only wandering: " + view.status() + " " + view.note());
        helper.assertTrue(kinds(view).contains(BarrierKind.DROP) && !kinds(view).contains(BarrierKind.RAIL),
                "Platform edges should read as drops: " + kinds(view));
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void steppedPenStaysClosedAcrossLevels(GameTestHelper helper) {
        floor(helper);
        // The east part is a block higher, fenced at its own ground level, like a pen on a slope.
        for (int x = 4; x <= 10; x++) {
            for (int z = 4; z <= 10; z++) {
                boolean high = x >= 8;
                if (high) helper.setBlock(x, 1, z, Blocks.STONE);
                if (x == 4 || x == 10 || z == 4 || z == 10) helper.setBlock(x, high ? 2 : 1, z, Blocks.OAK_FENCE);
            }
        }
        still(helper.spawn(EntityType.COW, new BlockPos(6, 1, 7)));

        var view = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.CLOSED, "A fenced slope should hold: " + view.note());
        Set<Integer> levels = view.cells().stream()
                .map(cell -> relative(helper, cell.x(), cell.y(), cell.z()).getY())
                .collect(Collectors.toSet());
        helper.assertTrue(levels.equals(Set.of(1, 2)), "The area should cover both levels: " + levels);
        helper.assertTrue(view.totalAnimals() == 1, "The cow on the lower part is inside");
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void chickensSqueezeBetweenDiagonalPostsThatHoldCows(GameTestHelper helper) {
        floor(helper);
        ring(helper, 4, 10, 4, 10, Blocks.OAK_FENCE);
        // Without the corner post its two neighbors meet only diagonally.
        helper.setBlock(10, 1, 10, Blocks.AIR);
        still(helper.spawn(EntityType.COW, new BlockPos(6, 1, 6)));
        still(helper.spawn(EntityType.COW, new BlockPos(7, 1, 6)));
        still(helper.spawn(EntityType.CHICKEN, new BlockPos(7, 1, 8)));

        var view = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.CLOSED, "Cows can't pass a fence corner: " + view.note());
        var chicken = view.checks().stream().filter(check -> check.type().equals("minecraft:chicken")).findFirst();
        helper.assertTrue(chicken.isPresent() && chicken.get().inside() == 1, "The chicken inside should be checked too");
        helper.assertTrue(chicken.get().status() == EnclosureStatus.OPEN && !chicken.get().spots().isEmpty()
                        && chicken.get().spots().getFirst().kind() == RouteStep.DIAGONAL,
                "A chicken fits between diagonal posts: " + chicken.get());
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void probingLeavesPathCacheAndAnimalsUntouched(GameTestHelper helper) {
        floor(helper);
        ring(helper, 4, 10, 4, 10, Blocks.OAK_FENCE);
        BlockPos gate = new BlockPos(10, 1, 7);
        helper.setBlock(gate, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.EAST));
        var cow = still(helper.spawn(EntityType.COW, new BlockPos(7, 1, 7)));
        float water = cow.getPathfindingMalus(PathType.WATER);
        var position = cow.position();
        long time = helper.getLevel().getGameTime();

        EnclosureView view = finish(helper, WEST_POST, RADIUS, Direction.EAST);
        helper.assertTrue(view.status() == EnclosureStatus.CLOSED, "The gated pen should hold: " + view.note());

        // Real navigation reads the level's shared path type cache; a probe must never fill it.
        PathTypeCache cache = helper.getLevel().getPathTypeCache();
        long[] positions = field(cache, "positions");
        PathType[] types = field(cache, "pathTypes");
        for (int x = -2; x <= 18; x++) {
            for (int y = 0; y <= 5; y++) {
                for (int z = -2; z <= 18; z++) {
                    long key = helper.absolutePos(new BlockPos(x, y, z)).asLong();
                    int index = (int) HashCommon.mix(key) & 4095;
                    helper.assertFalse(positions[index] == key && types[index] != null,
                            "Probing cached a path type at " + x + " " + y + " " + z);
                }
            }
        }
        // The check above can see a cached position: the engine's own lookup fills one.
        BlockPos probe = helper.absolutePos(new BlockPos(7, 1, 7));
        WalkNodeEvaluator.getPathTypeStatic(cow, probe);
        int index = (int) HashCommon.mix(probe.asLong()) & 4095;
        helper.assertTrue(positions[index] == probe.asLong() && types[index] != null, "Cache inspection should work");

        helper.assertTrue(cow.position().equals(position) && cow.getNavigation().getPath() == null
                        && cow.getPathfindingMalus(PathType.WATER) == water && helper.getLevel().getGameTime() == time,
                "Probing must not move the cow, give it a path, change its maluses or advance time");
        helper.assertFalse(helper.getBlockState(gate).getValue(FenceGateBlock.OPEN), "The gate stays closed");
        helper.succeed();
    }

    private static Set<BarrierKind> kinds(EnclosureView view) {
        return view.edges().stream().map(edge -> edge.kind()).collect(Collectors.toSet());
    }

    private static <T extends Mob> T still(T mob) {
        mob.setNoAi(true);
        return mob;
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Path type cache layout changed: " + name, e);
        }
    }
}
