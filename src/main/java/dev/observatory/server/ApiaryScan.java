package dev.observatory.server;

import dev.observatory.bees.ApiarySeed;
import dev.observatory.bees.BeeRules;
import dev.observatory.bees.BeeSimulation;
import dev.observatory.flight.Airspace;
import dev.observatory.flight.FlightFlood;
import dev.observatory.flight.RandomTargets.Cell;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.server.pathing.AirspaceCapture;
import dev.observatory.server.pathing.FlyRules;
import dev.observatory.server.pathing.LoadedTerrain;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.AABB;

/**
 * The bee check around a clicked beehive or bee nest. See docs/BEES.md and ADR 0024.
 *
 * <p>On the server thread it reads the hives, the loaded bees and, in budgeted slices, the
 * terrain around the hive. Nothing is changed: hive contents are read through their saved form,
 * no bee or path is touched, and no chunk is loaded. Once the terrain is copied, a background
 * thread works out the bees' flight rules, the airspace reachable from the hive fronts, and a
 * model of the bees over several days, using only that copy.
 */
final class ApiaryScan {
    static final int DAYS = 3;
    private static final int MIN_RUNS = 2, MAX_RUNS = 8;
    /** Bee-ticks modelled at most, shared between runs: a few seconds on one thread. */
    private static final long BEE_TICK_BUDGET = 24_000_000L;
    private static final long MODEL_TIME_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final int ENTITY_SAMPLE_LIMIT = 256;
    private static final int TRAIL_EVERY = 20;

    private final BlockPos anchor;
    private final Point anchorPoint;
    private final int radius;
    private final boolean fillHives;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final List<String> notes = new ArrayList<>();
    private final List<ApiarySeed.Hive> seedHives = new ArrayList<>();
    private final List<ApiarySeed.Bee> seedBees = new ArrayList<>();
    private List<ApiaryData.Hive> hives = List.of();
    private List<ApiaryData.Bee> bees = List.of();
    /** For each modelled hive, its index in {@link #hives}. */
    private int[] modelled = new int[0];
    @Nullable private ApiarySeed seed;
    @Nullable private FlyRules.Profile profile;
    @Nullable private AirspaceCapture capture;
    private long seedValue;
    private boolean submitted;
    private volatile View result;

    /** A bee check that can't start, such as a hive out of range. */
    static ApiaryScan unavailable(BlockPos clicked, String note) { return new ApiaryScan(clicked, note); }

    private ApiaryScan(BlockPos clicked, String note) {
        this.anchor = clicked.immutable();
        this.anchorPoint = new Point(anchor.getX() + 0.5, anchor.getY() + 0.5, anchor.getZ() + 0.5);
        this.radius = 0;
        this.fillHives = false;
        this.result = View.message(Status.UNKNOWN, anchorPoint, note);
    }

