package dev.observatory.server;

import dev.observatory.model.InspectionData.AllayView;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces.WoodlandMansionPiece;

/** Observes the vanilla interaction gates without ticking, duplicating or saving the mob. */
final class AllayInspector {
    private static final ResourceLocation OUTPOST_CAGE =
            ResourceLocation.withDefaultNamespace("pillager_outpost/feature_cage_with_allays");
    private static final String MANSION_JAIL = "2x2_a1";

    private AllayInspector() {}

    @Nullable
    static AllayView inspect(Allay allay) {
        if (allay.getClass() != Allay.class) return null;
        return new AllayView(allay.isDancing(), allay.canDuplicate(), Math.max(0L, allay.duplicationCooldown));
    }

    static boolean supportsSourcePieces(ResourceLocation structure) {
        return structure.equals(BuiltinStructures.PILLAGER_OUTPOST.location())
                || structure.equals(BuiltinStructures.WOODLAND_MANSION.location());
    }

    static boolean isSourcePiece(ResourceLocation structure, StructurePiece piece) {
        if (structure.equals(BuiltinStructures.PILLAGER_OUTPOST.location())
                && piece instanceof PoolElementStructurePiece poolPiece
                && poolPiece.getElement() instanceof SinglePoolElement element) {
            return element.template.left().filter(OUTPOST_CAGE::equals).isPresent();
        }
        return structure.equals(BuiltinStructures.WOODLAND_MANSION.location())
                && piece instanceof WoodlandMansionPiece mansionPiece
                && MANSION_JAIL.equals(mansionPiece.templateName);
    }
}
