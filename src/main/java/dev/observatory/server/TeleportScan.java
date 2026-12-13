package dev.observatory.server;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.TeleportData.Cell;
import dev.observatory.model.TeleportData.Kind;
import dev.observatory.model.TeleportData.Layer;
import dev.observatory.model.TeleportData.Status;
import dev.observatory.model.TeleportData.View;
import dev.observatory.model.TeleportData;
import dev.observatory.teleport.BodyCuts;
import dev.observatory.teleport.Descent;
import dev.observatory.teleport.LandingTally.Outcome;
import dev.observatory.teleport.LandingTally;
import dev.observatory.teleport.TeleportDraw;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The teleport check for one enderman. See docs/ENDERMEN.md and ADR 0034.
 *
 * <p>On the server thread, in slices, it follows every column the teleport can draw: the two
 * downward searches of {@link Descent}, then whether the body fits where it comes down, tested the
 * way {@code LivingEntity.randomTeleport} does with {@code noCollision} and {@code containsAnyLiquid}.
 * Each column is cut where the result can change ({@link BodyCuts}), and each piece is weighted by its
 * exact share of the even draw ({@link TeleportDraw}). Blocks are read through {@link
 * WorldAreaScan.LoadedTerrain}, which never loads a chunk; entity boxes are read once when the check
 * starts. Nothing here moves the enderman, changes its target, carried block, AI or random source,
 * or fires the teleport event.
 */
final class TeleportScan {
    private static final int MAX_ENTITY_SAMPLE = 512;
    private static final double EPSILON = 1.0E-7;

    private final UUID mob;
    private final String type;
    private final Point start;
    @Nullable private final ServerLevel level;
    @Nullable private final WorldAreaScan.LoadedTerrain terrain;
    @Nullable private final EnderMan enderman;
    private final double half, height;
    private final int minY;
    private final List<AABB> colliders;
    private final boolean entitiesComplete;
    private final List<Work> layers = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private boolean partialShapes;
    private volatile View result;
    private volatile boolean cancelled;

    private TeleportScan(UUID mob, String type, Point start, View result) {
        this.mob = mob;
        this.type = type;
        this.start = start;
        this.level = null;
        this.terrain = null;
        this.enderman = null;
        this.half = this.height = 0;
        this.minY = 0;
        this.colliders = List.of();
        this.entitiesComplete = true;
        this.result = result;
    }

    private TeleportScan(ServerLevel level, EnderMan enderman, @Nullable LivingEntity viewer) {
        this.mob = enderman.getUUID();
        this.type = BuiltInRegistries.ENTITY_TYPE.getKey(enderman.getType()).toString();
        this.start = new Point(enderman.getX(), enderman.getY(), enderman.getZ());
        this.level = level;
        this.terrain = new WorldAreaScan.LoadedTerrain(level, null, 0);
        this.enderman = enderman;
        this.half = enderman.getBbWidth() / 2.0;
        this.height = enderman.getBbHeight();
        this.minY = level.getMinBuildHeight();
        var random = TeleportDraw.random(enderman.getX(), enderman.getY(), enderman.getZ());
        layers.add(new Work(Kind.RANDOM, random, null, false));
        // Only EndermanLookForPlayerGoal teleports toward a target, and only toward a player it chases.
        LivingEntity target = enderman.getTarget();
        boolean hypothetical = !(target instanceof Player);
        LivingEntity toward = hypothetical ? viewer : target;
        if (toward != null && toward.level() == level) {
            var chase = TeleportDraw.chase(enderman.getX(), enderman.getY(), enderman.getY(0.5), enderman.getZ(),
                    toward.getX(), toward.getEyeY(), toward.getZ());
            if (chase != null) layers.add(new Work(Kind.CHASE, chase, toward.getName().getString(), hypothetical));
        }
        // Entities that the body could touch anywhere in any drawn square.
        AABB reach = null;
        for (Work work : layers) {
            var draw = work.draw;
            var box = new AABB(draw.minX(), draw.lowestBlock() - InspectionLimits.MAX_TELEPORT_DESCENT, draw.minZ(),
                    draw.maxX(), draw.highestBlock() + 1 + height, draw.maxZ()).inflate(half + 1);
            reach = reach == null ? box : reach.minmax(box);
        }
        var found = new ArrayList<Entity>();
        level.getEntities(EntityTypeTest.forClass(Entity.class), reach, EntitySelector.NO_SPECTATORS, found, MAX_ENTITY_SAMPLE);
        var boxes = new ArrayList<AABB>();
        for (Entity entity : found) {
            if (entity == enderman || entity.isRemoved()) continue;
            if (enderman.canCollideWith(entity)) boxes.add(entity.getBoundingBox());
        }
        this.colliders = List.copyOf(boxes);
        this.entitiesComplete = found.size() < MAX_ENTITY_SAMPLE;
    }

