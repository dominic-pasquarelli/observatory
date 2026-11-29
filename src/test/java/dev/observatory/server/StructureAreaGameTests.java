package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionLimits;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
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
public final class StructureAreaGameTests {
    @GameTest(template = "empty")
    public static void structureBordersResolveResidentReferencesWithoutLoading(GameTestHelper helper) {
        var level = helper.getLevel();
        var current = helper.absolutePos(new BlockPos(7, 3, 7));
        var query = new ChunkPos(current);
        var home = new ChunkPos(query.x + 1, query.z);
        var unavailable = new ChunkPos(-1_250_000, 1_250_000);
        var queryChunk = level.getChunk(query.x, query.z);
        var startChunk = level.getChunk(home.x, home.z);
        var origin = new BlockPos(query.getMinBlockX() + 8, current.getY(), query.getMinBlockZ() + 8);
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getHolderOrThrow(BuiltinStructures.VILLAGE_PLAINS).value();
        // A start in the next chunk can intersect the sample when its piece extends back into this chunk.
        var pieceBounds = new BoundingBox(origin.getX() - 2, 48, origin.getZ() - 3,
                home.getMinBlockX() + 2, 55, origin.getZ() + 3);
        var start = new StructureStart(structure, home, 1, new PiecesContainer(List.of(piece(pieceBounds))));
        var referencesBefore = Map.copyOf(queryChunk.getAllReferences());
        var startsBefore = Map.copyOf(startChunk.getAllStarts());
        boolean queryDirty = queryChunk.isUnsaved();
        boolean startDirty = startChunk.isUnsaved();
        var references = new HashMap<>(referencesBefore);
        references.put(structure, new LongOpenHashSet(new long[]{home.toLong(), unavailable.toLong()}));
        try {
            queryChunk.setAllReferences(references);
            startChunk.setStartForStructure(structure, start);
            helper.assertTrue(level.getChunkSource().getChunkNow(unavailable.x, unavailable.z) == null,
                    "Missing referenced chunk must begin unloaded");
            var scan = new StructureAreaScan(level, origin, 0);
            scan.advance(level, Long.MAX_VALUE, 1);
            var pending = scan.snapshot();
            helper.assertTrue(!pending.complete() && pending.structures().isEmpty(),
                    "A one-step budget only reads the reference index");
            var result = finish(helper, scan);
            String id = BuiltinStructures.VILLAGE_PLAINS.location().toString();
            helper.assertTrue(result.layer() == WorldLayer.STRUCTURES && result.tiles().isEmpty(),
                    "Structure scan should carry three-dimensional boxes rather than height-plane tiles");
            helper.assertTrue(result.structures().contains(new StructureBox(id, bounds(start.getBoundingBox()), false)),
                    "A referenced start outside the sampled chunk must return its actual inclusive worldgen bounds");
            helper.assertTrue(result.structures().contains(new StructureBox(id, bounds(pieceBounds), true)),
                    "Different piece bounds must preserve their own stored vertical coordinates");
            helper.assertTrue(result.note().contains("Unavailable starts: 1"),
                    "Unavailable referenced chunk must be visible in the scan result");
            helper.assertTrue(level.getChunkSource().getChunkNow(unavailable.x, unavailable.z) == null,
                    "Querying a missing reference must leave its chunk unloaded");

            var wider = finish(helper, new StructureAreaScan(level, origin, InspectionLimits.MAX_RADIUS + 1));
            var outline = new StructureBox(id, bounds(start.getBoundingBox()), false);
            helper.assertTrue(wider.radius() == InspectionLimits.MAX_RADIUS
                            && wider.structures().stream().filter(outline::equals).count() == 1,
                    "A start found through both metadata paths must produce one outline");

            var mapProbe = new MapDiagnosticsProbe(level, origin, 8, true);
            mapProbe.advanceStructures(level, Long.MAX_VALUE, 1);
            var mapPending = mapProbe.structures();
            helper.assertTrue(!mapPending.complete(), "The map scan should honor the step budget");
            for (int attempt = 0; attempt < 64 && !mapProbe.structures().complete(); attempt++) {
                mapProbe.advanceStructures(level, Long.MAX_VALUE, 96);
            }
            var mapResult = mapProbe.structures();
            helper.assertTrue(mapResult.complete() && mapResult.boxes().contains(outline)
                            && mapResult.boxes().stream().noneMatch(StructureBox::piece),
                    "The map should return deduplicated placement bounds without internal pieces");
            helper.assertTrue(mapResult.note().contains("Unavailable starts: 1")
                            && level.getChunkSource().getChunkNow(unavailable.x, unavailable.z) == null,
                    "The map should disclose missing structure metadata without loading that chunk");
            helper.assertTrue(queryChunk.getAllReferences().equals(references)
                            && startChunk.getStartForStructure(structure) == start && start.getReferences() == 1,
                    "Inspection must not change stored structure references or starts");
            helper.assertTrue(pending.structures().isEmpty(), "Previously captured snapshots must remain immutable");
        } finally {
            queryChunk.setAllReferences(referencesBefore);
            startChunk.setAllStarts(startsBefore);
            queryChunk.setUnsaved(queryDirty);
            startChunk.setUnsaved(startDirty);
        }
        helper.succeed();
    }

    private static WorldOverlay finish(GameTestHelper helper, StructureAreaScan scan) {
        for (int attempt = 0; attempt < 64 && !scan.complete(); attempt++) {
            scan.advance(helper.getLevel(), Long.MAX_VALUE, 96);
        }
        helper.assertTrue(scan.complete(), "Bounded resident structure scan should finish");
        return scan.snapshot();
    }

    private static BlockBounds bounds(BoundingBox box) {
        return new BlockBounds(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
    }

    private static StructurePiece piece(BoundingBox bounds) {
        return new StructurePiece(StructurePieceType.BURIED_TREASURE_PIECE, 0, bounds) {
            @Override
            protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

            @Override
            public void postProcess(WorldGenLevel level, StructureManager manager, ChunkGenerator generator,
                    RandomSource random, BoundingBox area, ChunkPos chunk, BlockPos position) {
                throw new AssertionError("Structure inspection must not place structure blocks");
            }
        };
    }
}
