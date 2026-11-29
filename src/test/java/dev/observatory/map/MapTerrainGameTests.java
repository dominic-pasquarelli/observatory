package dev.observatory.map;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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
            helper.assertTrue("minecraft:glass".equals(profile(tile, 2, 4).get(y + 1)),
                    "Relief should include glass above the overhead map's colored surface");
            helper.assertTrue(level.getBlockState(glass).is(Blocks.GLASS), "Sampling should preserve the glass");
        } finally {
            level.setBlock(red, oldRed, Block.UPDATE_NONE);
            level.setBlock(glass, oldGlass, Block.UPDATE_NONE);
            level.setBlock(blue, oldBlue, Block.UPDATE_NONE);
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void overviewSamplesCoarseSurfaceInCoordinateOrderWithoutLoading(GameTestHelper helper) {
        var level = helper.getLevel();
        var home = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        var distant = new ChunkPos(-1_250_001, 1_250_001);
        var chunks = level.getChunkSource();
        helper.assertTrue(chunks.getChunkNow(distant.x, distant.z) == null, "The distant chunk should start unloaded");
        helper.assertTrue(MapTerrain.sampleOverview(level, distant.x, distant.z).isEmpty(),
                "The overview should skip an unloaded chunk");
        helper.assertTrue(chunks.getChunkNow(distant.x, distant.z) == null,
                "Reading the overview should leave that chunk unloaded");

        int y = level.getMaxBuildHeight() - 2;
        var red = new BlockPos(home.getMinBlockX() + 2, y, home.getMinBlockZ() + 6);
        var glass = red.above();
        var blue = new BlockPos(home.getMinBlockX() + 6, y - 1, home.getMinBlockZ() + 2);
        Map<BlockPos, BlockState> fixture = Map.of(red, Blocks.RED_WOOL.defaultBlockState(),
                glass, Blocks.GLASS.defaultBlockState(), blue, Blocks.LAPIS_BLOCK.defaultBlockState());
        var previous = new LinkedHashMap<BlockPos, BlockState>();
        try {
            fixture.forEach((pos, state) -> {
                previous.put(pos, level.getBlockState(pos));
                level.setBlock(pos, state, Block.UPDATE_NONE);
            });
            var tile = MapTerrain.sampleOverview(level, home.x, home.z).orElseThrow();
            helper.assertTrue(tile.x() == home.x && tile.z() == home.z, "The overview should carry the chunk coordinates");
            byte[] pixels = tile.rgb();
            var heights = ByteBuffer.wrap(tile.height()).order(ByteOrder.LITTLE_ENDIAN);
            helper.assertTrue(pixels.length == 48 && heights.remaining() == 32,
                    "The overview should contain 16 RGB and 16 signed elevation samples");
            helper.assertTrue(heights.getShort(4 * 2) == y + 1 && heights.getShort(1 * 2) == y,
                    "Overview heights should follow Z-row and X-column order and pass through transparent glass");
            helper.assertTrue(Byte.toUnsignedInt(pixels[4 * 3]) > 2 * Byte.toUnsignedInt(pixels[4 * 3 + 2]),
                    "The wool under glass should appear red");
            helper.assertTrue(Byte.toUnsignedInt(pixels[1 * 3 + 2]) > 2 * Byte.toUnsignedInt(pixels[1 * 3]),
                    "The lapis should appear blue in its own cell");
        } finally {
            previous.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_NONE));
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void terrainReliefPreservesAnOverhangGapAndItsSupport(GameTestHelper helper) {
        var level = helper.getLevel();
        var home = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        int y = level.getMaxBuildHeight() - 3;
        var ledge = new BlockPos(home.getMinBlockX() + 6, y, home.getMinBlockZ() + 11);
        var support = ledge.west();
        var lowerTop = ledge.east().below();
        Map<BlockPos, BlockState> fixture = Map.of(
                ledge, Blocks.YELLOW_WOOL.defaultBlockState(),
                support, Blocks.YELLOW_WOOL.defaultBlockState(),
                support.below(), Blocks.STONE.defaultBlockState(),
                ledge.below(), Blocks.AIR.defaultBlockState(),
                ledge.below(2), Blocks.AIR.defaultBlockState(),
                ledge.below(3), Blocks.OAK_PLANKS.defaultBlockState(),
                ledge.below(32), Blocks.BEDROCK.defaultBlockState(),
                lowerTop, Blocks.LAPIS_BLOCK.defaultBlockState());
        var previous = new LinkedHashMap<BlockPos, BlockState>();
        try {
            fixture.forEach((pos, state) -> {
                previous.put(pos, level.getBlockState(pos));
                level.setBlock(pos, state, Block.UPDATE_NONE);
            });
            var tile = MapTerrain.sample(level, home.x, home.z).orElseThrow();
            var overhang = profile(tile, 6, 11);
            helper.assertTrue("minecraft:yellow_wool".equals(overhang.get(y)), "Relief keeps the ledge's own block");
            helper.assertTrue("".equals(overhang.get(y - 1)) && "".equals(overhang.get(y - 2)),
                    "Relief keeps the actual two-block air gap under the ledge");
            helper.assertTrue("minecraft:oak_planks".equals(overhang.get(y - 3)),
                    "Relief reaches the wood floor below the overhang");
            helper.assertTrue("minecraft:stone".equals(profile(tile, 5, 11).get(y - 1)),
                    "A neighboring support uses its actual material below the yellow cap");
            helper.assertTrue("minecraft:lapis_block".equals(profile(tile, 7, 11).get(y - 1)),
                    "A lower adjacent column keeps its independent elevation");
            helper.assertTrue(overhang.size() == 32 && !overhang.containsKey(y - 32),
                    "The scan ends after 32 blocks, independently of deeper blocks");
            helper.assertTrue(Base64.getDecoder().decode(tile.relief().rgb()).length == tile.relief().palette().size() * 3,
                    "One fallback RGB color accompanies each material index");
            helper.assertTrue(fixture.entrySet().stream().allMatch(entry -> level.getBlockState(entry.getKey()).equals(entry.getValue())),
                    "Sampling should preserve roof, gap, wall and neighboring floor blocks");
        } finally {
            previous.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_NONE));
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void terrainReliefPreservesVineFacesAndTallPlantHalves(GameTestHelper helper) {
        var level = helper.getLevel();
        var home = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        int y = level.getMaxBuildHeight() - 4;
        var vine = new BlockPos(home.getMinBlockX() + 8, y, home.getMinBlockZ() + 6);
        var tallGrass = vine.offset(3, 0, 3);
        var shortGrass = tallGrass.east();
        var corner = Blocks.VINE.defaultBlockState().setValue(BlockStateProperties.NORTH, true)
                .setValue(BlockStateProperties.EAST, true).setValue(BlockStateProperties.UP, true);
        var lower = Blocks.TALL_GRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
        var upper = lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
        Map<BlockPos, BlockState> fixture = Map.of(
                vine.north(), Blocks.STONE.defaultBlockState(), vine.east(), Blocks.STONE.defaultBlockState(),
                vine.above(), Blocks.STONE.defaultBlockState(), vine, corner,
                tallGrass.below(), Blocks.GRASS_BLOCK.defaultBlockState(), tallGrass, lower, tallGrass.above(), upper,
                shortGrass.below(), Blocks.GRASS_BLOCK.defaultBlockState(), shortGrass, Blocks.SHORT_GRASS.defaultBlockState());
        int placementFlags = Block.UPDATE_NONE | Block.UPDATE_KNOWN_SHAPE;
        var previous = new LinkedHashMap<BlockPos, BlockState>();
        try {
            fixture.forEach((pos, state) -> {
                previous.put(pos, level.getBlockState(pos));
                level.setBlock(pos, state, placementFlags);
            });
            var tile = MapTerrain.sample(level, home.x, home.z).orElseThrow();
            helper.assertTrue("minecraft:vine[east=true,north=true,south=false,up=true,west=false]".equals(profile(tile, 8, 6).get(y)),
                    "Relief should keep all sides of the attached vine");
            var tall = profile(tile, 11, 9);
            helper.assertTrue("minecraft:tall_grass[half=lower]".equals(tall.get(y))
                            && "minecraft:tall_grass[half=upper]".equals(tall.get(y + 1)),
                    "Relief should preserve both tall grass halves at their own heights");
            helper.assertTrue("minecraft:short_grass".equals(profile(tile, 12, 9).get(y)),
                    "Relief should keep short grass above its supporting block");
            helper.assertTrue(BlockMaterials.hasPreviewModel(corner) && BlockMaterials.hasPreviewModel(lower)
                            && BlockMaterials.hasPreviewModel(upper) && BlockMaterials.hasPreviewModel(Blocks.SHORT_GRASS.defaultBlockState()),
                    "Terrain and craft collection should recognize these states as detailed models");
        } finally {
            previous.forEach((pos, state) -> level.setBlock(pos, state, placementFlags));
        }
        helper.succeed();
    }

    private static Map<Integer, String> profile(MapTerrain.Tile tile, int x, int z) {
        var relief = tile.relief();
        var data = ByteBuffer.wrap(Base64.getDecoder().decode(relief.columns())).order(ByteOrder.LITTLE_ENDIAN);
        int column = z * 16 + x;
        for (int i = 0; i < column; i++) {
            data.getShort();
            int runs = Byte.toUnsignedInt(data.get());
            data.position(data.position() + runs * 3);
        }
        int y = data.getShort();
        int runs = Byte.toUnsignedInt(data.get());
        var result = new LinkedHashMap<Integer, String>();
        for (int i = 0; i < runs; i++) {
            int length = Byte.toUnsignedInt(data.get());
            String key = relief.palette().get(Short.toUnsignedInt(data.getShort()));
            for (int j = 0; j < length; j++) result.put(y--, key);
        }
        return result;
    }

    private static int channel(byte[] pixels, int x, int z, int component) {
        return Byte.toUnsignedInt(pixels[(z * 16 + x) * 3 + component]);
    }
}
