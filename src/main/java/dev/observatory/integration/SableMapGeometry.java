package dev.observatory.integration;

import dev.observatory.map.BlockMaterials;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded, read-only exterior meshes for Sable sub-levels already loaded in a parent level. */
public final class SableMapGeometry {
    private static final Logger LOGGER = LoggerFactory.getLogger(SableMapGeometry.class);
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final int MAX_MODELS = 8;
    private static final int MAX_LEGACY_BLOCKS = 1_024;
    private static final int MAX_PLOT_CHUNKS = 128;
    private static final int MAX_BATCH_CELLS = 131_072;
    private static final int MAX_SURFACE_CELLS = 98_304;
    private static final int MAX_FACES = 8_192;
    private static final int MAX_DETAILS = 1_024;
    private static final int MAX_MATERIALS = 1_024;
    private static final int UNCOLORED_RGB = 0x708090;
    private static final Direction[] SIDES = {
            Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH
    };

    private SableMapGeometry() {}

    /** Requests geometry for at most eight loaded IDs on the parent level's owning server thread. */
    public static List<Model> read(ServerLevel level, Set<UUID> ids) {
        var models = new ArrayList<Model>();
        int examined = 0;
        for (UUID id : ids) {
            if (examined++ >= MAX_MODELS) break;
            var capture = capture(level, id);
            if (capture.model() != null) models.add(capture.model());
        }
        return List.copyOf(models);
    }

