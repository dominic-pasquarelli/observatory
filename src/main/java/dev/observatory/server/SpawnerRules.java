package dev.observatory.server;

import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.spawner.LightOdds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.SpawnData;
import net.minecraft.world.level.block.InfestedBlock;

import java.util.Map;
import javax.annotation.Nullable;

/**
 * The spawn rules a placed spawner applies at one block, as a chance, for the vanilla mobs whose rules were read
 * from Minecraft 1.21.1 and NeoForge 21.1.265.
 *
 * <p>With no stored custom rules the spawner runs the mob type's placement rule ({@code SpawnPlacements}) and then,
 * through NeoForge's {@code checkSpawnPositionSpawner}, the new mob's own {@code checkSpawnRules}; for walking
 * monsters that is the walk-target light limit. Stored custom rules replace both, and keep only the Peaceful check
 * for hostile mobs. Mods can still change the result through NeoForge's spawn events, which this does not run.
 *
 * <p>Reads light, difficulty, weather and player positions on the server thread. Rolls use the engine's own
 * chances, never the level's random source.
 */
final class SpawnerRules {
    /** The placement rule of each mob modelled here. Other mobs get {@link Rules#NOT_MODELLED}. */
    private static final Map<EntityType<?>, Rules> MODELLED = Map.of(
            EntityType.ZOMBIE, Rules.DARK_MONSTER, EntityType.SKELETON, Rules.DARK_MONSTER,
            EntityType.SPIDER, Rules.DARK_MONSTER, EntityType.CAVE_SPIDER, Rules.DARK_MONSTER,
            EntityType.BLAZE, Rules.ANY_LIGHT_MONSTER, EntityType.SILVERFISH, Rules.SILVERFISH,
            EntityType.MAGMA_CUBE, Rules.MAGMA_CUBE);
    private static final int LIGHT_SAMPLES = 8192;
    /** A silverfish spawn fails while a non-creative player is this close to the block's centre. */
    private static final double SILVERFISH_PLAYER_DISTANCE = 5.0;

    private final Rules rules;
    private final boolean hostile;
    @Nullable private final SpawnData.CustomSpawnRules custom;
    private final double[] lightAtLeast;
    private final boolean lightSampled;

    private SpawnerRules(Rules rules, boolean hostile, @Nullable SpawnData.CustomSpawnRules custom,
            double[] lightAtLeast, boolean lightSampled) {
        this.rules = rules;
        this.hostile = hostile;
        this.custom = custom;
        this.lightAtLeast = lightAtLeast;
        this.lightSampled = lightSampled;
    }

    /** Picks the rules for the spawner's next entry. {@code entityTag} is read, never changed. */
    static SpawnerRules of(ServerLevel level, @Nullable EntityType<?> type, @Nullable CompoundTag entityTag,
            @Nullable SpawnData.CustomSpawnRules custom) {
        IntProvider test = level.dimensionType().monsterSpawnLightTest();
        boolean sampled = !(test instanceof UniformInt) && !(test instanceof ConstantInt);
        double[] atLeast = lightTable(test);
        if (type == null) return new SpawnerRules(Rules.NO_ENTITY, false, null, atLeast, sampled);
        boolean hostile = !type.getCategory().isFriendly();
        if (custom != null) return new SpawnerRules(Rules.CUSTOM, hostile, custom, atLeast, false);
        // Other entity data can change the mob's size, kind or behaviour, so its rules are not assumed.
        boolean plain = entityTag != null && entityTag.size() == 1;
        Rules rules = plain ? MODELLED.getOrDefault(type, Rules.NOT_MODELLED) : Rules.NOT_MODELLED;
        return new SpawnerRules(rules, hostile, null, atLeast, sampled && rules == Rules.DARK_MONSTER);
    }

    Rules rules() { return rules; }

    boolean lightSampled() { return lightSampled; }

