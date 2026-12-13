package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerRow;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class SpawnerAreaGameTests {
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void spawnerScanReportsBlockersAndPreservesRuntimeState(GameTestHelper helper) {
        for (int x = 2; x <= 13; x++) {
            for (int z = 2; z <= 13; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
                helper.setBlock(x, 6, z, Blocks.STONE);
                if (x == 2 || x == 8 || x == 13 || z == 2 || z == 13) {
                    for (int y = 2; y < 6; y++) helper.setBlock(x, y, z, Blocks.STONE);
                }
            }
        }
        helper.setBlock(11, 2, 7, Blocks.SEA_LANTERN);
        helper.setBlock(5, 3, 7, Blocks.STONE);
        var source = new BlockPos(7, 2, 7);
        helper.setBlock(source, Blocks.SPAWNER);
        helper.setBlock(12, 2, 12, Blocks.SPAWNER);
        ServerLevel level = helper.getLevel();
        BlockPos at = helper.absolutePos(source);
        var block = (SpawnerBlockEntity) level.getBlockEntity(at);
        block.setEntityId(EntityType.ZOMBIE, level.getRandom());
        var spawner = block.getSpawner();
        spawner.spawnDelay = 120;
        var zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, 6, 2, 6);
        zombie.setNoAi(true);
        helper.spawn(EntityType.BOAT, 4, 2, 9);

        var clear = helper.absolutePos(new BlockPos(6, 2, 8));
        var lit = helper.absolutePos(new BlockPos(10, 2, 7));
        var solid = helper.absolutePos(new BlockPos(5, 2, 7));
        var submerged = helper.absolutePos(new BlockPos(4, 2, 6));
        var entityCollision = helper.absolutePos(new BlockPos(4, 2, 9));
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBrightness(LightLayer.BLOCK, lit) > 0 && level.getBrightness(LightLayer.SKY, clear) == 0,
                    "Wait for light to settle in the test rooms");
            helper.setBlock(4, 2, 6, Blocks.WATER);
            var from = spawner.nextSpawnData;
            int delay = spawner.spawnDelay;
            long gameTime = level.getGameTime();
            var naturalSpawning = level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING);
            boolean wasEnabled = naturalSpawning.get();
            try {
                naturalSpawning.set(false, null);
                var scan = new SpawnerAreaScan(level, at, 16, 0);
                scan.advance(level, Long.MAX_VALUE, 1);
                var partial = scan.snapshot();
                helper.assertTrue(!partial.complete() && partial.spawner() == null,
                        "Discovery must respect the per-tick scan budget");
                var result = finish(helper, scan);
                var info = result.spawner();
                helper.assertTrue(info != null && info.entityId().equals("minecraft:zombie") && info.delay() == delay,
                        "Find the nearest resident spawner and inspect its current configured entity and timer");
                helper.assertTrue(info.spawnRange() == 4 && info.activationRange() == 16 && info.spawnCount() == 4
                        && info.nearbyCount() == 1 && info.nearbyLimit() == 6, "Report vanilla parameters and observed exact-class entity count");
                helper.assertTrue(result.attemptBounds().minY() == at.getY() - 1
                        && result.attemptBounds().maxY() == at.getY() + 1, "Represent its three possible attempt heights");
                helper.assertTrue(valueAt(result, clear) == SpawnerAreaScan.CANDIDATE,
                        "A dark, empty center is a candidate even with natural spawning turned off");
                helper.assertTrue(valueAt(result, lit) == SpawnerAreaScan.RULE_BLOCKED, "Explain a failed light rule");
                helper.assertTrue(valueAt(result, solid) == SpawnerAreaScan.BLOCK_COLLISION, "Explain blocked headroom");
                helper.assertTrue(valueAt(result, submerged) == SpawnerAreaScan.LIQUID_OBSTRUCTION, "Explain liquid obstruction");
                helper.assertTrue(valueAt(result, entityCollision) == SpawnerAreaScan.ENTITY_COLLISION, "Explain existing entity collision");
                var outside = finish(helper, new SpawnerAreaScan(level, at, 16, 2));
                helper.assertTrue(valueAt(outside, clear.above(2)) == SpawnerAreaScan.OUTSIDE_ATTEMPTS,
                        "A higher feet plane lies outside the normal vertical attempt range");
            } finally {
                naturalSpawning.set(wasEnabled, null);
            }
            helper.assertTrue(level.getGameTime() == gameTime && spawner.nextSpawnData == from && spawner.spawnDelay == delay,
                    "Inspection must not advance the spawner, replace its entry or advance game time");
        });
    }

    @GameTest(template = "empty")
    public static void spawnerScanLeavesUnloadedTerrainAndUninitializedEntryUntouched(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var source = new BlockPos(7, 3, 7);
        helper.setBlock(source, Blocks.SPAWNER);
        var position = helper.absolutePos(source);
        var spawner = ((SpawnerBlockEntity) level.getBlockEntity(position)).getSpawner();
        var view = finish(helper, new SpawnerAreaScan(level, position, 8, 0));
        helper.assertTrue(view.spawner() != null && view.spawner().entityId().isEmpty() && spawner.nextSpawnData == null,
                "Reading an unconfigured spawner must not create a spawn entry");

        var absent = new BlockPos(-20_000_000, position.getY(), 20_000_000);
        var chunk = new ChunkPos(absent);
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null, "The remote chunk should begin unloaded");
        var missing = finish(helper, new SpawnerAreaScan(level, absent, 16, 0));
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

        var untargeted = finish(helper, new SpawnerAreaScan(level, nearest, 16, 0));
        helper.assertTrue(untargeted.spawner() != null && untargeted.spawner().entityId().equals("minecraft:zombie"),
                "Without a choice the nearest spawner is still the one checked");
        var scan = new SpawnerAreaScan(level, nearest, 16, 0, target(level, chosen));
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
        rejected(helper, new SpawnerAreaScan(level, real, 8, 0, target(level, stone)), "No ordinary monster spawner");
        rejected(helper, new SpawnerAreaScan(level, real, 8, 0, target(level, trial)), "No ordinary monster spawner");
        rejected(helper, new SpawnerAreaScan(level, real, 8, 0, target(level, distant)), "outside the 8-block");
        rejected(helper, new SpawnerAreaScan(level, real, 8, 0,
                new WorldTarget("observatory_debug:elsewhere", real.getX(), real.getY(), real.getZ())), "another dimension");

        var absent = new BlockPos(-20_000_000, real.getY(), 20_000_000);
        var chunk = new ChunkPos(absent);
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null, "The remote chunk should begin unloaded");
        rejected(helper, new SpawnerAreaScan(level, absent, 16, 0, target(level, absent.east())), "not in a loaded chunk");
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null,
                "Checking a target must not load its chunk");
        helper.succeed();
    }

    private static void rejected(GameTestHelper helper, SpawnerAreaScan scan, String reason) {
        scan.advance(helper.getLevel(), Long.MAX_VALUE, 1);
        var result = scan.snapshot();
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

    private static WorldOverlay finish(GameTestHelper helper, SpawnerAreaScan scanner) {
        for (int batch = 0; batch < 64 && !scanner.complete(); batch++) {
            scanner.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        helper.assertTrue(scanner.complete(), "The bounded fixture scan should finish");
        return scanner.snapshot();
    }

    private static int valueAt(WorldOverlay overlay, BlockPos pos) {
        return overlay.tiles().stream().filter(tile -> tile.x() == pos.getX() && tile.y() == pos.getY()
                && tile.z() == pos.getZ()).findFirst().orElseThrow().value();
    }
}
