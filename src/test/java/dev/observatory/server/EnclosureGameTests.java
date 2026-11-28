package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class EnclosureGameTests {
    @GameTest(template = "empty", skyAccess = true)
    public static void samplesPenFromEitherSideAndDetectsOpenGate(GameTestHelper helper) {
        boundary(helper, 5, 9, 5, 9);
        BlockPos gate = new BlockPos(9, 1, 7);
        var state = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, Direction.WEST);
        helper.setBlock(gate, state);
        // Taller fences still use their bottom row as the enclosure's floor level.
        BlockPos clicked = new BlockPos(9, 2, 6);
        helper.setBlock(clicked, Blocks.OAK_FENCE);
        var horse = helper.spawn(EntityType.HORSE, new BlockPos(7, 1, 7));
        var cow = helper.spawn(EntityType.COW, new BlockPos(6, 1, 6));
        var sheep = helper.spawn(EntityType.SHEEP, new BlockPos(10, 1, 7));
        horse.setNoAi(true);
        cow.setNoAi(true);
        sheep.setNoAi(true);
        var original = horse.position();
        long time = helper.getLevel().getGameTime();

        var outside = finish(helper, clicked, 5, Direction.EAST);
        var inside = finish(helper, clicked, 5, Direction.WEST);
        helper.assertTrue(outside.status() == EnclosureStatus.CLOSED && outside.cells().size() == 9,
                "The fence should find its unique pen from outside");
        helper.assertTrue(inside.equals(outside), "Clicking inside should find the same pen");
        helper.assertTrue(outside.totalAnimals() == 2, "Only animals in the pen should be listed");
        helper.assertTrue(outside.animals().stream().anyMatch(animal -> animal.id().equals(horse.getUUID())
                        && animal.entityId() == horse.getId() && animal.horse() != null),
                "The horse's observed base stats and entity identity should be carried through");
        helper.assertTrue(outside.animals().stream().anyMatch(animal -> animal.id().equals(cow.getUUID()))
                        && outside.animals().stream().noneMatch(animal -> animal.id().equals(sheep.getUUID())),
                "An animal beyond the wall should not appear");
        helper.assertTrue(horse.position().equals(original) && helper.getLevel().getGameTime() == time
                        && !helper.getBlockState(gate).getValue(FenceGateBlock.OPEN),
                "Scanning must preserve time, animal position, and the gate state");

        helper.setBlock(gate, state.setValue(FenceGateBlock.OPEN, true));
        var opened = finish(helper, clicked, 5, Direction.EAST);
        helper.assertTrue(opened.status() == EnclosureStatus.OPEN && opened.animals().isEmpty(),
                "A new scan should report the leaking pen without listing outside animals");
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void usesClickedFaceOnSharedFence(GameTestHelper helper) {
        boundary(helper, 4, 7, 5, 9);
        boundary(helper, 7, 10, 5, 9);
        BlockPos shared = new BlockPos(7, 1, 7);
        var westHorse = helper.spawn(EntityType.HORSE, new BlockPos(6, 1, 7));
        var eastCow = helper.spawn(EntityType.COW, new BlockPos(8, 1, 7));
        westHorse.setNoAi(true);
        eastCow.setNoAi(true);
        var ambiguous = finish(helper, shared, 5, Direction.UP);
        helper.assertTrue(ambiguous.status() == EnclosureStatus.AMBIGUOUS && ambiguous.animals().isEmpty(),
                "A top-face click must not guess between two pens");
        var west = finish(helper, shared, 5, Direction.WEST);
        var east = finish(helper, shared, 5, Direction.EAST);
        helper.assertTrue(west.status() == EnclosureStatus.CLOSED && west.totalAnimals() == 1
                        && west.animals().getFirst().id().equals(westHorse.getUUID()),
                "West face should select the western pen");
        helper.assertTrue(east.status() == EnclosureStatus.CLOSED && east.totalAnimals() == 1
                        && east.animals().getFirst().id().equals(eastCow.getUUID()),
                "East face should select the eastern pen");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void leavesRemoteEnclosureTerrainUnloaded(GameTestHelper helper) {
        var level = helper.getLevel();
        // Move well outside the GameTest's ticketed area without relying on the randomized level origin.
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        BlockPos remote = origin.offset(origin.getX() > 0 ? -4096 : 4096, 0, 0);
        int x = remote.getX() >> 4, z = remote.getZ() >> 4;
        helper.assertTrue(level.getChunkSource().getChunkNow(x, z) == null, "Fixture must start unloaded");
        var scan = new EnclosureScan(level, remote, 8, Direction.NORTH);
        helper.assertTrue(scan.complete() && scan.snapshot().status() == EnclosureStatus.UNKNOWN,
                "Unavailable anchors should stop immediately");
        helper.assertTrue(level.getChunkSource().getChunkNow(x, z) == null, "Scanning must not load the remote chunk");
        helper.succeed();
    }

    private static void boundary(GameTestHelper helper, int minX, int maxX, int minZ, int maxZ) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                if (x == minX || x == maxX || z == minZ || z == maxZ) helper.setBlock(x, 1, z, Blocks.OAK_FENCE);
            }
        }
    }

    private static EnclosureView finish(GameTestHelper helper, BlockPos relativeAnchor, int radius, Direction face) {
        var scan = new EnclosureScan(helper.getLevel(), helper.absolutePos(relativeAnchor), radius, face);
        helper.assertTrue(scan.snapshot().status() == EnclosureStatus.SCANNING, "New scan should begin pending");
        for (int i = 0; i < 128 && !scan.complete(); i++) scan.advance(helper.getLevel(), Long.MAX_VALUE, 8);
        helper.assertTrue(scan.complete(), "The bounded fixture scan should finish");
        return scan.snapshot();
    }
}
