package dev.observatory.map;

import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

/** Samples one resident chunk as a north-up, one-pixel-per-block surface tile. */
public final class MapTerrain {
    private static final int SIDE = 16;
    private static final int NO_SURFACE = Integer.MIN_VALUE;
    private static final int MAX_SURFACE_BLOCKS = 32;

    private MapTerrain() {}

    /** Chunk coordinates, base64 RGB and signed little-endian surface heights in the same column order. */
    public record Tile(int x, int z, String rgb, String height) {}

    /** Must run on the owning server thread. A dimension with a ceiling has no usable surface tile. */
    public static Optional<Tile> sample(ServerLevel level, int chunkX, int chunkZ) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Terrain sampling requires the owning server thread");
        }
        if (level.dimensionType().hasCeiling()) return Optional.empty();

        var chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null || chunk.isEmpty() || !chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE)) {
            return Optional.empty();
        }

        var terrain = new TileView(chunk);
        var pos = new BlockPos.MutableBlockPos();
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        boolean hasOceanFloor = chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR);
        var northRow = new int[SIDE];
        Arrays.fill(northRow, NO_SURFACE);
        byte[] pixels = new byte[SIDE * SIDE * 3];
        byte[] heights = new byte[SIDE * SIDE * Short.BYTES];
        int offset = 0;
        int heightOffset = 0;
        for (int z = 0; z < SIDE; z++) {
            int west = NO_SURFACE;
            for (int x = 0; x < SIDE; x++) {
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                pos.set(minX + x, top, minZ + z);
                MapColor color;
                try {
                    color = surfaceColor(terrain, pos);
                } catch (RuntimeException unsupportedColorContext) {
                    // A mod's contextual color hook may require a live level. Discard this tile.
                    return Optional.empty();
                }
                if (color == null) return Optional.empty();
                int height = color == MapColor.NONE ? NO_SURFACE : pos.getY();
                MapColor.Brightness brightness = color == MapColor.WATER && hasOceanFloor
                        ? waterBrightness(height - chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z), x + z)
                        : slopeBrightness(height, northRow[x], west);
                // Minecraft's packed color is ABGR. The browser expects RGB bytes.
                int abgr = color.calculateRGBColor(brightness);
                pixels[offset++] = (byte) abgr;
                pixels[offset++] = (byte) (abgr >>> 8);
                pixels[offset++] = (byte) (abgr >>> 16);
                // Record the elevation of the same visible face as the color. Reserve MIN_VALUE for void.
                int surface = height == NO_SURFACE ? Short.MIN_VALUE
                        : Math.clamp(height + 1, Short.MIN_VALUE + 1, Short.MAX_VALUE);
                heights[heightOffset++] = (byte) surface;
                heights[heightOffset++] = (byte) (surface >> 8);
                northRow[x] = height;
                west = height;
            }
        }
        var encoder = Base64.getEncoder();
        return Optional.of(new Tile(chunkX, chunkZ, encoder.encodeToString(pixels), encoder.encodeToString(heights)));
    }

    private static MapColor surfaceColor(BlockGetter terrain, BlockPos.MutableBlockPos pos) {
        // A tall column of transparent or modded blocks should cost a bounded number of reads.
        int floor = Math.max(terrain.getMinBuildHeight(), pos.getY() - MAX_SURFACE_BLOCKS + 1);
        for (int y = pos.getY(); y >= floor; y--) {
            pos.setY(y);
            var state = terrain.getBlockState(pos);
            var fluid = state.getFluidState();
            if (!fluid.isEmpty() && !state.isFaceSturdy(terrain, pos, Direction.UP)) {
                state = fluid.createLegacyBlock();
            }
            var color = state.getMapColor(terrain, pos);
            if (color != MapColor.NONE) return color;
        }
        return MapColor.NONE;
    }

    private static MapColor.Brightness slopeBrightness(int height, int north, int west) {
        if (height == NO_SURFACE) return MapColor.Brightness.NORMAL;
        int northStep = north == NO_SURFACE ? 0 : height - north;
        int westStep = west == NO_SURFACE ? 0 : height - west;
        int slope = northStep * 2 + westStep;
        if (slope >= 2) return MapColor.Brightness.HIGH;
        if (slope <= -2) return MapColor.Brightness.LOW;
        return MapColor.Brightness.NORMAL;
    }

    private static MapColor.Brightness waterBrightness(int depth, int parity) {
        int shade = depth * 10 + (parity & 1) * 20;
        if (shade < 50) return MapColor.Brightness.HIGH;
        if (shade > 90) return MapColor.Brightness.LOW;
        return MapColor.Brightness.NORMAL;
    }

    /** Supplies same-tile block context to color hooks without exposing the live level. */
    private record TileView(LevelChunk chunk) implements BlockGetter {
        @Override
        public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if ((pos.getX() >> 4) != chunk.getPos().x || (pos.getZ() >> 4) != chunk.getPos().z) {
                return Blocks.VOID_AIR.defaultBlockState();
            }
            return chunk.getBlockState(pos);
        }

        @Override
        public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        @Override
        public int getMinBuildHeight() { return chunk.getMinBuildHeight(); }

        @Override
        public int getHeight() { return chunk.getHeight(); }
    }
}
