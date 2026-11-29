package dev.observatory.map;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class MapTerrainGameTests {
    @GameTest(template = "empty")
    public static void terrainTileShowsSurfaceInCoordinateOrderWithoutLoading(GameTestHelper helper) {
        var level = helper.getLevel();
        var home = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        var unavailable = new ChunkPos(-1_250_000, 1_250_000);
        var chunks = level.getChunkSource();
        helper.assertTrue(chunks.getChunkNow(unavailable.x, unavailable.z) == null,
                "The distant chunk should start unloaded");
        helper.assertTrue(MapTerrain.sample(level, unavailable.x, unavailable.z).isEmpty(),
                "The sampler should skip an unloaded chunk");
        helper.assertTrue(chunks.getChunkNow(unavailable.x, unavailable.z) == null,
                "Reading terrain should leave an unavailable chunk unloaded");

        int y = level.getMaxBuildHeight() - 2;
        var red = new BlockPos(home.getMinBlockX() + 2, y, home.getMinBlockZ() + 4);
        var glass = red.above();
        var blue = new BlockPos(home.getMinBlockX() + 4, y, home.getMinBlockZ() + 2);
        var oldRed = level.getBlockState(red);
        var oldGlass = level.getBlockState(glass);
        var oldBlue = level.getBlockState(blue);
        try {
            level.setBlock(red, Blocks.RED_WOOL.defaultBlockState(), Block.UPDATE_NONE);
            level.setBlock(glass, Blocks.GLASS.defaultBlockState(), Block.UPDATE_NONE);
            level.setBlock(blue, Blocks.LAPIS_BLOCK.defaultBlockState(), Block.UPDATE_NONE);

            var tile = MapTerrain.sample(level, home.x, home.z).orElseThrow();
            helper.assertTrue(tile.x() == home.x && tile.z() == home.z, "Tile should carry its chunk coordinates");
            byte[] pixels = Base64.getDecoder().decode(tile.rgb());
            var heights = ByteBuffer.wrap(Base64.getDecoder().decode(tile.height())).order(ByteOrder.LITTLE_ENDIAN);
            var materials = ByteBuffer.wrap(Base64.getDecoder().decode(tile.materials())).order(ByteOrder.LITTLE_ENDIAN);
            helper.assertTrue(pixels.length == 768, "A tile should contain 256 RGB pixels");
            helper.assertTrue(heights.remaining() == 512, "The heightfield should have 256 signed samples");
            helper.assertTrue(materials.remaining() == 512 && tile.palette().getFirst().isEmpty(),
                    "The material grid has 256 indices and reserves zero for absence");
            helper.assertTrue(tile.palette().get(Short.toUnsignedInt(materials.getShort(2 * (4 * 16 + 2))))
                    .equals("minecraft:red_wool"), "The wool material should align to the surface through glass");
            helper.assertTrue(tile.palette().get(Short.toUnsignedInt(materials.getShort(2 * (2 * 16 + 4))))
                    .equals("minecraft:lapis_block"), "The lapis material should follow the terrain's column order");
            helper.assertTrue(heights.getShort(2 * (4 * 16 + 2)) == y + 1,
                    "The heightfield should align to the colored wool face under transparent glass");
            helper.assertTrue(channel(pixels, 2, 4, 0) > 2 * channel(pixels, 2, 4, 2),
                    "The wool under transparent glass should appear red in its own pixel");
            helper.assertTrue(channel(pixels, 4, 2, 2) > 2 * channel(pixels, 4, 2, 0),
                    "The lapis should appear blue in its own pixel");
            helper.assertTrue(level.getBlockState(glass).is(Blocks.GLASS), "Sampling should preserve the glass");
        } finally {
            level.setBlock(red, oldRed, Block.UPDATE_NONE);
            level.setBlock(glass, oldGlass, Block.UPDATE_NONE);
            level.setBlock(blue, oldBlue, Block.UPDATE_NONE);
        }
        helper.succeed();
    }

    private static int channel(byte[] pixels, int x, int z, int component) {
        return Byte.toUnsignedInt(pixels[(z * 16 + x) * 3 + component]);
    }
}
