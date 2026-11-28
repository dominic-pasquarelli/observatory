package dev.observatory.server;

import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class WorldAreaGameTests {
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void hostileSliceDistinguishesDarkShelterLightAndBlockedHeadroom(GameTestHelper helper) {
        for (int x = 3; x <= 12; x++) {
            for (int z = 3; z <= 12; z++) {
                helper.setBlock(x, 2, z, Blocks.STONE);
                helper.setBlock(x, 5, z, Blocks.STONE);
                if (x == 3 || x == 8 || x == 12 || z == 3 || z == 12) {
                    helper.setBlock(x, 3, z, Blocks.STONE);
                    helper.setBlock(x, 4, z, Blocks.STONE);
                }
            }
        }
        helper.setBlock(11, 3, 6, Blocks.SEA_LANTERN);
        helper.setBlock(6, 4, 7, Blocks.STONE);
        helper.setBlock(new BlockPos(5, 4, 6), Blocks.STONE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.TOP));
        helper.setBlock(2, 2, 6, Blocks.AIR);

        BlockPos dark = helper.absolutePos(new BlockPos(6, 3, 6));
        BlockPos lit = helper.absolutePos(new BlockPos(10, 3, 6));
        BlockPos obstruction = helper.absolutePos(new BlockPos(6, 3, 7));
        BlockPos slab = helper.absolutePos(new BlockPos(5, 3, 6));
        BlockPos unsupported = helper.absolutePos(new BlockPos(2, 3, 6));
        ServerLevel level = helper.getLevel();
        helper.succeedWhen(() -> {
            var light = finish(helper, new WorldAreaScan(level, dark, 4, WorldLayer.BLOCK_LIGHT));
            helper.assertTrue(valueAt(light, dark) == 0 && level.getBrightness(LightLayer.SKY, dark) == 0,
                    "Enclosed room should report zero block and sky light");
            helper.assertTrue(valueAt(light, lit) == 14, "Block light should report the adjacent sea lantern's level");
            var sky = finish(helper, new WorldAreaScan(level, dark, 4, WorldLayer.SKY_LIGHT));
            helper.assertTrue(valueAt(sky, dark) == 0 && valueAt(sky, lit) == 0,
                    "The roof blocks sky light even where the lantern emits block light");
            BlockPos aboveRoof = dark.above(3);
            var exposed = finish(helper, new WorldAreaScan(level, aboveRoof, 0, WorldLayer.SKY_LIGHT));
            helper.assertTrue(valueAt(exposed, aboveRoof) == 15,
                    "Open sky should report full stored sky light");

            var rule = level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING);
            boolean initialRule = rule.get();
            long gameTime = level.getGameTime();
            long dayTime = level.getDayTime();
            var entities = StreamSupport.stream(level.getAllEntities().spliterator(), false)
                    .map(entity -> entity.getUUID()).collect(Collectors.toSet());
            try {
                rule.set(true, null);
                var spawn = finish(helper, new WorldAreaScan(level, dark, 4, WorldLayer.HOSTILE_SPAWN));
                helper.assertTrue(valueAt(spawn, dark) == WorldAreaScan.SPAWN_CANDIDATE,
                        "Dark shelter with a solid floor should qualify as a local candidate");
                helper.assertTrue(valueAt(spawn, lit) == WorldAreaScan.SPAWN_LIT,
                        "Block-lit cell should be classified as too bright");
                helper.assertTrue(valueAt(spawn, obstruction) == WorldAreaScan.SPAWN_BLOCKED,
                        "A full obstruction in the head cell should block spawning");
                helper.assertTrue(valueAt(spawn, slab) == WorldAreaScan.SPAWN_BLOCKED,
                        "A partial head obstruction within the zombie body should block spawning");
                helper.assertTrue(valueAt(spawn, unsupported) == WorldAreaScan.SPAWN_BLOCKED,
                        "A cell without valid floor support should block spawning");
                helper.assertTrue(rule.get(), "Inspection should preserve the active game rule");

                rule.set(false, null);
                var suppressed = finish(helper, new WorldAreaScan(level, dark, 0, WorldLayer.HOSTILE_SPAWN));
                helper.assertTrue(valueAt(suppressed, dark) == WorldAreaScan.SPAWN_SUPPRESSED,
                        "An otherwise eligible cell should report spawning disabled by game rules");
                helper.assertTrue(!rule.get(), "Inspection should preserve the disabled game rule");
            } finally {
                rule.set(initialRule, null);
            }
            helper.assertTrue(level.getGameTime() == gameTime && level.getDayTime() == dayTime,
                    "Inspection should preserve game and day time");
            helper.assertTrue(entities.equals(StreamSupport.stream(level.getAllEntities().spliterator(), false)
                    .map(entity -> entity.getUUID()).collect(Collectors.toSet())),
                    "Inspection should preserve the world's entity IDs");
        });
    }

    @GameTest(template = "empty")
    public static void scansStayBoundedAndLeaveMissingChunksUnloaded(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos loaded = helper.absolutePos(new BlockPos(7, 3, 7));
        var chunks = finish(helper, new WorldAreaScan(level, loaded, 24, WorldLayer.CHUNKS));
        var center = new ChunkPos(loaded);
        var corner = new BlockPos(center.getMinBlockX(), loaded.getY(), center.getMinBlockZ());
        helper.assertTrue(valueAt(chunks, corner) >= WorldAreaScan.CHUNK_LOADED,
                "Loaded fixture chunk should be present at its aligned block coordinates");
        helper.assertTrue(chunks.tiles().stream().allMatch(tile -> (tile.x() & 15) == 0
                && (tile.z() & 15) == 0 && tile.y() == loaded.getY()),
                "Chunk samples should align to whole chunks on the selected plane");

        BlockPos missing = new BlockPos(-20_000_000, loaded.getY(), 20_000_000);
        var missingChunk = new ChunkPos(missing);
        helper.assertTrue(level.getChunkSource().getChunkNow(missingChunk.x, missingChunk.z) == null,
                "Remote fixture location should begin unloaded");
        var area = new WorldAreaScan(level, missing, 64, WorldLayer.BLOCK_LIGHT);
        area.advance(level, Long.MAX_VALUE, 1);
        var partial = area.snapshot();
        helper.assertTrue(partial.tiles().size() == 1 && !partial.complete(),
                "A one-step budget should return one cell and a partial result");
        var light = finish(helper, area);
        helper.assertTrue(light.tiles().size() == InspectionLimits.MAX_WORLD_TILES && partial.tiles().size() == 1,
                "Scan radius should clamp and prior snapshots should stay immutable");
        helper.assertTrue(light.tiles().stream().allMatch(tile -> tile.value() == WorldAreaScan.LIGHT_UNKNOWN),
                "Unloaded block light should report unknown");
        var sky = finish(helper, new WorldAreaScan(level, missing, 0, WorldLayer.SKY_LIGHT));
        helper.assertTrue(valueAt(sky, missing) == WorldAreaScan.LIGHT_UNKNOWN,
                "Unloaded sky light should report unknown");
        var spawn = finish(helper, new WorldAreaScan(level, missing, 0, WorldLayer.HOSTILE_SPAWN));
        helper.assertTrue(valueAt(spawn, missing) == WorldAreaScan.SPAWN_UNKNOWN,
                "Unloaded spawn geometry should report unknown");
        var remote = finish(helper, new WorldAreaScan(level, missing, 0, WorldLayer.CHUNKS));
        helper.assertTrue(valueAt(remote, missing) == WorldAreaScan.CHUNK_UNAVAILABLE,
                "Unloaded chunks should report unavailable");
        var remoteSlime = finish(helper, new WorldAreaScan(level, missing, 0, WorldLayer.SLIME_CHUNKS));
        var remoteCorner = new BlockPos(missingChunk.getMinBlockX(), missing.getY(), missingChunk.getMinBlockZ());
        helper.assertTrue(valueAt(remoteSlime, remoteCorner) == WorldAreaScan.SLIME_UNAVAILABLE,
                "Slime chunk scans should leave unavailable chunks unclassified");
        var remoteGolems = finish(helper, new WorldAreaScan(level, missing, 0, WorldLayer.GOLEM_SPAWN,
                missing.getY(), missing, 24));
        helper.assertTrue(valueAt(remoteGolems, missing) == WorldAreaScan.GOLEM_UNKNOWN,
                "Golem floor scans should leave unavailable terrain unknown");
        helper.assertTrue(level.getChunkSource().getChunkNow(missingChunk.x, missingChunk.z) == null,
                "World scans should leave a previously unloaded chunk untouched");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void slimeChunkScanMatchesTheVanillaSeedRuleAtEitherHeight(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos center = helper.absolutePos(new BlockPos(7, 3, 7));
        var belowLimit = finish(helper, new WorldAreaScan(level, center.atY(39), 24, WorldLayer.SLIME_CHUNKS));
        var atLimit = finish(helper, new WorldAreaScan(level, center.atY(40), 24, WorldLayer.SLIME_CHUNKS));
        helper.assertTrue(belowLimit.tiles().size() == atLimit.tiles().size(),
                "Chunk classifications should cover the same area at both heights");
        int classified = 0;
        for (var tile : belowLimit.tiles()) {
            var position = new BlockPos(tile.x(), tile.y(), tile.z());
            var chunk = new ChunkPos(position);
            helper.assertTrue(tile.x() == chunk.getMinBlockX() && tile.z() == chunk.getMinBlockZ(),
                    "Slime boundaries must align to actual chunk corners");
            helper.assertTrue(valueAt(atLimit, position.atY(40)) == tile.value(),
                    "Y 40 limits underground spawning without changing slime chunk membership");
            if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null) {
                helper.assertTrue(tile.value() == WorldAreaScan.SLIME_UNAVAILABLE,
                        "Only loaded chunks should be classified");
                continue;
            }
            boolean slime = WorldgenRandom.seedSlimeChunk(chunk.x, chunk.z, level.getSeed(), 987234911L)
                    .nextInt(10) == 0;
            int expected = slime ? WorldAreaScan.SLIME_CHUNK : WorldAreaScan.SLIME_ORDINARY;
            helper.assertTrue(tile.value() == expected, "Membership should agree with the seed check used by vanilla");
            classified++;
        }
        helper.assertTrue(classified > 0, "The fixture should include a loaded chunk");

        ServerLevel nether = level.getServer().getLevel(Level.NETHER);
        if (nether != null) {
            var unavailable = new WorldAreaScan(nether, new BlockPos(0, 39, 0), 0, WorldLayer.SLIME_CHUNKS);
            unavailable.advance(nether, Long.MAX_VALUE, 1);
            helper.assertTrue(valueAt(unavailable.snapshot(), new BlockPos(0, 39, 0)) == WorldAreaScan.SLIME_UNAVAILABLE,
                    "The vanilla Overworld estimate is unavailable in the Nether");
        }
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void golemSliceFindsFirstFloorAndUsesGolemClearance(GameTestHelper helper) {
        // The test framework's barrier roof would sit inside the vanilla column search.
        var level = helper.getLevel();
        var origin = helper.absolutePos(new BlockPos(8, 5, 8));
        var shadowed = helper.absolutePos(new BlockPos(5, 5, 8));
        var glassSupport = helper.absolutePos(new BlockPos(8, 5, 5));
        var blockedHead = helper.absolutePos(new BlockPos(11, 5, 8));
        var wetFeet = helper.absolutePos(new BlockPos(8, 5, 11));
        helper.setBlock(8, 4, 8, Blocks.STONE);
        helper.setBlock(5, 4, 8, Blocks.STONE);
        helper.setBlock(5, 8, 8, Blocks.STONE);
        helper.setBlock(8, 4, 5, Blocks.GLASS);
        helper.setBlock(11, 4, 8, Blocks.STONE);
        helper.setBlock(11, 7, 8, Blocks.GLASS);
        helper.setBlock(8, 4, 11, Blocks.STONE);
        helper.setBlock(8, 5, 11, Blocks.WATER);

        var entities = StreamSupport.stream(level.getAllEntities().spliterator(), false)
                .map(entity -> entity.getUUID()).collect(Collectors.toSet());
        long gameTime = level.getGameTime();
        var golems = finish(helper, new WorldAreaScan(level, origin, 24, WorldLayer.GOLEM_SPAWN, origin.getY(), origin, 24));
        helper.assertTrue(golems.radius() == 8 && golems.tiles().size() == 17 * 17,
                "Columns must stay within the vanilla eight-block attempt radius");
        helper.assertTrue(valueAt(golems, origin) == WorldAreaScan.GOLEM_CANDIDATE,
                "A solid floor with centered clearance should qualify as a terrain candidate");
        helper.assertTrue(valueAt(golems, shadowed) == WorldAreaScan.GOLEM_HIGHER_SURFACE,
                "The first higher floor should shadow a lower floor in the same column");
        helper.assertTrue(valueAt(golems, glassSupport) == WorldAreaScan.GOLEM_NO_SURFACE,
                "Glass should not count as a legacy golem floor");
        helper.assertTrue(valueAt(golems, blockedHead) == WorldAreaScan.GOLEM_BLOCKED,
                "Non-supporting glass can still obstruct the golem's headroom");
        helper.assertTrue(valueAt(golems, wetFeet) == WorldAreaScan.GOLEM_CANDIDATE,
                "Water at feet height alone should not block a golem terrain candidate");

        var upper = shadowed.above(4);
        var high = finish(helper, new WorldAreaScan(level, upper, 0, WorldLayer.GOLEM_SPAWN, origin.getY(), origin, 24));
        helper.assertTrue(valueAt(high, upper) == WorldAreaScan.GOLEM_CANDIDATE,
                "Changing the slice should reveal the previously higher floor");
        var outOfScope = finish(helper, new WorldAreaScan(level, origin, 0, WorldLayer.GOLEM_SPAWN, origin.getY(), origin, 4));
        helper.assertTrue(valueAt(outOfScope, origin) == WorldAreaScan.GOLEM_UNKNOWN,
                "An out-of-scope part of the column prevents a conclusive floor result");
        var outOfHeight = origin.above(7);
        var impossible = finish(helper, new WorldAreaScan(level, outOfHeight, 0, WorldLayer.GOLEM_SPAWN, origin.getY(), origin, 24));
        helper.assertTrue(valueAt(impossible, outOfHeight) == WorldAreaScan.GOLEM_UNKNOWN,
                "Slices outside the 13 candidate feet heights should stay unknown");

        helper.assertTrue(level.getGameTime() == gameTime && entities.equals(StreamSupport.stream(level.getAllEntities().spliterator(), false)
                .map(entity -> entity.getUUID()).collect(Collectors.toSet())),
                "Inspecting potential golem surfaces should preserve time and entity IDs");
        helper.succeed();
    }

    private static WorldOverlay finish(GameTestHelper helper, WorldAreaScan scan) {
        for (int batch = 0; batch < 40 && !scan.complete(); batch++) {
            scan.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        helper.assertTrue(scan.complete(), "The bounded fixture scan should finish");
        return scan.snapshot();
    }

    private static int valueAt(WorldOverlay overlay, BlockPos pos) {
        return overlay.tiles().stream().filter(tile -> tile.x() == pos.getX() && tile.y() == pos.getY()
                && tile.z() == pos.getZ()).findFirst().orElseThrow().value();
    }
}