    static TeleportScan unavailable(UUID mob, String type, BlockPos at, Status status, String note) {
        var point = new Point(at.getX(), at.getY(), at.getZ());
        return new TeleportScan(mob, type, point, View.unavailable(status, mob, type, point, note));
    }

    /**
     * Starts a check of {@code enderman}. {@code viewer} is what a chase is worked out toward when the
     * enderman has no target of its own.
     */
    static TeleportScan of(ServerLevel level, EnderMan enderman, @Nullable LivingEntity viewer) {
        return new TeleportScan(level, enderman, viewer);
    }

    /** One draw's outcome and, when it gets as far as a body test, the feet height it was tested at. */
    record Prediction(Outcome outcome, double feet) {}

    /**
     * Server thread: what one draw at exactly {@code (x, y, z)} does, by the same descent and body test the
     * shares are built from, without the integration across the column. For parity tests against the engine.
     */
    Prediction predict(double x, double y, double z) {
        int bx = Mth.floor(x), bz = Mth.floor(z);
        if (terrain.chunk(bx >> 4, bz >> 4) == null) return new Prediction(Outcome.UNKNOWN, Double.NaN);
        int drawn = Mth.floor(y);
        var column = new ColumnReader(bx, bz, drawn - 1 - InspectionLimits.MAX_TELEPORT_DESCENT, drawn);
        var descent = Descent.of(column, y, minY);
        if (!descent.landed()) {
            return new Prediction(switch (descent.fail()) {
                case NO_FLOOR -> Outcome.NO_FLOOR;
                case WATER_FLOOR -> Outcome.WATER_FLOOR;
                case UNKNOWN -> Outcome.UNKNOWN;
            }, Double.NaN);
        }
        double feet = y - descent.steps();
        var body = new BodyFit(bx, bz, feet);
        return new Prediction(body.missing ? Outcome.UNKNOWN : body.test(x, z), feet);
    }

    BlockPos anchor() { return BlockPos.containing(start.x(), start.y(), start.z()); }

    UUID mob() { return mob; }

    boolean running() { return result == null; }

    void cancel() { cancelled = true; }

    /** Server thread: follows columns until the deadline, then adds up the result when every layer is done. */
    void advance(long deadline) {
        if (result != null || cancelled) return;
        for (Work work : layers) {
            while (!work.done() && System.nanoTime() < deadline) work.column();
            if (!work.done()) return;
        }
        result = finish();
    }

    View snapshot() {
        View done = result;
        if (done != null) return done;
        long total = 0, finished = 0;
        for (Work work : layers) {
            total += work.columns();
            finished += work.index;
        }
        int progress = total == 0 ? 0 : (int) Math.min(99, finished * 100 / total);
        return new View(Status.SCANNING, 0, 0, mob, type, start, progress, null, null, List.of());
    }

    private View finish() {
        Layer random = null, chase = null;
        boolean truncated = false;
        for (Work work : layers) {
            int cap = work.kind == Kind.RANDOM ? InspectionLimits.MAX_TELEPORT_CELLS : InspectionLimits.MAX_CHASE_CELLS;
            Layer layer = work.layer(cap);
            truncated |= layer.cells().size() < layer.allCells();
            if (work.kind == Kind.RANDOM) random = layer;
            else chase = layer;
        }
        var all = new ArrayList<String>();
        if (random != null && random.unknown() > 0.0005) {
            all.add(percent(random.unknown()) + " of random draws reach chunks that aren't loaded or drops deeper than "
                    + InspectionLimits.MAX_TELEPORT_DESCENT + " blocks. The game loads such a chunk to look, so their result is unknown here.");
        }
        if (truncated) all.add("Only the landing blocks with the highest odds are drawn.");
        if (chase != null && chase.hypothetical()) {
            all.add("It isn't chasing a player: the chase is worked out toward you, as if it were chasing you.");
        }
        if (partialShapes) all.add("Slabs, fences and other partial shapes are tested at quarter-block steps, so odds beside them are close, not exact.");
        if (!entitiesComplete) all.add("More than " + MAX_ENTITY_SAMPLE + " entities nearby; some boats or other solid entities may be missed.");
        all.add("Follows the vanilla rules. A mod can cancel or move a teleport through its teleport event.");
        all.addAll(notes);
        if (all.size() > InspectionLimits.MAX_TELEPORT_NOTES) all.subList(InspectionLimits.MAX_TELEPORT_NOTES, all.size()).clear();
        all.replaceAll(InspectionLimits::text);
        return new View(Status.READY, 0, 0, mob, type, start, 100, random, chase, all);
    }

