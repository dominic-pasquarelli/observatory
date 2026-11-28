package dev.observatory.server;

import dev.observatory.Observatory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces.WoodlandMansionPiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AllayInspectorGameTests {
    @GameTest(template = "empty")
    public static void observesDanceAndDuplicationCooldownWithoutChangingThem(GameTestHelper helper) {
        BlockPos jukeboxPosition = new BlockPos(3, 2, 3);
        helper.setBlock(jukeboxPosition, Blocks.JUKEBOX);
        Allay allay = helper.spawn(EntityType.ALLAY, new BlockPos(3, 2, 2));
        var initial = AllayInspector.inspect(allay);
        helper.assertTrue(initial != null && !initial.dancing() && initial.canDuplicate() && initial.cooldownTicks() == 0,
                "A fresh, stationary allay has the duplication flag but is not dancing");

        CompoundTag saved = new CompoundTag();
        saved.putLong("DuplicationCooldown", 1234L);
        saved.putBoolean("CanDuplicate", false);
        allay.readAdditionalSaveData(saved);
        allay.setJukeboxPlaying(helper.absolutePos(jukeboxPosition), true);

        var level = helper.getLevel();
        long gameTick = level.getGameTime();
        int nearbyAllays = level.getEntitiesOfClass(Allay.class, allay.getBoundingBox().inflate(8)).size();
        var observed = AllayInspector.inspect(allay);
        helper.assertTrue(observed != null && observed.dancing() && !observed.canDuplicate()
                        && observed.cooldownTicks() == 1234L,
                "A dancing allay can remain on cooldown");
        helper.assertTrue(allay.isDancing() && !allay.canDuplicate() && allay.duplicationCooldown == 1234L,
                "Observing does not change dance, cooldown or duplication flag");
        helper.assertTrue(level.getGameTime() == gameTick
                        && level.getEntitiesOfClass(Allay.class, allay.getBoundingBox().inflate(8)).size() == nearbyAllays,
                "Observing does not tick the world or create an allay");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void structureBordersPrioritizeRecordedAllaySourcePieces(GameTestHelper helper) {
        var level = helper.getLevel();
        var origin = helper.absolutePos(new BlockPos(5, 2, 5));
        var chunk = level.getChunk(origin.getX() >> 4, origin.getZ() >> 4);
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var outpost = registry.getHolderOrThrow(BuiltinStructures.PILLAGER_OUTPOST).value();
        var mansion = registry.getHolderOrThrow(BuiltinStructures.WOODLAND_MANSION).value();
        var templates = level.getStructureManager();
        var oldStarts = Map.copyOf(chunk.getAllStarts());
        boolean wasUnsaved = chunk.isUnsaved();

        var ordinaryCage = cage(templates, "feature_cage1", origin);
        List<StructurePiece> outpostPieces = new ArrayList<>(Collections.nCopies(129, ordinaryCage));
        outpostPieces.add(cage(templates, "feature_cage_with_allays", origin));
        var mansionJail = new WoodlandMansionPiece(templates, "2x2_a1", origin, Rotation.NONE);
        try {
            chunk.setStartForStructure(outpost,
                    new StructureStart(outpost, chunk.getPos(), 0, new PiecesContainer(outpostPieces)));
            chunk.setStartForStructure(mansion,
                    new StructureStart(mansion, chunk.getPos(), 0, new PiecesContainer(List.of(mansionJail))));

            var scan = new StructureAreaScan(level, origin, 0);
            scan.advance(level, Long.MAX_VALUE, 64);
            helper.assertTrue(scan.complete(), "Resident start metadata should finish within the sample budget");
            var marked = scan.snapshot().structures().stream().filter(box -> box.allaySource()).toList();
            helper.assertTrue(marked.size() == 2 && marked.stream().allMatch(box -> box.piece())
                            && marked.stream().anyMatch(box -> box.kind().equals(BuiltinStructures.PILLAGER_OUTPOST.location().toString()))
                            && marked.stream().anyMatch(box -> box.kind().equals(BuiltinStructures.WOODLAND_MANSION.location().toString())),
                    "The allay cage and jail room are marked even after the regular piece budget fills");
            helper.assertTrue(!AllayInspector.isSourcePiece(BuiltinStructures.PILLAGER_OUTPOST.location(), ordinaryCage),
                    "The ordinary cage is not the recorded allay generation piece");
        } finally {
            chunk.setAllStarts(oldStarts);
            chunk.setUnsaved(wasUnsaved);
        }
        helper.succeed();
    }

    private static PoolElementStructurePiece cage(StructureTemplateManager templates, String name, BlockPos origin) {
        var element = StructurePoolElement.legacy("pillager_outpost/" + name)
                .apply(StructureTemplatePool.Projection.RIGID);
        return new PoolElementStructurePiece(templates, element, origin, 0, Rotation.NONE,
                BoundingBox.fromCorners(origin, origin.offset(2, 2, 2)), JigsawStructure.DEFAULT_LIQUID_SETTINGS);
    }
}
