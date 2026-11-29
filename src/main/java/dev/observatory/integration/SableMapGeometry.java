package dev.observatory.integration;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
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

/** Bounded, read-only block silhouettes for Sable sub-levels already loaded in a parent level. */
public final class SableMapGeometry {
    private static final Logger LOGGER = LoggerFactory.getLogger(SableMapGeometry.class);
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final int MAX_MODELS = 8;
    private static final int MAX_BLOCKS = 1_024;
    private static final int MAX_PLOT_CHUNKS = 32;
    private static final int MAX_BATCH_CELLS = 24_576;
    private static final int UNCOLORED_RGB = 0x708090;
    private static final Direction[] SIDES = Direction.values();

    private SableMapGeometry() {}

    /** Requests geometry for at most eight loaded IDs on the parent level's owning server thread. */
    public static List<Model> read(ServerLevel level, Set<UUID> ids) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Sable geometry requires the owning server thread");
        if (ids.isEmpty() || !OptionalIntegrations.isModLoaded("aeronautics")
                || !OptionalIntegrations.isModLoaded("sable")) return List.of();
        var access = Installed.ACCESS;
        if (access == null) return List.of();
        var models = new ArrayList<Model>();
        try {
            Object container = access.getContainer.invoke(level);
            if (container == null) return List.of();
            int examined = 0;
            int remainingCells = MAX_BATCH_CELLS;
            for (UUID id : ids) {
                if (examined++ >= MAX_MODELS || remainingCells == 0) break;
                try {
                    var plot = access.plot(container, id, remainingCells);
                    if (plot == null) continue;
                    remainingCells -= plot.cellCount();
                    var view = new PlotView(plot.chunks(), level.getMinBuildHeight(), level.getHeight());
                    var blocks = sample(view, plot, id);
                    if (!blocks.isEmpty()) models.add(new Model(id.toString(), blocks));
                } catch (RuntimeException | LinkageError failure) {
                    // One plot's incompatible block state should not take down other shapes.
                    warnUnavailable(failure);
                }
            }
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            warnUnavailable(failure);
        }
        return List.copyOf(models);
    }

    public record Model(String id, List<Block> blocks) {
        public Model { blocks = List.copyOf(blocks); }
    }

    /** Lower corner of a unit block, in local axes relative to the current Sable physics pivot. */
    public record Block(double x, double y, double z, int r, int g, int b) {}

    private static List<Block> sample(PlotView view, Plot plot, UUID id) {
        var blocks = new ArrayList<Block>(Math.min(plot.cellCount(), MAX_BLOCKS));
        // Keep the exterior sample stable across refreshes when the plot contents are unchanged.
        var random = new Random(id.getMostSignificantBits() ^ id.getLeastSignificantBits());
        var pos = new BlockPos.MutableBlockPos();
        var neighbor = new BlockPos.MutableBlockPos();
        int visible = 0;
        for (Region region : plot.regions()) {
            for (int y = region.minY(); y <= region.maxY(); y++) {
                for (int z = region.minZ(); z <= region.maxZ(); z++) {
                    for (int x = region.minX(); x <= region.maxX(); x++) {
                        pos.set(x, y, z);
                        BlockState state = region.chunk().getBlockState(pos);
                        if (state.isAir() || state.getRenderShape() == RenderShape.INVISIBLE
                                || state.getBlock() instanceof LiquidBlock || !exposed(view, pos, neighbor)) continue;
                        int index = ++visible <= MAX_BLOCKS ? visible - 1 : random.nextInt(visible);
                        if (index >= MAX_BLOCKS) continue;
                        int rgb = color(view, pos, state);
                        var block = new Block(x - plot.pivotX(), y - plot.pivotY(), z - plot.pivotZ(),
                                rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255);
                        if (index == blocks.size()) blocks.add(block);
                        else blocks.set(index, block);
                    }
                }
            }
        }
        return blocks;
    }

    private static boolean exposed(PlotView view, BlockPos pos, BlockPos.MutableBlockPos neighbor) {
        for (var side : SIDES) {
            neighbor.set(pos.getX() + side.getStepX(), pos.getY() + side.getStepY(), pos.getZ() + side.getStepZ());
            if (!view.getBlockState(neighbor).isSolidRender(view, neighbor)) return true;
        }
        return false;
    }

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

        private Plot plot(Object container, UUID id, int cellLimit) throws Throwable {
            Object subLevel = getSubLevel.invoke(container, id);
            if (subLevel == null || (boolean) isRemoved.invoke(subLevel)) return null;
            Object pose = logicalPose.invoke(subLevel);
            if (pose == null || !(rotationPoint.invoke(pose) instanceof Vector3dc pivot)
                    || !Double.isFinite(pivot.x()) || !Double.isFinite(pivot.y()) || !Double.isFinite(pivot.z())
                    || !(scale.invoke(pose) instanceof Vector3dc factor)
                    || factor.x() != 1.0 || factor.y() != 1.0 || factor.z() != 1.0) return null;
            Object plot = getPlot.invoke(subLevel);
            if (!(getLoadedChunks.invoke(plot) instanceof Collection<?> holders) || holders.size() > MAX_PLOT_CHUNKS) return null;

            var regions = new ArrayList<Region>(holders.size());
            var chunks = new HashMap<Long, LevelChunk>();
            int cells = 0;
            for (Object holder : holders) {
                if (!(getChunk.invoke(holder) instanceof LevelChunk chunk)) return null;
                chunks.put(chunk.getPos().toLong(), chunk);
                var localBounds = getChunkBounds.invoke(holder);
                if (localBounds == null) continue;
                var region = bounds.region(chunk, localBounds);
                if (region == null || region.cells() > cellLimit - cells) return null;
                cells += region.cells();
                regions.add(region);
            }
            return new Plot(pivot.x(), pivot.y(), pivot.z(), chunks, regions, cells);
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

    private record Region(LevelChunk chunk, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        private int cells() { return (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1); }
    }

    /** Only the plot chunks obtained from its resident holders are visible to queries. */
    private record PlotView(Map<Long, LevelChunk> chunks, int minY, int height) implements BlockGetter {
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        @Override public BlockState getBlockState(BlockPos pos) {
            var chunk = chunks.get(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
            return chunk == null ? Blocks.VOID_AIR.defaultBlockState() : chunk.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public int getMinBuildHeight() { return minY; }
        @Override public int getHeight() { return height; }
    }

    private static void warnUnavailable(Throwable failure) {
        if (WARNED.compareAndSet(false, true)) LOGGER.warn("Observatory cannot read some Sable map geometry", failure);
    }
}