    ApiaryScan(ServerLevel level, BlockPos clicked, int radius, boolean fillHives) {
        this.anchor = clicked.immutable();
        this.anchorPoint = new Point(anchor.getX() + 0.5, anchor.getY() + 0.5, anchor.getZ() + 0.5);
        this.radius = Math.clamp(radius, 8, InspectionLimits.MAX_APIARY_RADIUS);
        this.fillHives = fillHives;
        if (level.isOutsideBuildHeight(anchor) || !level.getWorldBorder().isWithinBounds(anchor)
                || !MobInspector.loaded(level, anchor)) {
            result = View.message(Status.UNKNOWN, anchorPoint, "This hive's terrain isn't loaded.");
            return;
        }
        var terrain = new LoadedTerrain(level);
        BlockState clickedState = terrain.getBlockState(anchor);
        BlockEntity clickedEntity = terrain.getBlockEntity(anchor);
        if (!clickedState.is(BlockTags.BEEHIVES) || !(clickedEntity instanceof BeehiveBlockEntity)) {
            result = View.message(Status.UNKNOWN, anchorPoint, "Choose a loaded beehive or bee nest.");
            return;
        }
        if (!vanillaHive(clickedEntity)) {
            result = View.message(Status.UNSUPPORTED, anchorPoint,
                    "This hive comes from another mod. Its bees may follow other rules, so it isn't modelled.");
            return;
        }
        int minY = Math.max(level.getMinBuildHeight(), anchor.getY() - InspectionLimits.APIARY_BELOW);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, anchor.getY() + InspectionLimits.APIARY_ABOVE);
        int minX = anchor.getX() - this.radius, maxX = anchor.getX() + this.radius;
        int minZ = anchor.getZ() - this.radius, maxZ = anchor.getZ() + this.radius;
        readHives(level, terrain, minX, minY, minZ, maxX, maxY, maxZ);
        readBees(level, minX, minY, minZ, maxX, maxY, maxZ);
        profile = profile(level, minX, minY, minZ, maxX, maxY, maxZ);
        seed = new ApiarySeed(seedHives, seedBees, world(level));
        seedValue = level.getGameTime() * 31 + anchor.asLong();
        if (level.isRaining()) notes.add("It is raining now; bees stay home in rain. The model assumes clear weather.");
        capture = new AirspaceCapture(terrain, minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1, ApiaryScan::features);
    }

    // ---- What the bee check reads on the server thread ----------------------------------------

    private static boolean vanillaHive(BlockEntity entity) {
        BlockState state = entity.getBlockState();
        return entity.getClass() == BeehiveBlockEntity.class && (state.is(Blocks.BEEHIVE) || state.is(Blocks.BEE_NEST));
    }

    private void readHives(ServerLevel level, LoadedTerrain terrain, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        var found = new ArrayList<BeehiveBlockEntity>();
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                var chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                if (chunk == null) continue;
                for (BlockEntity entity : chunk.getBlockEntities().values()) {
                    BlockPos pos = entity.getBlockPos();
                    if (entity instanceof BeehiveBlockEntity hive && !entity.isRemoved()
                            && pos.getX() >= minX && pos.getX() <= maxX && pos.getY() >= minY && pos.getY() <= maxY
                            && pos.getZ() >= minZ && pos.getZ() <= maxZ) {
                        found.add(hive);
                    }
                }
            }
        }
        found.sort(Comparator.<BeehiveBlockEntity>comparingInt(hive -> hive.getBlockPos().equals(anchor) ? 0 : 1)
                .thenComparingDouble(hive -> hive.getBlockPos().distSqr(anchor))
                .thenComparingLong(hive -> hive.getBlockPos().asLong()));
        if (found.size() > InspectionLimits.MAX_APIARY_HIVES) {
            notes.add("Only the " + InspectionLimits.MAX_APIARY_HIVES + " hives nearest the clicked one are included.");
            found.subList(InspectionLimits.MAX_APIARY_HIVES, found.size()).clear();
        }
        var views = new ArrayList<ApiaryData.Hive>();
        var modelledIndices = new ArrayList<Integer>();
        boolean otherOccupants = false;
        for (BeehiveBlockEntity hive : found) {
            BlockPos pos = hive.getBlockPos();
            BlockState state = hive.getBlockState();
            Direction facing = state.hasProperty(BeehiveBlock.FACING) ? state.getValue(BeehiveBlock.FACING) : Direction.NORTH;
            int honey = state.hasProperty(BeehiveBlock.HONEY_LEVEL) ? state.getValue(BeehiveBlock.HONEY_LEVEL) : 0;
            boolean supported = vanillaHive(hive);
            List<BeehiveBlockEntity.Occupant> stored = supported
                    ? hive.collectComponents().getOrDefault(DataComponents.BEES, List.of()) : List.of();
            var occupants = new ArrayList<ApiarySeed.Occupant>();
            for (BeehiveBlockEntity.Occupant occupant : stored) {
                CompoundTag data = occupant.entityData().copyTag();
                if (!"minecraft:bee".equals(data.getString("id"))) {
                    otherOccupants = true;
                    continue;
                }
                float health = data.contains("Health") ? data.getFloat("Health") : BeeRules.MAX_HEALTH;
                occupants.add(new ApiarySeed.Occupant(data.getBoolean("HasNectar"), occupant.ticksInHive(),
                        occupant.minTicksInHive(), health));
            }
            BlockPos front = pos.relative(facing);
            boolean frontBlocked = !terrain.getBlockState(front).getCollisionShape(terrain, front).isEmpty();
            boolean fire = fireNearby(terrain, pos);
            int flags = (frontBlocked ? ApiaryData.HIVE_FRONT_BLOCKED : 0) | (fire ? ApiaryData.HIVE_FIRE_NEARBY : 0)
                    | (supported ? 0 : ApiaryData.HIVE_UNSUPPORTED) | (state.is(Blocks.BEE_NEST) ? ApiaryData.HIVE_NEST : 0)
                    | (pos.equals(anchor) ? ApiaryData.HIVE_CLICKED : 0);
            views.add(new ApiaryData.Hive(pos.getX(), pos.getY(), pos.getZ(), facing.get2DDataValue(),
                    Math.min(64, stored.size()), 0, Math.clamp(honey, 0, 5), flags));
            if (supported) {
                modelledIndices.add(views.size() - 1);
                seedHives.add(new ApiarySeed.Hive(pos.getX(), pos.getY(), pos.getZ(), facing.getStepX(), facing.getStepZ(),
                        frontBlocked, fire, occupants, savedFlower(level, hive)));
            }
        }
        if (otherOccupants) notes.add("Some hives hold creatures other than vanilla bees; only the bees are modelled.");
        if (views.size() > modelledIndices.size()) notes.add("Hives from other mods are shown but not modelled.");
        hives = views;
        modelled = modelledIndices.stream().mapToInt(Integer::intValue).toArray();
    }

    @Nullable
    private static Cell savedFlower(ServerLevel level, BeehiveBlockEntity hive) {
        // The remembered flower is private; read it from the hive's saved form, as a save would.
        CompoundTag saved = hive.saveWithoutMetadata(level.registryAccess());
        Optional<BlockPos> flower = NbtUtils.readBlockPos(saved, "flower_pos");
        return flower.map(pos -> new Cell(pos.getX(), pos.getY(), pos.getZ())).orElse(null);
    }

    /** BeehiveBlockEntity.isFireNearby, read through the loaded view. */
    private static boolean fireNearby(BlockGetter level, BlockPos pos) {
        for (BlockPos near : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
            if (level.getBlockState(near).getBlock() instanceof FireBlock) return true;
        }
        return false;
    }

    private void readBees(ServerLevel level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        var found = new ArrayList<Bee>();
        var box = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
        level.getEntities(EntityTypeTest.forClass(Bee.class), box, Entity::isAlive, found, ENTITY_SAMPLE_LIMIT);
        found.sort(Comparator.<Bee>comparingDouble(bee -> bee.distanceToSqr(anchorPoint.x(), anchorPoint.y(), anchorPoint.z()))
                .thenComparingInt(Entity::getId));
        if (found.size() > InspectionLimits.MAX_APIARY_BEES) {
            notes.add("Only the " + InspectionLimits.MAX_APIARY_BEES + " bees nearest the hive are included.");
            found.subList(InspectionLimits.MAX_APIARY_BEES, found.size()).clear();
        }
        var views = new ArrayList<ApiaryData.Bee>();
        int[] outside = new int[hives.size()];
        int elsewhere = 0;
        boolean other = false;
        for (Bee bee : found) {
            boolean supported = bee.getClass() == Bee.class;
            BlockPos home = bee.getHivePos();
            int viewHive = -1;
            for (int index = 0; home != null && index < hives.size(); index++) {
                var hive = hives.get(index);
                if (hive.x() == home.getX() && hive.y() == home.getY() && hive.z() == home.getZ()) viewHive = index;
            }
            if (viewHive >= 0) outside[viewHive]++;
            int flags = (bee.hasNectar() ? ApiaryData.BEE_NECTAR : 0) | (bee.hasStung() ? ApiaryData.BEE_STUNG : 0)
                    | (supported ? 0 : ApiaryData.BEE_UNSUPPORTED) | (bee.isBaby() ? ApiaryData.BEE_BABY : 0);
            views.add(new ApiaryData.Bee(new Point(bee.getX(), bee.getY(), bee.getZ()), viewHive,
                    Math.clamp(Mth.ceil(bee.getHealth()), 0, 255), flags));
            if (!supported) {
                other = true;
                continue;
            }
            if (home != null && viewHive < 0) {
                // Its hive is outside the survey or from another mod: not one of these hives' bees.
                elsewhere++;
                continue;
            }
            int seedHive = -1;
            for (int index = 0; index < modelled.length; index++) if (modelled[index] == viewHive) seedHive = index;
            if (viewHive >= 0 && seedHive < 0) {
                elsewhere++;
                continue;
            }
            BlockPos flower = bee.getSavedFlowerPos();
            seedBees.add(new ApiarySeed.Bee(bee.getX(), bee.getY(), bee.getZ(), seedHive, bee.hasNectar(),
                    flower == null ? null : new Cell(flower.getX(), flower.getY(), flower.getZ()), bee.hasStung(), bee.getHealth()));
        }
        if (elsewhere > 0) notes.add(elsewhere + " bees here belong to hives outside the survey or not modelled; they are left out.");
        if (other) notes.add("Bees from other mods are shown but not modelled.");
        var hiveViews = new ArrayList<ApiaryData.Hive>(hives.size());
        for (int index = 0; index < hives.size(); index++) {
            var hive = hives.get(index);
            hiveViews.add(new ApiaryData.Hive(hive.x(), hive.y(), hive.z(), hive.facing(), hive.inside(), outside[index],
                    hive.honey(), hive.flags()));
        }
        hives = hiveViews;
        bees = views;
    }

    /** The vanilla bee's flight profile, or a live vanilla bee's own costs when one is near. */
    private FlyRules.Profile profile(ServerLevel level, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        float[] malus = vanillaBeeMalus();
        var sample = new ArrayList<Bee>();
        level.getEntities(EntityTypeTest.forClass(Bee.class), new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1),
                bee -> bee.isAlive() && bee.getClass() == Bee.class, sample, 1);
        if (!sample.isEmpty()) {
            Bee bee = sample.getFirst();
            boolean differs = false;
            for (PathType type : PathType.values()) {
                float live = bee.getPathfindingMalus(type);
                differs |= live != malus[type.ordinal()];
                malus[type.ordinal()] = live;
            }
            if (differs) notes.add("A bee here has non-vanilla path costs; the model uses them.");
        }
        return new FlyRules.Profile(malus, false, true);
    }

    /** PathType defaults with the costs Bee's constructor sets. */
    static float[] vanillaBeeMalus() {
        float[] malus = new float[PathType.values().length];
        for (PathType type : PathType.values()) malus[type.ordinal()] = type.getMalus();
        malus[PathType.DANGER_FIRE.ordinal()] = -1.0F;
        malus[PathType.WATER.ordinal()] = -1.0F;
        malus[PathType.WATER_BORDER.ordinal()] = 16.0F;
        malus[PathType.COCOA.ordinal()] = -1.0F;
        malus[PathType.FENCE.ordinal()] = -1.0F;
        return malus;
    }

    /** The clock the model runs on: Level.isNight in clear weather for each time of day. */
    private static ApiarySeed.World world(ServerLevel level) {
        boolean fixed = level.dimensionType().hasFixedTime();
        boolean cycle = level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
        long dayTime = level.getDayTime();
        boolean[] night = new boolean[24000];
        boolean now = clearNight(level, dayTime);
        for (int time = 0; time < night.length; time++) night[time] = cycle ? clearNight(level, time) : now;
        return new ApiarySeed.World((int) Math.floorMod(dayTime, 24000L), fixed, night, false,
                level.getDifficulty() != Difficulty.PEACEFUL);
    }

    /** Level.updateSkyBrightness without rain or thunder, then Level.isNight. */
    private static boolean clearNight(ServerLevel level, long time) {
        float timeOfDay = level.dimensionType().timeOfDay(time);
        double light = 0.5 + 2.0 * Mth.clamp((double) Mth.cos(timeOfDay * (float) (Math.PI * 2)), -0.25, 0.25);
        int skyDarken = (int) ((1.0 - light) * 11.0);
        return skyDarken >= 4;
    }

    /** Bee features of a block, for the model and the markers. */
    static int features(BlockGetter level, BlockPos pos, BlockState state) {
        int features = 0;
        if (state.is(BlockTags.FLOWERS)) {
            features |= BeeRules.FLOWER_TAG;
            boolean waterlogged = state.hasProperty(BlockStateProperties.WATERLOGGED) && state.getValue(BlockStateProperties.WATERLOGGED);
            boolean upperHalf = !state.is(Blocks.SUNFLOWER) || state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER;
            if (!waterlogged && upperHalf) features |= BeeRules.FLOWER;
        }
        if (state.is(BlockTags.BEEHIVES)) features |= BeeRules.HIVE;
        if (state.is(Blocks.WITHER_ROSE)) features |= BeeRules.WITHER;
        if (state.is(Blocks.CACTUS)) features |= BeeRules.CACTUS;
        if (state.is(BlockTags.FIRE) || CampfireBlock.isLitCampfire(state)) features |= BeeRules.FIRE;
        if (state.getFluidState().is(FluidTags.LAVA)) features |= BeeRules.LAVA;
        if (state.is(Blocks.POWDER_SNOW)) features |= BeeRules.POWDER_SNOW;
        if (state.is(BlockTags.BEE_GROWABLES)) features |= BeeRules.GROWABLE;
        return features;
    }

    // ---- Progress -------------------------------------------------------------------------------

    BlockPos anchor() { return anchor; }

    boolean complete() { return result != null; }

    boolean running() { return result == null; }

    /** Stops background work; a queued model returns at once. */
    void cancel() { cancelled.set(true); }

    void advance(long deadline) {
        if (result != null || capture == null || submitted) return;
        capture.advance(deadline);
        if (capture.complete()) submit();
    }

    View snapshot() {
        View done = result;
        if (done != null) return done;
        if (!submitted) {
            int progress = capture == null ? 0 : capture.progress();
            return observed(Status.SCANNING, progress, "Reading the terrain around the hive: " + progress + "%.");
        }
        return observed(Status.SIMULATING, 100, "Modelling the bees on a copy of the terrain.");
    }

    private View observed(Status status, int progress, String note) {
        return new View(status, anchorPoint, radius, progress, InspectionLimits.text(note), 0, 0, hives, bees, List.of(),
                List.of(), List.of(), ApiaryData.Stats.NONE, List.of(), 0, 0);
    }

    private void submit() {
        submitted = true;
        var copy = capture;
        var rules = profile;
        var start = seed;
        int modelledBees = fillHives ? start.hives().size() * BeeRules.HIVE_CAPACITY
                : start.bees().size() + start.hives().stream().mapToInt(hive -> hive.occupants().size()).sum();
        long beeTicks = Math.max(1, (long) modelledBees * DAYS * 24000);
        int runs = (int) Math.clamp(BEE_TICK_BUDGET / beeTicks, MIN_RUNS, MAX_RUNS);
        var options = new BeeSimulation.Options(DAYS, runs, seedValue, fillHives, InspectionLimits.MAX_APIARY_TRAILS,
                TRAIL_EVERY, InspectionLimits.MAX_ROUTE_POINTS);
        var report = new ApiaryReport.Context(anchorPoint, radius, hives, bees, modelled, List.copyOf(notes), fillHives,
                copy.unknownChunks());
        boolean queued = ApiaryWorker.submit(() -> model(copy, rules, start, modelledBees, options, report));
        if (!queued) {
            result = observed(Status.UNKNOWN, 100, "Other bee checks are running on this server. Try again shortly.");
        }
        capture = null;
    }

    /** Background thread: reads only the finished copy and the captured values. */
    private void model(AirspaceCapture copy, FlyRules.Profile rules, ApiarySeed start, int bees,
            BeeSimulation.Options options, ApiaryReport.Context report) {
        long deadline = System.nanoTime() + MODEL_TIME_LIMIT_NANOS;
        BooleanSupplier stop = () -> cancelled.get() || System.nanoTime() > deadline;
        try {
            Airspace airspace = FlyRules.airspace(copy, rules, stop);
            if (cancelled.get()) return;
            if (airspace == null) {
                result = observed(Status.UNKNOWN, 100, "The bee check took too long and stopped.");
                return;
            }
            var fronts = new ArrayList<Integer>();
            for (ApiarySeed.Hive hive : start.hives()) {
                int index = airspace.index(hive.x() + hive.frontX(), hive.y(), hive.z() + hive.frontZ());
                if (index >= 0 && airspace.acceptedAt(index)) fronts.add(index);
            }
            var reach = FlightFlood.flood(airspace, fronts.stream().mapToInt(Integer::intValue).toArray(), airspace.cellCount());
            BeeSimulation.Result simulated = bees == 0 ? null
                    : BeeSimulation.run(airspace, start, options, Mth::atan2, stop);
            if (cancelled.get()) return;
            result = ApiaryReport.build(report, airspace, start, reach, simulated);
        } catch (RuntimeException failure) {
            ScanFailures.report("bee model", anchor.toShortString(), failure);
            result = observed(Status.UNKNOWN, 100, "The bee model stopped on an unexpected error. See the server log.");
        }
    }
}