    /**
     * Meshes one loaded sub-level on the parent level's owning server thread. The outcome tells a caller whether
     * the hull exceeded the capture limits, so it can retry an oversized hull less often.
     */
    public static Capture capture(ServerLevel level, UUID id) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Sable geometry requires the owning server thread");
        if (!OptionalIntegrations.isModLoaded("aeronautics") || !OptionalIntegrations.isModLoaded("sable")) {
            return Capture.UNAVAILABLE;
        }
        var access = Installed.ACCESS;
        if (access == null) return Capture.UNAVAILABLE;
        try {
            Object container = access.getContainer.invoke(level);
            if (container == null) return Capture.UNAVAILABLE;
            var lookup = access.plot(container, id, MAX_BATCH_CELLS);
            if (lookup.oversized()) return Capture.OVER_LIMIT;
            var plot = lookup.plot();
            if (plot == null) return Capture.EMPTY;
            return mesh(new PlotView(plot.chunks(), level.getMinBuildHeight(), level.getHeight()), plot, id);
        } catch (Throwable failure) {
            // One plot's incompatible block state should not take down other shapes.
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            warnUnavailable(failure);
            return Capture.UNAVAILABLE;
        }
    }

    /** Whether a capture produced a hull, found nothing to draw, exceeded a limit, or could not read Sable. */
    public enum Outcome { CAPTURED, EMPTY, OVER_LIMIT, UNAVAILABLE }

    public record Capture(Outcome outcome, Model model) {
        private static final Capture EMPTY = new Capture(Outcome.EMPTY, null);
        private static final Capture OVER_LIMIT = new Capture(Outcome.OVER_LIMIT, null);
        private static final Capture UNAVAILABLE = new Capture(Outcome.UNAVAILABLE, null);

        public boolean overLimit() { return outcome == Outcome.OVER_LIMIT; }
    }

    public record Model(String id, List<Block> blocks, List<String> palette, List<Face> faces, List<Detail> details) {
        public Model {
            blocks = List.copyOf(blocks);
            palette = List.copyOf(palette);
            faces = List.copyOf(faces);
            details = List.copyOf(details);
        }
    }

    /** Lower corner of a unit block, in local axes relative to the current Sable physics pivot. */
    public record Block(double x, double y, double z, int r, int g, int b) {}

    /** Greedy face rectangle at its starting block's lower corner, with a palette material index. */
    public record Face(double x, double y, double z, int side, int u, int v, int r, int g, int b, int material) {}

    /** An installed block model anchored in the same pivot-local coordinates as a cube. */
    public record Detail(double x, double y, double z, int material) {}

    private static Capture mesh(PlotView view, Plot plot, UUID id) {
        var blocks = new ArrayList<Block>(Math.min(plot.cellCount(), MAX_LEGACY_BLOCKS));
        var details = new ArrayList<Detail>();
        var materials = new LinkedHashMap<String, Integer>();
        var states = new HashMap<BlockState, Integer>();
        var previewStates = new HashMap<BlockState, Boolean>();
        var planes = new ArrayList<TreeMap<Integer, TreeMap<Long, Paint>>>(SIDES.length);
        for (int side = 0; side < SIDES.length; side++) planes.add(new TreeMap<>());
        var pos = new BlockPos.MutableBlockPos();
        var neighbor = new BlockPos.MutableBlockPos();
        int occupied = 0;
        int surfaceCells = 0;
        boolean detailsFit = true;
        for (Region region : plot.regions()) {
            for (int y = region.minY(); y <= region.maxY(); y++) {
                for (int z = region.minZ(); z <= region.maxZ(); z++) {
                    for (int x = region.minX(); x <= region.maxX(); x++) {
                        pos.set(x, y, z);
                        BlockState state = region.chunk().getBlockState(pos);
                        if (state.isAir() || state.getBlock() instanceof LiquidBlock) continue;
                        boolean detailed = previewStates.computeIfAbsent(state, BlockMaterials::hasPreviewModel);
                        if (state.getRenderShape() == RenderShape.INVISIBLE && !detailed) continue;
                        boolean includeLegacy = ++occupied <= MAX_LEGACY_BLOCKS;
                        if (occupied == MAX_LEGACY_BLOCKS + 1) blocks.clear();
                        int sides = exposedSides(view, pos, neighbor, detailed, previewStates);
                        if (detailed && detailsFit && details.size() == MAX_DETAILS) {
                            details.clear();
                            detailsFit = false;
                        }
                        boolean includeDetail = detailed && detailsFit;
                        if (sides == 0 && !includeLegacy && !includeDetail) continue;
                        int rgb = color(view, pos, state);
                        if (includeLegacy) blocks.add(new Block(x - plot.pivotX(), y - plot.pivotY(), z - plot.pivotZ(),
                                rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255));
                        if (sides == 0 && !includeDetail) continue;
                        surfaceCells += Integer.bitCount(sides);
                        if (surfaceCells > MAX_SURFACE_CELLS) return Capture.OVER_LIMIT;
                        int material = states.computeIfAbsent(state, value ->
                                materials.computeIfAbsent(BlockMaterials.key(value), key -> materials.size()));
                        if (materials.size() > MAX_MATERIALS) return Capture.OVER_LIMIT;
                        if (includeDetail) details.add(new Detail(x - plot.pivotX(), y - plot.pivotY(), z - plot.pivotZ(),
                                material));
                        Paint paint = new Paint(rgb, material);
                        for (int index = 0; index < SIDES.length; index++) {
                            if ((sides & 1 << index) == 0) continue;
                            var axis = SIDES[index].getAxis();
                            int plane = coordinate(axis, x, y, z);
                            int u = axis == Direction.Axis.X ? z : x;
                            int v = axis == Direction.Axis.Y ? z : y;
                            planes.get(index).computeIfAbsent(plane, key -> new TreeMap<>()).put(cell(u, v), paint);
                        }
                    }
                }
            }
        }
        var faces = new ArrayList<Face>();
        for (int side = 0; side < SIDES.length; side++) {
            for (var plane : planes.get(side).entrySet()) {
                if (!merge(faces, plot, side, plane.getKey(), plane.getValue())) return Capture.OVER_LIMIT;
            }
        }
        return faces.isEmpty() ? Capture.EMPTY : new Capture(Outcome.CAPTURED, new Model(id.toString(), blocks,
                new ArrayList<>(materials.keySet()), faces, details));
    }

    private static int exposedSides(PlotView view, BlockPos pos, BlockPos.MutableBlockPos neighbor, boolean detailed,
            Map<BlockState, Boolean> previewStates) {
        int exposed = 0;
        for (int index = 0; index < SIDES.length; index++) {
            Direction side = SIDES[index];
            neighbor.set(pos.getX() + side.getStepX(), pos.getY() + side.getStepY(), pos.getZ() + side.getStepZ());
            var state = view.getBlockState(neighbor);
            if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
                exposed |= 1 << index;
                continue;
            }
            boolean neighborDetailed = previewStates.computeIfAbsent(state, BlockMaterials::hasPreviewModel);
            // A regular cube's face can be visible behind the smaller model next to it.
            if (neighborDetailed ? !detailed : state.getRenderShape() == RenderShape.INVISIBLE) exposed |= 1 << index;
        }
        return exposed;
    }

    private static boolean merge(List<Face> faces, Plot plot, int side, int plane, TreeMap<Long, Paint> remaining) {
        var axis = SIDES[side].getAxis();
        while (!remaining.isEmpty()) {
            if (faces.size() == MAX_FACES) return false;
            var first = remaining.firstEntry();
            int u = (int) (long) first.getKey() ^ Integer.MIN_VALUE;
            int v = (int) (first.getKey() >> 32);
            Paint paint = first.getValue();
            int width = 1;
            while (paint.equals(remaining.get(cell(u + width, v)))) width++;
            int height = 1;
            while (matches(remaining, paint, u, v + height, width)) height++;
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width; column++) remaining.remove(cell(u + column, v + row));
            }

            // Inverse of the axis projection. Positive faces stay attached to the same lower-corner cell.
            int x = axis == Direction.Axis.X ? plane : u;
            int y = axis == Direction.Axis.Y ? plane : v;
            int z = axis == Direction.Axis.Z ? plane : axis == Direction.Axis.Y ? v : u;
            int rgb = paint.rgb();
            faces.add(new Face(x - plot.pivotX(), y - plot.pivotY(), z - plot.pivotZ(), side, width, height,
                    rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, paint.material()));
        }
        return true;
    }

    private static boolean matches(Map<Long, Paint> remaining, Paint paint, int u, int v, int width) {
        for (int column = 0; column < width; column++) {
            if (!paint.equals(remaining.get(cell(u + column, v)))) return false;
        }
        return true;
    }

    private static long cell(int u, int v) {
        // Natural key order visits signed V then signed U. Traversal and output remain stable.
        return (long) v << 32 | Integer.toUnsignedLong(u ^ Integer.MIN_VALUE);
    }

    private static int coordinate(Direction.Axis axis, int x, int y, int z) {
        return switch (axis) {
            case X -> x;
            case Y -> y;
            case Z -> z;
        };
    }

    private record Paint(int rgb, int material) {}

    private static int color(PlotView view, BlockPos pos, BlockState state) {
        try {
            var color = state.getMapColor(view, pos);
            if (color == null || color == MapColor.NONE) return UNCOLORED_RGB;
            // MapColor returns ABGR, while the model uses RGB components.
            int abgr = color.calculateRGBColor(MapColor.Brightness.HIGH);
            return (abgr & 255) << 16 | (abgr & 0xff00) | (abgr >>> 16 & 255);
        } catch (RuntimeException unavailableColor) {
            return UNCOLORED_RGB;
        }
    }

    private static final class Installed {
        private static final Access ACCESS = Access.resolve();
    }

    private record Access(MethodHandle getContainer, MethodHandle getSubLevel, MethodHandle isRemoved,
            MethodHandle getPlot, MethodHandle logicalPose, MethodHandle rotationPoint, MethodHandle scale,
            MethodHandle getLoadedChunks, MethodHandle getChunk, MethodHandle getChunkBounds, BoundsAccess bounds) {
        private static Access resolve() {
            try {
                var container = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
                var serverContainer = Class.forName("dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer");
                var subLevel = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
                var subLevelAccess = Class.forName("dev.ryanhcode.sable.companion.SubLevelAccess");
                var pose = Class.forName("dev.ryanhcode.sable.companion.math.Pose3dc");
                var plot = Class.forName("dev.ryanhcode.sable.sublevel.plot.LevelPlot");
                var chunkHolder = Class.forName("dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder");
                var box = Class.forName("dev.ryanhcode.sable.companion.math.BoundingBox3ic");
                var lookup = MethodHandles.lookup();
                // Select the server overload without reflecting on Sable's client-only overloads.
                return new Access(lookup.findStatic(container, "getContainer", MethodType.methodType(serverContainer, ServerLevel.class)),
                        lookup.findVirtual(container, "getSubLevel", MethodType.methodType(subLevel, UUID.class)),
                        lookup.findVirtual(subLevel, "isRemoved", MethodType.methodType(boolean.class)),
                        lookup.findVirtual(subLevel, "getPlot", MethodType.methodType(plot)),
                        lookup.findVirtual(subLevelAccess, "logicalPose", MethodType.methodType(pose)),
                        lookup.findVirtual(pose, "rotationPoint", MethodType.methodType(Vector3dc.class)),
                        lookup.findVirtual(pose, "scale", MethodType.methodType(Vector3dc.class)),
                        lookup.findVirtual(plot, "getLoadedChunks", MethodType.methodType(Collection.class)),
                        lookup.findVirtual(chunkHolder, "getChunk", MethodType.methodType(LevelChunk.class)),
                        lookup.findVirtual(chunkHolder, "getBoundingBox", MethodType.methodType(box)),
                        BoundsAccess.resolve(lookup, box));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                warnUnavailable(failure);
                return null;
            }
        }

        /** Reads the resident plot. Only the chunk and cell limits report an oversized hull. */
        private PlotLookup plot(Object container, UUID id, int cellLimit) throws Throwable {
            Object subLevel = getSubLevel.invoke(container, id);
            if (subLevel == null || (boolean) isRemoved.invoke(subLevel)) return PlotLookup.NONE;
            Object pose = logicalPose.invoke(subLevel);
            if (pose == null || !(rotationPoint.invoke(pose) instanceof Vector3dc pivot)
                    || !Double.isFinite(pivot.x()) || !Double.isFinite(pivot.y()) || !Double.isFinite(pivot.z())
                    || !(scale.invoke(pose) instanceof Vector3dc factor)
                    || factor.x() != 1.0 || factor.y() != 1.0 || factor.z() != 1.0) return PlotLookup.NONE;
            Object plot = getPlot.invoke(subLevel);
            if (!(getLoadedChunks.invoke(plot) instanceof Collection<?> holders)) return PlotLookup.NONE;
            if (holders.size() > MAX_PLOT_CHUNKS) return PlotLookup.OVERSIZED;

            var regions = new ArrayList<Region>(holders.size());
            var chunks = new HashMap<Long, LevelChunk>();
            int cells = 0;
            for (Object holder : holders) {
                if (!(getChunk.invoke(holder) instanceof LevelChunk chunk)) return PlotLookup.NONE;
                chunks.put(chunk.getPos().toLong(), chunk);
                var localBounds = getChunkBounds.invoke(holder);
                if (localBounds == null) continue;
                var region = bounds.region(chunk, localBounds);
                if (region == null) return PlotLookup.NONE;
                if (region.cells() > cellLimit - cells) return PlotLookup.OVERSIZED;
                cells += region.cells();
                regions.add(region);
            }
            regions.sort(Comparator.comparingInt(Region::minX).thenComparingInt(Region::minZ));
            return new PlotLookup(new Plot(pivot.x(), pivot.y(), pivot.z(), chunks, regions, cells), false);
        }
    }

    private record BoundsAccess(MethodHandle minX, MethodHandle minY, MethodHandle minZ, MethodHandle maxX,
            MethodHandle maxY, MethodHandle maxZ) {
        private static BoundsAccess resolve(MethodHandles.Lookup lookup, Class<?> box) throws ReflectiveOperationException {
            var type = MethodType.methodType(int.class);
            return new BoundsAccess(lookup.findVirtual(box, "minX", type), lookup.findVirtual(box, "minY", type),
                    lookup.findVirtual(box, "minZ", type), lookup.findVirtual(box, "maxX", type),
                    lookup.findVirtual(box, "maxY", type), lookup.findVirtual(box, "maxZ", type));
        }

        private Region region(LevelChunk chunk, Object box) throws Throwable {
            int x0 = (int) minX.invoke(box), y0 = (int) minY.invoke(box), z0 = (int) minZ.invoke(box);
            int x1 = (int) maxX.invoke(box), y1 = (int) maxY.invoke(box), z1 = (int) maxZ.invoke(box);
            if (x0 < 0 || x0 > x1 || x1 >= 16 || z0 < 0 || z0 > z1 || z1 >= 16
                    || y0 < chunk.getMinBuildHeight() || y0 > y1 || y1 >= chunk.getMaxBuildHeight()) return null;
            int x = chunk.getPos().getMinBlockX();
            int z = chunk.getPos().getMinBlockZ();
            return new Region(chunk, x + x0, y0, z + z0, x + x1, y1, z + z1);
        }
    }

    private record Plot(double pivotX, double pivotY, double pivotZ, Map<Long, LevelChunk> chunks,
            List<Region> regions, int cellCount) {}

    private record PlotLookup(Plot plot, boolean oversized) {
        private static final PlotLookup NONE = new PlotLookup(null, false);
        private static final PlotLookup OVERSIZED = new PlotLookup(null, true);
    }

    private record Region(LevelChunk chunk, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        private int cells() { return (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1); }
    }

    /**
     * Only the plot chunks obtained from its resident holders are visible to queries. Used by one meshing pass on
     * the server thread. Neighbor lookups mostly stay in one chunk, so the last chunk is kept without a map lookup.
     */
    private static final class PlotView implements BlockGetter {
        private final Map<Long, LevelChunk> chunks;
        private final int minY;
        private final int height;
        private boolean cached;
        private long lastKey;
        private LevelChunk lastChunk;

        private PlotView(Map<Long, LevelChunk> chunks, int minY, int height) {
            this.chunks = chunks;
            this.minY = minY;
            this.height = height;
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        @Override public BlockState getBlockState(BlockPos pos) {
            long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
            if (!cached || key != lastKey) {
                lastChunk = chunks.get(key);
                lastKey = key;
                cached = true;
            }
            return lastChunk == null ? Blocks.VOID_AIR.defaultBlockState() : lastChunk.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getMinBuildHeight() { return minY; }
        @Override public int getHeight() { return height; }
    }

    private static void warnUnavailable(Throwable failure) {
        if (WARNED.compareAndSet(false, true)) LOGGER.warn("Observatory cannot read some Sable map geometry", failure);
    }
}
