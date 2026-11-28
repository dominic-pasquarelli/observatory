package dev.observatory.server;

import dev.observatory.model.InspectionData.WorldLayer;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class FarmSpawnGameTests {
    @GameTest(template = "empty", skyAccess = true, timeoutTicks = 200)
    @SuppressWarnings("deprecation")
    public static void guardianUsesResidentMonumentAndReportsTheSkyRoll(GameTestHelper helper) {
        var level = helper.getLevel();
        var chunk = new ChunkPos(helper.absolutePos(new BlockPos(7, 4, 7)));
        int y = level.getSeaLevel() - 1;
        var openWater = new BlockPos(chunk.getMinBlockX() + 3, y, chunk.getMinBlockZ() + 4);
        var shade = openWater.offset(6, 0, 0);
        var dry = openWater.offset(6, 0, 3);
        var outside = openWater.offset(11, 0, 0);
        for (var water : List.of(openWater, shade, outside)) {
            place(level, water.below(), Blocks.WATER);
            place(level, water, Blocks.WATER);
        }
        place(level, dry.below(), Blocks.STONE);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) place(level, shade.offset(dx, 4, dz), Blocks.STONE);
        }
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBrightness(LightLayer.SKY, openWater.above()) == level.getMaxLightLevel()
                            && level.getBrightness(LightLayer.SKY, shade.above()) < level.getMaxLightLevel(),
                    "The fixtures must have distinct sky checks after light propagation");
            var bounds = new BoundingBox(openWater.getX() - 1, y - 2, openWater.getZ() - 1,
                    openWater.getX() + 8, y + 2, openWater.getZ() + 4);
            try (var source = new FixtureSource(level, openWater, BuiltinStructures.OCEAN_MONUMENT, bounds)) {
                var rule = level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING);
                boolean originalRule = rule.get();
                long time = level.getGameTime();
                var entities = java.util.stream.StreamSupport.stream(level.getAllEntities().spliterator(), false)
                        .map(net.minecraft.world.entity.Entity::getUUID).toList();
                try {
                    rule.set(true, null);
                    expect(helper, openWater, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.SKY_EXPOSED);
                    expect(helper, shade, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.CANDIDATE);
                    expect(helper, dry, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.BLOCKED);
                    expect(helper, outside, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.OUTSIDE_SOURCE);
                    rule.set(false, null);
                    expect(helper, shade, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.SUPPRESSED);
                } finally {
                    rule.set(originalRule, null);
                }
                source.addUnloadedReference();
                expect(helper, outside, WorldLayer.GUARDIAN_SPAWN, FarmSpawnScan.UNKNOWN);
                helper.assertTrue(source.remoteChunkIsUnloaded(), "Inspection must not retrieve an unavailable reference");
                helper.assertTrue(level.getGameTime() == time && entities.equals(java.util.stream.StreamSupport
                        .stream(level.getAllEntities().spliterator(), false).map(net.minecraft.world.entity.Entity::getUUID).toList()),
                        "Inspection must preserve world time and entity identities");
            }
        });
    }

    @GameTest(template = "empty", skyAccess = true, timeoutTicks = 200)
    @SuppressWarnings("deprecation")
    public static void pillagerAndCowUseTheirOwnSourcesSupportsAndLight(GameTestHelper helper) {
        var level = helper.getLevel();
        var chunk = new ChunkPos(helper.absolutePos(new BlockPos(7, 4, 7)));
        int y = level.getSeaLevel() + 10;
        var dim = new BlockPos(chunk.getMinBlockX() + 1, y, chunk.getMinBlockZ() + 4);
        var bright = dim.offset(10, 0, 0);
        // Outposts' adjusted full bounds extend twelve blocks past their stored pieces.
        var cow = dim.offset(0, 20, 5);
        var wall = cow.offset(0, 0, 3);
        for (var pos : List.of(dim, bright)) place(level, pos.below(), Blocks.STONE);
        for (var pos : List.of(cow, wall)) place(level, pos.below(), Blocks.GRASS_BLOCK);
        place(level, wall.above(), Blocks.STONE);
        place(level, bright.east(), Blocks.SEA_LANTERN);
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBrightness(LightLayer.BLOCK, dim) <= 8
                            && level.getBrightness(LightLayer.BLOCK, bright) > 8 && level.getRawBrightness(cow, 0) > 8,
                    "The fixture should supply both suitable and excessive block light");
            var bounds = new BoundingBox(dim.getX(), y - 1, dim.getZ() - 1,
                    bright.getX() + 1, y + 3, dim.getZ() + 1);
            try (var source = new FixtureSource(level, dim, BuiltinStructures.PILLAGER_OUTPOST, bounds)) {
                var rule = level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING);
                boolean originalRule = rule.get();
                try {
                    rule.set(true, null);
                    expect(helper, dim, WorldLayer.PILLAGER_SPAWN, FarmSpawnScan.CANDIDATE);
                    expect(helper, bright, WorldLayer.PILLAGER_SPAWN, FarmSpawnScan.ENVIRONMENT);
                    expect(helper, cow, WorldLayer.PILLAGER_SPAWN, FarmSpawnScan.OUTSIDE_SOURCE);
                    expect(helper, cow, WorldLayer.PASSIVE_SPAWN, FarmSpawnScan.CANDIDATE);
                    expect(helper, dim, WorldLayer.PASSIVE_SPAWN, FarmSpawnScan.BLOCKED);
                    expect(helper, wall, WorldLayer.PASSIVE_SPAWN, FarmSpawnScan.BLOCKED);
                } finally {
                    rule.set(originalRule, null);
                }
            }
        });
    }

    private static void place(ServerLevel level, BlockPos pos, Block block) {
        level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    private static void expect(GameTestHelper helper, BlockPos pos, WorldLayer layer, int expected) {
        var scan = new FarmSpawnScan(helper.getLevel(), pos, 0, layer);
        scan.advance(helper.getLevel(), Long.MAX_VALUE, 1);
        var result = scan.snapshot();
        int value = result.tiles().getFirst().value();
        helper.assertTrue(result.complete() && value == expected,
                "Expected " + layer + " status " + expected + " at " + pos + ", observed " + value);
    }

    private static final class FixtureSource implements AutoCloseable {
        private static final ChunkPos REMOTE = new ChunkPos(-1_250_000, 1_250_000);
        private final ServerLevel level;
        private final LevelChunk chunk;
        private final Structure structure;
        private final Map<Structure, StructureStart> previousStarts;
        private final Map<Structure, LongSet> previousReferences;
        private final boolean previouslyUnsaved;

        private FixtureSource(ServerLevel level, BlockPos pos, ResourceKey<Structure> key, BoundingBox bounds) {
            this.level = level;
            ChunkPos at = new ChunkPos(pos);
            chunk = level.getChunk(at.x, at.z);
            structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).getOrThrow(key);
            previousStarts = Map.copyOf(chunk.getAllStarts());
            previousReferences = Map.copyOf(chunk.getAllReferences());
            previouslyUnsaved = chunk.isUnsaved();
            var references = new HashMap<>(previousReferences);
            references.put(structure, LongOpenHashSet.of(at.toLong()));
            chunk.setAllReferences(references);
            chunk.setStartForStructure(structure, new StructureStart(structure, at, 1, new PiecesContainer(List.of(piece(bounds)))));
        }

        void addUnloadedReference() { chunk.addReferenceForStructure(structure, REMOTE.toLong()); }

        boolean remoteChunkIsUnloaded() { return level.getChunkSource().getChunkNow(REMOTE.x, REMOTE.z) == null; }

        @Override public void close() {
            chunk.setAllReferences(previousReferences);
            chunk.setAllStarts(previousStarts);
            chunk.setUnsaved(previouslyUnsaved);
        }

        private static StructurePiece piece(BoundingBox bounds) {
            return new StructurePiece(StructurePieceType.BURIED_TREASURE_PIECE, 0, bounds) {
                @Override protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

                @Override public void postProcess(WorldGenLevel level, StructureManager manager, ChunkGenerator generator,
                        RandomSource random, BoundingBox area, ChunkPos chunk, BlockPos pos) {
                    throw new AssertionError("Inspection must not place structure blocks");
                }
            };
        }
    }
}
