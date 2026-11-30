package dev.observatory.map;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

/** Samples the overhead surface and bounded relief of one resident chunk. */
public final class MapTerrain {
    private static final int SIDE = 16;
    static final int OVERVIEW_SIDE = 4;
    private static final int NO_SURFACE = Integer.MIN_VALUE;
    private static final int MAX_SURFACE_BLOCKS = 32;
    private static final int RELIEF_DEPTH = 32;
    private static final int MAX_RELIEF_MATERIALS = 512;
    private static final int UNCOLORED = 0x8a8a8a;

    private MapTerrain() {}

    /** Overhead RGB, signed LE heights, unsigned LE material indices, and optional block profiles. */
    public record Tile(int x, int z, String rgb, String height, List<String> palette, String materials, Relief relief) {}

    /** Actual block states and air runs under each column's top, with one fallback RGB per material. */
    public record Relief(List<String> palette, String rgb, String columns) {}

    /** Must run on the owning server thread. A dimension with a ceiling has no usable surface tile. */
    public static Optional<Tile> sample(ServerLevel level, int chunkX, int chunkZ) {
        var chunk = loadedSurfaceChunk(level, chunkX, chunkZ);
        if (chunk == null) return Optional.empty();

        var terrain = new TileView(chunk);
        var pos = new BlockPos.MutableBlockPos();
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        boolean hasOceanFloor = chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR);
        var northRow = new int[SIDE];
        Arrays.fill(northRow, NO_SURFACE);
        byte[] pixels = new byte[SIDE * SIDE * 3];
        byte[] heights = new byte[SIDE * SIDE * Short.BYTES];
        byte[] materials = new byte[heights.length];
        var palette = new ArrayList<String>();
        palette.add("");
        var indices = new IdentityHashMap<BlockState, Integer>();
        var relief = terrain.getMinBuildHeight() > Short.MIN_VALUE && chunk.getMaxBuildHeight() - 1 <= Short.MAX_VALUE
                ? new ReliefCapture() : null;
        int offset = 0;
        int heightOffset = 0;
        for (int z = 0; z < SIDE; z++) {
            int west = NO_SURFACE;
            for (int x = 0; x < SIDE; x++) {
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                pos.set(minX + x, top, minZ + z);
                Surface surface;
                try {
                    surface = surface(terrain, pos);
                } catch (RuntimeException unsupportedColorContext) {
                    // A mod's contextual color hook may require a live level. Discard this tile.
                    return Optional.empty();
                }
                MapColor color = surface.color();
                if (color == null) return Optional.empty();
                int height = surface.state() == null ? NO_SURFACE : pos.getY();
                var brightness = surfaceBrightness(chunk, color, hasOceanFloor, height, x, z, northRow[x], west);
                // Minecraft's packed color is ABGR. The browser expects RGB bytes.
                int abgr = color.calculateRGBColor(brightness);
                pixels[offset++] = (byte) abgr;
                pixels[offset++] = (byte) (abgr >>> 8);
                pixels[offset++] = (byte) (abgr >>> 16);
                // Record the elevation of the same visible face as the color. Reserve MIN_VALUE for void.
                int elevation = encodedElevation(height);
                int material = surface.state() == null ? 0 : indices.computeIfAbsent(surface.state(), state -> {
                    int index = palette.size();
                    palette.add(BlockMaterials.key(state));
                    return index;
                });
                materials[heightOffset] = (byte) material;
                heights[heightOffset++] = (byte) elevation;
                materials[heightOffset] = (byte) (material >>> 8);
                heights[heightOffset++] = (byte) (elevation >> 8);
                northRow[x] = height;
                west = height;
                if (relief != null) {
                    pos.setY(top);
                    try {
                        if (!relief.column(terrain, pos)) relief = null;
                    } catch (RuntimeException unsupportedReliefContext) {
                        // Keep the overhead tile if a mod cannot supply a render state in this view.
                        relief = null;
                    }
                }
            }
        }
        var encoder = Base64.getEncoder();
        return Optional.of(new Tile(chunkX, chunkZ, encoder.encodeToString(pixels), encoder.encodeToString(heights),
                List.copyOf(palette), encoder.encodeToString(materials), relief == null ? null : relief.finish(encoder)));
    }

    /** Captures one visible column per 4 × 4 block cell without building a live relief mesh input. */
    static Optional<MapAtlas.Tile> sampleOverview(ServerLevel level, int chunkX, int chunkZ) {
        var chunk = loadedSurfaceChunk(level, chunkX, chunkZ);
        if (chunk == null) return Optional.empty();

        var terrain = new TileView(chunk);
        var pos = new BlockPos.MutableBlockPos();
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        boolean hasOceanFloor = chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR);
        int step = SIDE / OVERVIEW_SIDE;
        var northRow = new int[OVERVIEW_SIDE];
        Arrays.fill(northRow, NO_SURFACE);
        byte[] pixels = new byte[OVERVIEW_SIDE * OVERVIEW_SIDE * 3];
        var heights = ByteBuffer.allocate(OVERVIEW_SIDE * OVERVIEW_SIDE * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        boolean visible = false;
        int offset = 0;
        for (int row = 0; row < OVERVIEW_SIDE; row++) {
            int z = row * step + step / 2;
            int west = NO_SURFACE;
            for (int column = 0; column < OVERVIEW_SIDE; column++) {
                int x = column * step + step / 2;
                pos.set(minX + x, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), minZ + z);
                Surface surface;
                try {
                    surface = surface(terrain, pos);
                } catch (RuntimeException unsupportedColorContext) {
                    return Optional.empty();
                }
                if (surface.color() == null) return Optional.empty();
                int height = surface.state() == null ? NO_SURFACE : pos.getY();
                if (height != NO_SURFACE) {
                    visible = true;
                    var brightness = surfaceBrightness(chunk, surface.color(), hasOceanFloor, height,
                            x, z, northRow[column], west);
                    int abgr = surface.color().calculateRGBColor(brightness);
                    pixels[offset] = (byte) abgr;
                    pixels[offset + 1] = (byte) (abgr >>> 8);
                    pixels[offset + 2] = (byte) (abgr >>> 16);
                }
                heights.putShort((short) encodedElevation(height));
                offset += 3;
                northRow[column] = height;
                west = height;
            }
        }
        return visible ? Optional.of(new MapAtlas.Tile(chunkX, chunkZ, pixels, heights.array())) : Optional.empty();
    }

    private static LevelChunk loadedSurfaceChunk(ServerLevel level, int chunkX, int chunkZ) {
        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Terrain sampling requires the owning server thread");
        }
        if (level.dimensionType().hasCeiling()) return null;
        var chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        return chunk == null || chunk.isEmpty() || !chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE) ? null : chunk;
    }

    private static MapColor.Brightness surfaceBrightness(LevelChunk chunk, MapColor color, boolean hasOceanFloor,
            int height, int x, int z, int north, int west) {
        return color == MapColor.WATER && hasOceanFloor
                ? waterBrightness(height - chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z), x + z)
                : slopeBrightness(height, north, west);
    }

    private static int encodedElevation(int height) {
        return height == NO_SURFACE ? Short.MIN_VALUE : Math.clamp(height + 1, Short.MIN_VALUE + 1, Short.MAX_VALUE);
    }

    private static Surface surface(BlockGetter terrain, BlockPos.MutableBlockPos pos) {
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
            if (color != MapColor.NONE) return new Surface(state, color);
        }
        return new Surface(null, MapColor.NONE);
    }

    private record Surface(BlockState state, MapColor color) {}

    private static final class ReliefCapture {
        // Three header bytes per column, then at most one three-byte run per sampled block.
        private final ByteBuffer columns = ByteBuffer.allocate(SIDE * SIDE * (3 + 3 * RELIEF_DEPTH))
                .order(ByteOrder.LITTLE_ENDIAN);
        private final ArrayList<String> palette = new ArrayList<>(List.of(""));
        private final IdentityHashMap<BlockState, Integer> indices = new IdentityHashMap<>();
        private final byte[] colors = new byte[MAX_RELIEF_MATERIALS * 3];

        private boolean column(TileView terrain, BlockPos.MutableBlockPos pos) {
            int top = pos.getY();
            if (top < terrain.getMinBuildHeight()) {
                columns.putShort(Short.MIN_VALUE).put((byte) 0);
                return true;
            }

            columns.putShort((short) top);
            int countOffset = columns.position();
            columns.put((byte) 0);
            int floor = Math.max(terrain.getMinBuildHeight(), top - RELIEF_DEPTH + 1);
            int runs = 0;
            int previous = -1;
            int length = 0;
            BlockState previousState = null;
            for (int y = top; y >= floor; y--) {
                pos.setY(y);
                var state = terrain.getBlockState(pos);
                int material = state == previousState ? previous : material(terrain, pos, state);
                if (material < 0) return false;
                previousState = state;
                if (material == previous) {
                    length++;
                } else {
                    if (length > 0) columns.put((byte) length).putShort((short) previous);
                    previous = material;
                    length = 1;
                    runs++;
                }
            }
            columns.put((byte) length).putShort((short) previous);
            columns.put(countOffset, (byte) runs);
            return true;
        }

        private int material(TileView terrain, BlockPos pos, BlockState state) {
            if (state.isAir()) return 0;
            if (state.getRenderShape() == RenderShape.INVISIBLE && !BlockMaterials.hasPreviewModel(state)) {
                var fluid = state.getFluidState();
                if (fluid.isEmpty()) return 0;
                state = fluid.createLegacyBlock();
            }
            Integer existing = indices.get(state);
            if (existing != null) return existing;
            int next = palette.size();
            if (next == MAX_RELIEF_MATERIALS) return -1;
            palette.add(BlockMaterials.key(state));
            indices.put(state, next);
            int abgr = fallbackColor(terrain, pos, state);
            colors[next * 3] = (byte) abgr;
            colors[next * 3 + 1] = (byte) (abgr >>> 8);
            colors[next * 3 + 2] = (byte) (abgr >>> 16);
            return next;
        }

        private Relief finish(Base64.Encoder encoder) {
            return new Relief(List.copyOf(palette), encoder.encodeToString(Arrays.copyOf(colors, palette.size() * 3)),
                    encoder.encodeToString(Arrays.copyOf(columns.array(), columns.position())));
        }
    }

    private static int fallbackColor(TileView terrain, BlockPos pos, BlockState state) {
        if (state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT)) {
            return MapColor.PLANT.calculateRGBColor(MapColor.Brightness.NORMAL);
        }
        try {
            var color = state.getMapColor(terrain, pos);
            if (color != null && color != MapColor.NONE) return color.calculateRGBColor(MapColor.Brightness.NORMAL);
        } catch (RuntimeException unsupportedColorContext) {
            // The block still has an observed shape and material when a color hook needs more context.
        }
        return UNCOLORED;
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