    private static String percent(double share) {
        return share >= 0.1 ? Math.round(share * 100) + "%" : String.format(java.util.Locale.ROOT, "%.1f%%", share * 100);
    }

    /** One kind of teleport, worked out a column at a time. */
    private final class Work {
        final Kind kind;
        final TeleportDraw draw;
        @Nullable final String target;
        final boolean hypothetical;
        final LandingTally tally = new LandingTally();
        final int firstX, firstZ, width, depth;
        int index;

        Work(Kind kind, TeleportDraw draw, @Nullable String target, boolean hypothetical) {
            this.kind = kind;
            this.draw = draw;
            this.target = target;
            this.hypothetical = hypothetical;
            firstX = draw.firstColumnX();
            firstZ = draw.firstColumnZ();
            width = draw.lastColumnX() - firstX + 1;
            depth = draw.lastColumnZ() - firstZ + 1;
        }

        int columns() { return width * depth; }

        boolean done() { return index >= columns(); }

        void column() {
            int bx = firstX + index % width, bz = firstZ + index / width;
            index++;
            double columnShare = draw.shareX(bx, bx + 1) * draw.shareZ(bz, bz + 1);
            if (!(columnShare > 0)) return;
            double drawShare = columnShare * draw.heightShare();
            if (terrain.chunk(bx >> 4, bz >> 4) == null) {
                tally.add(Outcome.UNKNOWN, null, columnShare);
                return;
            }
            var column = new ColumnReader(bx, bz, draw.lowestBlock() - 1 - InspectionLimits.MAX_TELEPORT_DESCENT, draw.highestBlock());
            // Draws that come down to the same feet height share one body test.
            var counts = new java.util.TreeMap<Integer, Integer>();
            for (int i = 0; i < draw.offsets(); i++) {
                var descent = Descent.of(column, draw.height(i), minY);
                if (descent.landed()) {
                    counts.merge(descent.steps() - i, 1, Integer::sum);
                    continue;
                }
                tally.add(switch (descent.fail()) {
                    case NO_FLOOR -> Outcome.NO_FLOOR;
                    case WATER_FLOOR -> Outcome.WATER_FLOOR;
                    case UNKNOWN -> Outcome.UNKNOWN;
                }, null, drawShare);
            }
            for (var entry : counts.entrySet()) {
                // Feet height = drawn height - steps = baseY + first - (steps - i).
                double feet = draw.height(0) - entry.getKey();
                fit(bx, bz, feet, columnShare * draw.heightShare() * entry.getValue());
            }
        }

        private void fit(int bx, int bz, double feet, double share) {
            var body = new BodyFit(bx, bz, feet);
            var key = new LandingTally.Key(bx, Mth.floor(feet), bz);
            if (body.missing) {
                tally.add(Outcome.UNKNOWN, null, share);
                return;
            }
            var cutsX = new BodyCuts(half, body.partial);
            var cutsZ = new BodyCuts(half, body.partial);
            for (AABB box : body.nearby) {
                cutsX.box(box.minX, box.maxX, half, bx);
                cutsZ.box(box.minZ, box.maxZ, half, bz);
            }
            var stripsX = draw.stripsX(bx, cutsX.toArray());
            var stripsZ = draw.stripsZ(bz, cutsZ.toArray());
            double columnShare = draw.shareX(bx, bx + 1) * draw.shareZ(bz, bz + 1);
            for (int i = 0; i < stripsX.size(); i++) {
                double sx = stripsX.shares()[i];
                if (!(sx > 0)) continue;
                for (int j = 0; j < stripsZ.size(); j++) {
                    double sz = stripsZ.shares()[j];
                    if (!(sz > 0)) continue;
                    Outcome outcome = body.test(stripsX.points()[i], stripsZ.points()[j]);
                    tally.add(outcome, key, share * sx * sz / columnShare);
                }
            }
        }

