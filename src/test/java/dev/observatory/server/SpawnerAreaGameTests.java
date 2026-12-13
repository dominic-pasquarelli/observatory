package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerRow;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.SpawnerData;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Kind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class SpawnerAreaGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpawnerAreaGameTests.class);

    /**
     * A sealed, dark room around a zombie spawner at (7, 2, 7) with range 4. Fixture blocks:
     * C (4, 2, 10) clear; L (10, 2, 4) a level-2 light block; H (9, 2, 9) under a stone at head height;
     * W (6, 2, 10) water; B (4, 2, 4) a boat; M (10, 2, 10) a zombie standing; P (6, 2, 7) beside the spawner.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void spawnerCheckMatchesTheEngineAtEveryHeight(GameTestHelper helper) {
        for (int x = 1; x <= 14; x++) {
            for (int z = 1; z <= 14; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
                helper.setBlock(x, 6, z, Blocks.STONE);
                if (x == 1 || x == 14 || z == 1 || z == 14) {
                    for (int y = 2; y < 6; y++) helper.setBlock(x, y, z, Blocks.STONE);
                }
            }
        }
        helper.setBlock(new BlockPos(10, 2, 4), Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, 2));
        helper.setBlock(9, 3, 9, Blocks.STONE);
        var source = new BlockPos(7, 2, 7);
        helper.setBlock(source, Blocks.SPAWNER);
        ServerLevel level = helper.getLevel();
        BlockPos at = helper.absolutePos(source);
        var block = (SpawnerBlockEntity) level.getBlockEntity(at);
        block.setEntityId(EntityType.ZOMBIE, level.getRandom());
        var spawner = block.getSpawner();
        spawner.spawnDelay = 120;
        standStill(helper.spawnWithNoFreeWill(EntityType.ZOMBIE, 10, 2, 10));
        standStill(helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(12.1, 2, 6.5)));
        standStill(helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(13.0, 2, 12.5)));
        standStill(helper.spawnWithNoFreeWill(EntityType.HUSK, 8, 2, 4));
        helper.spawn(EntityType.BOAT, 4, 2, 4);

        var clear = helper.absolutePos(new BlockPos(4, 2, 10));
        var lit = helper.absolutePos(new BlockPos(10, 2, 4));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(level.getBrightness(LightLayer.BLOCK, lit) > 0
                        && level.getBrightness(LightLayer.SKY, clear) == 0, "Wait for light to settle in the test room"))
                .thenExecute(() -> {
                    // Placed and checked within one tick, before the water can flow.
                    helper.setBlock(6, 2, 10, Blocks.WATER);
                    var from = spawner.nextSpawnData;
                    int delay = spawner.spawnDelay;
                    long gameTime = level.getGameTime();
                    int entities = level.getEntities(EntityTypeTest.forClass(Entity.class), new AABB(at).inflate(16),
                            e -> true).size();
                    var scan = new SpawnerAreaScan(level, at, 16, null);
                    scan.advance(level, Long.MAX_VALUE, 1);
                    helper.assertTrue(!scan.complete() && scan.snapshot().spawner() == null,
                            "Discovery must respect the per-tick scan budget");
                    var info = finish(helper, scan).spawner();
                    var check = info == null ? null : info.check();
                    helper.assertTrue(check != null && info.entityId().equals("minecraft:zombie") && info.delay() == delay
                            && !check.clicked() && check.rules() == SpawnerData.Rules.DARK_MONSTER,
                            "Find the nearest spawner and read its mob, timer and rules");
                    helper.assertTrue(check.cellsComplete() && check.cells().size() == 3 * 9 * 9,
                            "Check all three feet heights of a range-4 spawner in one pass");
                    for (Cell cell : check.cells()) {
                        if (cell.y() == at.getY() - 1) {
                            helper.assertTrue(cell.kind() == Kind.BLOCKS, "Feet inside the floor can't fit at " + cell);
                        }
                    }
                    expect(helper, check, clear, Kind.PASSES);
                    expect(helper, check, clear.above(), Kind.PASSES);
                    expect(helper, check, lit, Kind.TOO_BRIGHT);
                    expect(helper, check, helper.absolutePos(new BlockPos(9, 2, 9)), Kind.BLOCKS);
                    expect(helper, check, helper.absolutePos(new BlockPos(6, 2, 10)), Kind.LIQUID);
                    expect(helper, check, helper.absolutePos(new BlockPos(4, 2, 4)), Kind.COLLIDER);
                    expect(helper, check, helper.absolutePos(new BlockPos(10, 2, 10)), Kind.MOB_IN_WAY);
                    var beside = cellAt(check, helper.absolutePos(new BlockPos(6, 2, 7)));
                    helper.assertTrue(beside.kind() == Kind.PARTIAL && beside.limit() == Kind.BLOCKS
                            && beside.fit() > 0 && beside.fit() < 255, "The spawner block clips one edge: " + beside);

                    int engineCount = level.getEntities(EntityTypeTest.forExactClass(Zombie.class),
                            new AABB(at).inflate(4), EntitySelector.NO_SPECTATORS).size();
                    helper.assertTrue(engineCount == 2 && info.nearbyCount() == engineCount
                            && check.counted().size() == 2 && check.countBasis() == SpawnerData.CountBasis.VANILLA,
                            "Count zombies touching the box like the engine, not the husk or the one outside: "
                                    + info.nearbyCount() + " vs " + engineCount);
                    helper.assertTrue(check.countBox().minY() == at.getY() - 4 && check.countBox().maxY() == at.getY() + 4,
                            "The count box reaches the spawn range above and below the spawner");

                    parity(helper, level, at, check);
                    helper.assertTrue(level.getGameTime() == gameTime && spawner.nextSpawnData == from
                            && spawner.spawnDelay == delay,
                            "Inspection must not advance the spawner, replace its entry or advance game time");
                    helper.assertTrue(level.getEntities(EntityTypeTest.forClass(Entity.class), new AABB(at).inflate(16),
                            e -> true).size() == entities, "Inspection must not add or remove entities");
                })
                .thenSucceed();
    }

    /**
     * Replays attempt positions with the engine's own formula and checks each with the engine's own tests: the
     * spawn box's collision, the placement rule, and a created (never added) zombie's checkSpawnRules and
     * checkSpawnObstruction. The check's odds must agree within the replay's sampling noise.
     */
    private static void parity(GameTestHelper helper, ServerLevel level, BlockPos at, SpawnerData.Check check) {
        var type = EntityType.ZOMBIE;
        var random = RandomSource.create(20261211L);
        int samples = 20_000, fits = 0, passes = 0;
        for (int i = 0; i < samples; i++) {
            double x = at.getX() + (random.nextDouble() - random.nextDouble()) * 4 + 0.5;
            int y = at.getY() + random.nextInt(3) - 1;
            double z = at.getZ() + (random.nextDouble() - random.nextDouble()) * 4 + 0.5;
            if (!level.noCollision(type.getSpawnAABB(x, y, z))) continue;
            Mob mob = type.create(level);
            mob.moveTo(x, y, z, 0, 0);
            if (!mob.checkSpawnObstruction(level)) continue;
            fits++;
            BlockPos pos = BlockPos.containing(x, y, z);
            if (SpawnPlacements.checkSpawnRules(type, level, MobSpawnType.SPAWNER, pos, RandomSource.create(i))
                    && mob.checkSpawnRules(level, MobSpawnType.SPAWNER)) passes++;
        }
        double fitSeen = (double) fits / samples, passSeen = (double) passes / samples;
        LOGGER.info("Observatory spawner parity over {} replayed attempts: fit {} checked vs {} replayed, pass {} vs {}",
                samples, check.fitOdds(), fitSeen, check.passOdds(), passSeen);
        // 20,000 draws: one standard deviation is under 0.004. Every obstacle here is a full block, fluid or entity,
        // which the check cuts at exactly, so only the draw's own noise remains.
        helper.assertTrue(Math.abs(check.fitOdds() - fitSeen) < 0.012 && Math.abs(check.passOdds() - passSeen) < 0.012,
                "Odds must match replayed engine attempts: fit " + check.fitOdds() + " vs " + fitSeen
                        + ", pass " + check.passOdds() + " vs " + passSeen);
        helper.assertTrue(check.unknownOdds() == 0, "Every attempt block was readable");
    }

    @GameTest(template = "empty")
    public static void pickedSpawnerAndNearbySites(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 1, z, Blocks.STONE);
        helper.setBlock(3, 2, 3, Blocks.SPAWNER);
        helper.setBlock(12, 2, 12, Blocks.SPAWNER);
        ServerLevel level = helper.getLevel();
        var near = helper.absolutePos(new BlockPos(3, 2, 3));
        var far = helper.absolutePos(new BlockPos(12, 2, 12));
        var nearSpawner = ((SpawnerBlockEntity) level.getBlockEntity(near));
        var farSpawner = ((SpawnerBlockEntity) level.getBlockEntity(far));
        nearSpawner.setEntityId(EntityType.SKELETON, level.getRandom());
        farSpawner.setEntityId(EntityType.BLAZE, level.getRandom());
        nearSpawner.getSpawner().requiredPlayerRange = -1;
        farSpawner.getSpawner().requiredPlayerRange = 6;
        var viewer = helper.absolutePos(new BlockPos(3, 2, 5));

        var nearest = finish(helper, new SpawnerAreaScan(level, viewer, 16, null)).spawner();
        helper.assertTrue(nearest != null && nearest.entityId().equals("minecraft:skeleton") && !nearest.check().clicked()
                && nearest.check().range() == -1, "Without a pick, take the nearest and keep an any-distance range");
        var picked = finish(helper, new SpawnerAreaScan(level, viewer, 16, target(level, far))).spawner();
        var sites = picked == null ? List.<SpawnerData.Site>of() : picked.check().sites();
        helper.assertTrue(picked != null && picked.entityId().equals("minecraft:blaze") && picked.check().clicked()
                && picked.check().rules() == SpawnerData.Rules.ANY_LIGHT_MONSTER && picked.activationRange() == 6,
                "A picked spawner wins over a nearer one");
        helper.assertTrue(sites.size() == 2 && picked.check().sitesFound() == 2
                && sites.get(0).x() == far.getX() && sites.get(0).range() == 6
                && sites.get(1).x() == near.getX() && sites.get(1).range() == -1,
                "List nearby spawners from the picked one, with their own ranges: " + sites);
        helper.assertTrue(!picked.active() && sites.stream().noneMatch(SpawnerData.Site::active),
                "Even an any-distance spawner is idle with no player in the level");

        var notSpawner = finish(helper, new SpawnerAreaScan(level, viewer, 16,
                target(level, helper.absolutePos(new BlockPos(5, 1, 5)))));
        helper.assertTrue(notSpawner.spawner() == null && notSpawner.note().contains("No ordinary monster spawner"),
                "A picked block that isn't a spawner is refused");
        var outOfRange = finish(helper, new SpawnerAreaScan(level, viewer, 8, target(level, far)));
        helper.assertTrue(outOfRange.spawner() == null, "A picked spawner beyond the inspection radius is refused");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void spawnerScanLeavesUnloadedTerrainAndUninitializedEntryUntouched(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var source = new BlockPos(7, 3, 7);
        helper.setBlock(source, Blocks.SPAWNER);
        var position = helper.absolutePos(source);
        var spawner = ((SpawnerBlockEntity) level.getBlockEntity(position)).getSpawner();
        var view = finish(helper, new SpawnerAreaScan(level, position, 8, null));
        helper.assertTrue(view.spawner() != null && view.spawner().entityId().isEmpty() && spawner.nextSpawnData == null
                && view.spawner().check().rules() == SpawnerData.Rules.NO_ENTITY,
                "Reading an unconfigured spawner must not create a spawn entry");

        var absent = new BlockPos(-20_000_000, position.getY(), 20_000_000);
        var chunk = new ChunkPos(absent);
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null, "The remote chunk should begin unloaded");
        var missing = finish(helper, new SpawnerAreaScan(level, absent, 16, null));
        helper.assertTrue(missing.spawner() == null && missing.note().contains("partial"), "Unknown terrain must be identified");
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null,
                "Discovery must not load remote chunks");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void spawnerRowsListLoadedOrdinarySpawnersWithinRadiusOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var near = place(helper, new BlockPos(7, 2, 7), EntityType.ZOMBIE);
        var far = place(helper, new BlockPos(13, 2, 13), null);
        helper.setBlock(5, 2, 7, Blocks.TRIAL_SPAWNER);
        var trial = helper.absolutePos(new BlockPos(5, 2, 7));
        var spawner = ((SpawnerBlockEntity) level.getBlockEntity(near)).getSpawner();
        spawner.spawnDelay = 120;
        var before = state(level, near);
        int loaded = level.getChunkSource().getLoadedChunksCount();
        long gameTime = level.getGameTime();

        var close = SpawnerRows.collect(level, near, 4).rows();
        helper.assertTrue(contains(close, near) && !contains(close, far)
                        && close.stream().allMatch(row -> near.distSqr(at(row)) <= 16),
                "A 4-block radius lists the spawner beside the viewer and nothing farther away");
        var wide = SpawnerRows.collect(level, near, 16).rows();
        helper.assertTrue(contains(wide, near) && contains(wide, far) && wide.getFirst().block().equals(point(near)),
                "A wider radius adds the farther spawner, nearest first");
        helper.assertTrue(!contains(wide, trial), "A trial spawner is not an ordinary monster spawner");
        var row = wide.getFirst();
        helper.assertTrue(row.entityId().equals("minecraft:zombie") && row.delay() == 120 && row.activationRange() == 16
                        && row.active() == level.hasNearbyAlivePlayer(near.getX() + 0.5, near.getY() + 0.5,
                                near.getZ() + 0.5, 16),
                "A row carries the stored type, timer, activation range and the spawner's own player test");
        var unset = wide.stream().filter(candidate -> candidate.block().equals(point(far))).findFirst().orElseThrow();
        helper.assertTrue(unset.entityId().isEmpty()
                        && ((SpawnerBlockEntity) level.getBlockEntity(far)).getSpawner().nextSpawnData == null,
                "An unconfigured spawner is listed without a type and without creating its spawn entry");

        var viewer = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "observatory-test"),
                ClientInformation.createDefault());
        viewer.moveTo(near.getX() + 0.5, near.getY(), near.getZ() + 0.5, 0, 0);
        var reported = MobInspector.snapshot(viewer, 16, 8, null, null).spawners().rows();
        helper.assertTrue(contains(reported, near) && contains(reported, far) && !contains(reported, trial),
                "Every snapshot carries the rows for its viewer's radius");

        var absent = new BlockPos(-20_000_000, near.getY(), 20_000_000);
        var chunk = new ChunkPos(absent);
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null, "The remote chunk should begin unloaded");
        var remote = SpawnerRows.collect(level, absent, InspectionLimits.MAX_RADIUS);
        helper.assertTrue(remote.rows().isEmpty() && !remote.truncated()
                        && level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null,
                "Unloaded chunks give no rows and stay unloaded");
        helper.assertTrue(state(level, near).equals(before) && spawner.spawnDelay == 120
                        && level.getChunkSource().getLoadedChunksCount() == loaded && level.getGameTime() == gameTime,
                "Collecting rows must not change a spawner, load a chunk or advance time");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void spawnerRowsKeepTheNearestAndSayWhenTheListIsCut(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // 36 spawners, four more than a snapshot may carry.
        for (int x = 2; x <= 12; x += 2) {
            for (int z = 2; z <= 12; z += 2) helper.setBlock(x, 2, z, Blocks.SPAWNER);
        }
        var viewer = helper.absolutePos(new BlockPos(2, 2, 2));
        var list = SpawnerRows.collect(level, viewer, 32);
        helper.assertTrue(list.rows().size() == InspectionLimits.MAX_SPAWNER_ROWS && list.truncated(),
                "More spawners than the protocol carries are cut to the limit and marked");
        double previous = -1;
        for (SpawnerRow row : list.rows()) {
            double distance = viewer.distSqr(at(row));
            helper.assertTrue(distance >= previous, "Rows are ordered nearest first");
            previous = distance;
        }
        var farthest = helper.absolutePos(new BlockPos(12, 2, 12));
        helper.assertTrue(list.rows().getFirst().block().equals(point(viewer)) && !contains(list.rows(), farthest),
                "The cut drops the farthest spawners, not the nearest");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void targetedCheckTakesTheChosenSpawnerWhenAnotherIsNearer(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var nearest = place(helper, new BlockPos(4, 2, 7), EntityType.ZOMBIE);
        var chosen = place(helper, new BlockPos(11, 2, 7), EntityType.SKELETON);
        var spawner = ((SpawnerBlockEntity) level.getBlockEntity(chosen)).getSpawner();
        spawner.spawnDelay = 77;
        var before = state(level, chosen);
        var entry = spawner.nextSpawnData;
        int loaded = level.getChunkSource().getLoadedChunksCount();

        var untargeted = finish(helper, new SpawnerAreaScan(level, nearest, 16, null));
        helper.assertTrue(untargeted.spawner() != null && untargeted.spawner().entityId().equals("minecraft:zombie"),
                "Without a choice the nearest spawner is still the one checked");
        var scan = new SpawnerAreaScan(level, nearest, 16, target(level, chosen));
        var result = finish(helper, scan);
        var info = result.spawner();
        helper.assertTrue(info != null && info.entityId().equals("minecraft:skeleton") && info.delay() == 77
                        && info.center().x() == chosen.getX() + 0.5 && info.center().z() == chosen.getZ() + 0.5,
                "A chosen spawner is checked even though another one is nearer the viewer");
        helper.assertTrue(result.attemptBounds() != null && result.attemptBounds().minX() == chosen.getX() - 4
                        && !result.tiles().isEmpty() && !result.note().contains("partial"),
                "Its placement map is centered on the chosen spawner");
        // The same choice through the request path the panel uses.
        var viewer = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "observatory-test"),
                ClientInformation.createDefault());
        viewer.moveTo(nearest.getX() + 0.5, nearest.getY(), nearest.getZ() + 0.5, 0, 0);
        var plan = ScanFactory.world(viewer, 16, null, WorldLayer.SPAWNER, 0, target(level, chosen));
        for (int batch = 0; batch < 64 && !plan.complete(); batch++) plan.advance(level, Long.MAX_VALUE);
        var requested = plan.snapshot(5);
        helper.assertTrue(plan.complete() && requested.requestId() == 5 && requested.spawner() != null
                        && requested.spawner().entityId().equals("minecraft:skeleton"),
                "A world request with a target reaches the chosen spawner");
        helper.assertTrue(state(level, chosen).equals(before) && spawner.nextSpawnData == entry && spawner.spawnDelay == 77
                        && level.getChunkSource().getLoadedChunksCount() == loaded,
                "A targeted check must not change the spawner or load chunks");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void invalidSpawnerTargetGetsANoteInsteadOfAnotherSpawner(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var real = place(helper, new BlockPos(4, 2, 7), EntityType.ZOMBIE);
        var distant = place(helper, new BlockPos(13, 2, 7), EntityType.ZOMBIE);
        helper.setBlock(6, 2, 7, Blocks.STONE);
        helper.setBlock(4, 2, 9, Blocks.TRIAL_SPAWNER);
        var stone = helper.absolutePos(new BlockPos(6, 2, 7));
        var trial = helper.absolutePos(new BlockPos(4, 2, 9));

        // Every refusal happens with a real spawner right beside the viewer.
        rejected(helper, new SpawnerAreaScan(level, real, 8, target(level, stone)), "No ordinary monster spawner");
        rejected(helper, new SpawnerAreaScan(level, real, 8, target(level, trial)), "No ordinary monster spawner");
        rejected(helper, new SpawnerAreaScan(level, real, 8, target(level, distant)), "outside the 8-block");
        rejected(helper, new SpawnerAreaScan(level, real, 8,
                new WorldTarget("observatory_debug:elsewhere", real.getX(), real.getY(), real.getZ())), "another dimension");

        var absent = new BlockPos(-20_000_000, real.getY(), 20_000_000);
        var chunk = new ChunkPos(absent);
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null, "The remote chunk should begin unloaded");
        rejected(helper, new SpawnerAreaScan(level, absent, 16, target(level, absent.east())), "not in a loaded chunk");
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null,
                "Checking a target must not load its chunk");
        helper.succeed();
    }

    private static void rejected(GameTestHelper helper, SpawnerAreaScan scan, String reason) {
        var result = finish(helper, scan);
        helper.assertTrue(result.complete() && result.spawner() == null && result.tiles().isEmpty()
                        && result.attemptBounds() == null && result.note().contains(reason),
                "Expected a refusal mentioning '" + reason + "' but got: " + result.note()
                        + (result.spawner() == null ? "" : " with a spawner at " + result.spawner().center()));
    }

    /** Places a spawner at a structure position, optionally sets its mob, and returns its world position. */
    private static BlockPos place(GameTestHelper helper, BlockPos relative, EntityType<?> type) {
        helper.setBlock(relative, Blocks.SPAWNER);
        var position = helper.absolutePos(relative);
        if (type != null) {
            ((SpawnerBlockEntity) helper.getLevel().getBlockEntity(position)).setEntityId(type, helper.getLevel().getRandom());
        }
        return position;
    }

    private static WorldTarget target(ServerLevel level, BlockPos pos) {
        return new WorldTarget(level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
    }

    /** Everything the spawner would save, to prove a read left it as it was. */
    private static CompoundTag state(ServerLevel level, BlockPos pos) {
        return level.getBlockEntity(pos).saveWithoutMetadata(level.registryAccess());
    }

    private static BlockPoint point(BlockPos pos) { return new BlockPoint(pos.getX(), pos.getY(), pos.getZ()); }
    private static BlockPos at(SpawnerRow row) { return new BlockPos(row.block().x(), row.block().y(), row.block().z()); }
    private static boolean contains(List<SpawnerRow> rows, BlockPos pos) {
        return rows.stream().anyMatch(row -> row.block().equals(point(pos)));
    }

    /**
     * The nearby count matches by mob type, which equals the engine's exact-class count only if no two vanilla
     * mob types share a class. Creates each type without adding it to the level.
     */
    @GameTest(template = "empty")
    public static void vanillaMobTypesHaveTheirOwnClass(GameTestHelper helper) {
        var owners = new HashMap<Class<?>, EntityType<?>>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (!ResourceLocation.DEFAULT_NAMESPACE.equals(key.getNamespace())) continue;
            Entity entity = type.create(helper.getLevel());
            if (entity == null) continue;
            var previous = owners.put(entity.getClass(), type);
            helper.assertTrue(previous == null, key + " shares its class with " + previous);
        }
        helper.assertTrue(owners.size() > 50, "Most vanilla types can be created for this check");
        helper.succeed();
    }

    private static void standStill(Mob mob) {
        mob.setNoAi(true);
    }

    private static void expect(GameTestHelper helper, SpawnerData.Check check, BlockPos pos, Kind kind) {
        var cell = cellAt(check, pos);
        helper.assertTrue(cell.kind() == kind, "Expected " + kind + " at " + pos.toShortString() + ", found " + cell);
    }

    private static Cell cellAt(SpawnerData.Check check, BlockPos pos) {
        return check.cells().stream().filter(cell -> cell.x() == pos.getX() && cell.y() == pos.getY()
                && cell.z() == pos.getZ()).findFirst().orElseThrow();
    }

    private static WorldOverlay finish(GameTestHelper helper, SpawnerAreaScan scanner) {
        for (int batch = 0; batch < 256 && !scanner.complete(); batch++) {
            scanner.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        helper.assertTrue(scanner.complete(), "The bounded fixture scan should finish");
        return scanner.snapshot();
    }
}