    boolean modelled() { return rules != Rules.NOT_MODELLED && rules != Rules.NO_ENTITY; }

    /**
     * The chance the rules pass at this block, and the reason when they never do. Unknown when the block's light
     * isn't settled or the rules aren't modelled.
     */
    Verdict check(ServerLevel level, WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (!modelled()) return Verdict.UNKNOWN;
        // Every modelled placement rule, and stored custom rules for a hostile mob, fail on Peaceful.
        if (hostile && level.getDifficulty() == Difficulty.PEACEFUL) return Verdict.never(Kind.PEACEFUL);
        if (rules == Rules.MAGMA_CUBE) return Verdict.ALWAYS;
        var chunk = terrain.chunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || !chunk.isLightCorrect()) return Verdict.UNKNOWN;
        if (rules == Rules.CUSTOM) {
            return custom.isValidPosition(pos, level) ? Verdict.ALWAYS : Verdict.never(Kind.CUSTOM_RULE);
        }
        float ambient = level.dimensionType().ambientLight();
        if (rules == Rules.SILVERFISH) {
            if (level.getNearestPlayer(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                    SILVERFISH_PLAYER_DISTANCE, EntitySelector.NO_CREATIVE_OR_SPECTATOR) != null) {
                return Verdict.never(Kind.PLAYER_NEAR);
            }
            // Silverfish rate stone they can hide in above any light level.
            if (InfestedBlock.isCompatibleHostBlock(terrain.getBlockState(pos.below()))) return Verdict.ALWAYS;
            return walkTarget(level, pos, ambient);
        }
        if (rules == Rules.ANY_LIGHT_MONSTER) return walkTarget(level, pos, ambient);
        // DARK_MONSTER: Monster.isDarkEnoughToSpawn, then the walk-target limit.
        int sky = level.getBrightness(LightLayer.SKY, pos);
        int block = level.getBrightness(LightLayer.BLOCK, pos);
        int raw = level.isThundering() ? level.getMaxLocalRawBrightness(pos, 10) : level.getMaxLocalRawBrightness(pos);
        double chance = LightOdds.monsterLight(sky, block, level.dimensionType().monsterSpawnBlockLightLimit(), raw,
                lightAtLeast);
        if (chance > 0 && !LightOdds.walkTargetPasses(level.getMaxLocalRawBrightness(pos), ambient)) chance = 0;
        return chance > 0 ? new Verdict(chance, Kind.TOO_BRIGHT) : Verdict.never(Kind.TOO_BRIGHT);
    }

    private static Verdict walkTarget(ServerLevel level, BlockPos pos, float ambient) {
        return LightOdds.walkTargetPasses(level.getMaxLocalRawBrightness(pos), ambient)
                ? Verdict.ALWAYS : Verdict.never(Kind.TOO_BRIGHT);
    }

    /** The light provider's {@code atLeast} table, exact for uniform and constant providers. */
    static double[] lightTable(IntProvider test) {
        if (test instanceof UniformInt || test instanceof ConstantInt) {
            return LightOdds.uniform(test.getMinValue(), test.getMaxValue());
        }
        // A private, seeded random: the level's own random state is never drawn from.
        RandomSource random = RandomSource.create(0x5EA5_0B5E_77A7L);
        var values = new int[LIGHT_SAMPLES];
        for (int i = 0; i < values.length; i++) values[i] = test.sample(random);
        return LightOdds.sampled(values);
    }

    /**
     * {@code chance} that the rules pass, in 0..1, or -1 when unknown. {@code reason} names what fails when they
     * don't; a chance of 1 has no reason.
     */
    record Verdict(double chance, Kind reason) {
        static final Verdict ALWAYS = new Verdict(1, Kind.PASSES);
        static final Verdict UNKNOWN = new Verdict(-1, Kind.UNKNOWN);

        static Verdict never(Kind reason) { return new Verdict(0, reason); }

        boolean known() { return chance >= 0; }
    }
}