        Layer layer(int cap) {
            double landedScale = 0, failedScale = 0;
            for (var spot : tally.spots().values()) {
                landedScale = Math.max(landedScale, spot.landed());
                failedScale = Math.max(failedScale, spot.failed());
            }
            var cells = new ArrayList<Cell>(tally.spots().size());
            for (var entry : tally.spots().entrySet()) {
                var spot = entry.getValue();
                int flags = (spot.failures() & LandingTally.FAILED_BLOCKED) != 0 ? TeleportData.CELL_FAILED_BLOCKED : 0;
                if ((spot.failures() & LandingTally.FAILED_LIQUID) != 0) flags |= TeleportData.CELL_FAILED_LIQUID;
                var key = entry.getKey();
                cells.add(new Cell(key.x(), key.y(), key.z(), TeleportData.scaled(spot.landed(), landedScale),
                        TeleportData.scaled(spot.failed(), failedScale), flags));
            }
            int all = cells.size();
            cells.sort(Comparator.comparingInt(Cell::landed).reversed().thenComparing(Comparator.comparingInt(Cell::failed).reversed())
                    .thenComparingInt(Cell::y).thenComparingInt(Cell::x).thenComparingInt(Cell::z));
            if (all > cap) cells.subList(cap, all).clear();
            return new Layer(kind, new Point(draw.centreX(), draw.baseY(), draw.centreZ()), (float) draw.half(), draw.firstOffset(),
                    draw.offsets(), target, hypothetical, share(Outcome.LANDED), share(Outcome.NO_FLOOR), share(Outcome.WATER_FLOOR),
                    share(Outcome.BLOCKED), share(Outcome.LIQUID), share(Outcome.UNKNOWN), (float) Math.min(1, landedScale),
                    (float) Math.min(1, failedScale), cells, all);
        }

        private float share(Outcome outcome) { return (float) Math.clamp(tally.total(outcome), 0, 1); }
    }

    /** One column's blocks for {@link Descent}, read once each and only when asked. */
    private final class ColumnReader implements Descent.Column {
        private final int x, z, low, top;
        private final byte[] kinds;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        ColumnReader(int x, int z, int low, int top) {
            this.x = x;
            this.z = z;
            this.low = Math.max(minY, low);
            this.top = top;
            this.kinds = new byte[Math.max(0, top - this.low + 1)];
            java.util.Arrays.fill(kinds, (byte) -1);
        }

        @Override
        public byte at(int y) {
            if (y > top) return classify(y);
            if (y < low) return y < minY ? Descent.PASSABLE : Descent.UNKNOWN;
            byte kind = kinds[y - low];
            if (kind < 0) kinds[y - low] = kind = classify(y);
            return kind;
        }

        private byte classify(int y) {
            terrain.beginSample();
            BlockState state = terrain.getBlockState(pos.set(x, y, z));
            if (terrain.hasMissingData()) return Descent.UNKNOWN;
            if (!state.blocksMotion()) return Descent.PASSABLE;
            return state.getFluidState().is(FluidTags.WATER) ? Descent.SOLID_WATER : Descent.SOLID;
        }
    }

    /**
     * The blocks and entities a body coming down at {@code feet} in one column could meet, read once. {@link
     * #test} then answers for one position across the column as {@code noCollision} and {@code containsAnyLiquid}
     * would, with the collision context of an enderman standing there.
     */
    private final class BodyFit {
        final int x0, y0, z0, sizeX, sizeY, sizeZ;
        final double feet;
        final VoxelShape[] shapes;
        final boolean[] large, piston, fluid;
        final List<AABB> nearby = new ArrayList<>();
        boolean missing, partial;

