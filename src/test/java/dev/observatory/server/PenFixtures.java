package dev.observatory.server;

import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Pen building blocks shared by the enclosure GameTests. Coordinates are relative to the test. */
final class PenFixtures {
    /** The empty template's footprint: x and z from 0 to 15. */
    static final int SIZE = 16;

    private PenFixtures() {}

    /** A stone floor at y 0 across the whole test, so animals outside a pen stand level with it. */
    static void floor(GameTestHelper helper) {
        for (int x = 0; x < SIZE; x++) for (int z = 0; z < SIZE; z++) helper.setBlock(x, 0, z, Blocks.STONE);
    }

    /** A ring of {@code block} at y 1 around the rectangle, on a stone floor. */
    static void ring(GameTestHelper helper, int minX, int maxX, int minZ, int maxZ, Block block) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                if (x == minX || x == maxX || z == minZ || z == maxZ) helper.setBlock(x, 1, z, block);
            }
        }
    }

    /**
     * A world position relative to the test's origin. Vanilla's {@code GameTestHelper.relativePos}
     * turns positions by 180 degrees in 1.21.1, so subtract the origin directly.
     */
    static BlockPos relative(GameTestHelper helper, int x, int y, int z) {
        return new BlockPos(x, y, z).subtract(helper.absolutePos(BlockPos.ZERO));
    }

    static EnclosureView finish(GameTestHelper helper, BlockPos relativeAnchor, int radius, Direction face) {
        var scan = new EnclosureScan(helper.getLevel(), helper.absolutePos(relativeAnchor), radius, face);
        helper.assertTrue(scan.snapshot().status() == EnclosureStatus.SCANNING, "New scan should begin pending");
        for (int i = 0; i < 1024 && !scan.complete(); i++) scan.advance(helper.getLevel(), Long.MAX_VALUE, 8);
        helper.assertTrue(scan.complete(), "The bounded fixture scan should finish");
        return scan.snapshot();
    }
}
