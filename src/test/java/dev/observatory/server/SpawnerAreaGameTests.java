package dev.observatory.server;

import dev.observatory.model.InspectionData.WorldOverlay;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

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