        BodyFit(int bx, int bz, double feet) {
            this.feet = feet;
            double minX = bx - half, maxX = bx + 1 + half, minZ = bz - half, maxZ = bz + 1 + half;
            x0 = Mth.floor(minX - EPSILON) - 1;
            y0 = Mth.floor(feet - EPSILON) - 1;
            z0 = Mth.floor(minZ - EPSILON) - 1;
            sizeX = Mth.floor(maxX + EPSILON) + 1 - x0 + 1;
            sizeY = Mth.floor(feet + height + EPSILON) + 1 - y0 + 1;
            sizeZ = Mth.floor(maxZ + EPSILON) + 1 - z0 + 1;
            int count = sizeX * sizeY * sizeZ;
            shapes = new VoxelShape[count];
            large = new boolean[count];
            piston = new boolean[count];
            fluid = new boolean[count];
            ItemStack held = enderman.getMainHandItem();
            Predicate<FluidState> stands = enderman::canStandOnFluid;
            var context = new EntityCollisionContext(false, feet, held, stands, enderman) {};
            var pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < sizeX; i++) {
                for (int j = 0; j < sizeY; j++) {
                    for (int k = 0; k < sizeZ; k++) {
                        int n = (i * sizeY + j) * sizeZ + k;
                        pos.set(x0 + i, y0 + j, z0 + k);
                        terrain.beginSample();
                        BlockState state = terrain.getBlockState(pos);
                        if (terrain.hasMissingData()) {
                            missing = true;
                            return;
                        }
                        VoxelShape shape = state.getCollisionShape(terrain, pos, context);
                        if (terrain.hasMissingData()) {
                            missing = true;
                            return;
                        }
                        shapes[n] = shape;
                        large[n] = state.hasLargeCollisionShape();
                        piston[n] = state.is(Blocks.MOVING_PISTON);
                        fluid[n] = !state.getFluidState().isEmpty();
                        if (!shape.isEmpty() && shape != Shapes.block()) partial = true;
                    }
                }
            }
            if (partial) partialShapes = true;
            var area = new AABB(minX, feet, minZ, maxX, feet + height, maxZ).inflate(EPSILON);
            for (AABB box : colliders) if (box.intersects(area)) nearby.add(box);
        }

        LandingTally.Outcome test(double x, double z) {
            var box = new AABB(x - half, feet, z - half, x + half, feet + height, z + half);
            if (blocked(box)) return Outcome.BLOCKED;
            var touching = box.inflate(EPSILON);
            for (AABB collider : nearby) if (collider.intersects(touching)) return Outcome.BLOCKED;
            WorldBorder border = level.getWorldBorder();
            if (border.isWithinBounds(x, z, 1.0) && !border.isWithinBounds(box)) return Outcome.BLOCKED;
            for (int i = Mth.floor(box.minX); i < Mth.ceil(box.maxX); i++) {
                for (int j = Mth.floor(box.minY); j < Mth.ceil(box.maxY); j++) {
                    for (int k = Mth.floor(box.minZ); k < Mth.ceil(box.maxZ); k++) {
                        if (fluid[index(i, j, k)]) return Outcome.LIQUID;
                    }
                }
            }
            return Outcome.LANDED;
        }

        /** {@code BlockCollisions} over the cache: the cursor's outer ring only counts tall shapes and moving pistons. */
        private boolean blocked(AABB box) {
            int minX = Mth.floor(box.minX - EPSILON) - 1, maxX = Mth.floor(box.maxX + EPSILON) + 1;
            int minY = Mth.floor(box.minY - EPSILON) - 1, maxY = Mth.floor(box.maxY + EPSILON) + 1;
            int minZ = Mth.floor(box.minZ - EPSILON) - 1, maxZ = Mth.floor(box.maxZ + EPSILON) + 1;
            for (int i = minX; i <= maxX; i++) {
                for (int j = minY; j <= maxY; j++) {
                    for (int k = minZ; k <= maxZ; k++) {
                        int edges = (i == minX || i == maxX ? 1 : 0) + (j == minY || j == maxY ? 1 : 0) + (k == minZ || k == maxZ ? 1 : 0);
                        if (edges == 3) continue;
                        int n = index(i, j, k);
                        if (edges == 1 && !large[n] || edges == 2 && !piston[n]) continue;
                        VoxelShape shape = shapes[n];
                        if (shape.isEmpty()) continue;
                        if (shape == Shapes.block()) {
                            if (box.intersects(i, j, k, i + 1.0, j + 1.0, k + 1.0)) return true;
                        } else {
                            for (AABB part : shape.toAabbs()) if (part.move(i, j, k).intersects(box)) return true;
                        }
                    }
                }
            }
            return false;
        }

        private int index(int x, int y, int z) {
            int i = x - x0, j = y - y0, k = z - z0;
            if (i < 0 || j < 0 || k < 0 || i >= sizeX || j >= sizeY || k >= sizeZ) {
                throw new IllegalStateException("Body test outside its cached blocks");
            }
            return (i * sizeY + j) * sizeZ + k;
        }
    }
}
