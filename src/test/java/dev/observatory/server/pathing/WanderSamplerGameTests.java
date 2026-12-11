package dev.observatory.server.pathing;

import dev.observatory.Observatory;
import dev.observatory.wander.WanderGrid;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.util.GoalUtils;
import net.minecraft.world.entity.ai.util.LandRandomPos;
import net.minecraft.world.entity.ai.util.RandomPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The wander check maps every random draw with {@link WanderSampler}, its own copy of the
 * engine's rules. This holds it to the engine's own functions, draw by draw: LandRandomPos's
 * public steps for the move to the surface, and the GoalUtils checks DefaultRandomPos applies
 * for the plain pick. The arena has grass, a pool, shade, leaves, glass, magma, a fence and a
 * floating pillar beside a one-block ledge, and three mobs with three different scores.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WanderSamplerGameTests {
    private static final Logger LOGGER = LoggerFactory.getLogger(WanderSamplerGameTests.class);
    private static final int GROUND = 2;
    private static final int H = 10, V = 7;
    private static final BlockPos PILLAR_TOP = new BlockPos(10, GROUND + 7, 3);
    private static final BlockPos LEDGE_TOP = new BlockPos(12, GROUND + 7, 3);

    @GameTest(template = "empty", skyAccess = true)
    public static void wanderDrawsMatchTheEngine(GameTestHelper helper) {
        arena(helper);
        var differences = new ArrayList<String>();
        var totals = new int[3]; // kept, moved up to the surface, dropped
        List<PathfinderMob> mobs = List.of(spawn(helper, EntityType.VILLAGER, new BlockPos(3, GROUND, 12)),
                spawn(helper, EntityType.COW, new BlockPos(12, GROUND, 12)),
                spawn(helper, EntityType.CREEPER, new BlockPos(6, GROUND, 6)));
        for (PathfinderMob mob : mobs) {
            var terrain = new LoadedTerrain(helper.getLevel());
            WalkRules rules = WalkRules.of(mob, terrain);
            helper.assertTrue(rules != null, mob.getType() + " walks by vanilla ground rules");
            for (boolean land : new boolean[] {true, false}) compare(mob, rules, land, differences, totals);
            terrain.release();
            forgetEnginePathTypes(helper, mob.blockPosition());
        }
        LOGGER.info("Wander draw parity: {} kept, {} moved to the surface, {} dropped, {} differences",
                totals[0], totals[1], totals[2], differences.size());
        if (!differences.isEmpty()) {
            helper.fail(differences.size() + " draws differ from the engine, first: "
                    + String.join("; ", differences.subList(0, Math.min(4, differences.size()))));
        }
        helper.assertTrue(totals[0] > 0 && totals[1] > 0 && totals[2] > 0, "The arena keeps, moves and drops draws");
        helper.succeed();
    }

    @GameTest(template = "empty", skyAccess = true)
    public static void deepGroundCatchesMoreDraws(GameTestHelper helper) {
        arena(helper);
        PathfinderMob villager = spawn(helper, EntityType.VILLAGER, new BlockPos(11, GROUND, 3));
        BlockPos at = villager.blockPosition();
        var terrain = new LoadedTerrain(helper.getLevel());
        WalkRules rules = WalkRules.of(villager, terrain);
        helper.assertTrue(rules != null, "Villagers walk by vanilla ground rules");
        var sampler = new WanderSampler(rules, true, at.getX() - H, at.getY() - V, at.getZ() - H, 2 * H + 1, 2 * V + 1, 2 * H + 1);
        sampler.advance(Long.MAX_VALUE);
        terrain.release();
        BlockPos pillar = helper.absolutePos(PILLAR_TOP), ledge = helper.absolutePos(LEDGE_TOP);
        // The engine's own count of draws that end on each spot.
        int pillarDraws = 0, ledgeDraws = 0;
        for (int dx = -H; dx <= H; dx++) {
            for (int dy = -V; dy <= V; dy++) {
                for (int dz = -H; dz <= H; dz++) {
                    BlockPos target = landDraw(villager, new BlockPos(dx, dy, dz));
                    if (pillar.equals(target)) pillarDraws++;
                    if (ledge.equals(target)) ledgeDraws++;
                }
            }
        }
        forgetEnginePathTypes(helper, at);
        helper.assertTrue(pillarDraws == 5 && ledgeDraws == 1, "The engine sends 5 draws to the top of a 5-block pillar and 1 to"
                + " a one-block ledge, not " + pillarDraws + " and " + ledgeDraws);
        WanderGrid.Pick pick = sampler.grid().next(at.getX(), at.getY(), at.getZ(), H, V);
        double pillarOdds = odds(sampler, pick, pillar), ledgeOdds = odds(sampler, pick, ledge);
        helper.assertTrue(ledgeOdds > 0 && Math.abs(pillarOdds - 5 * ledgeOdds) < 1e-12,
                "The pillar top is 5 times as likely as the ledge, not " + pillarOdds + " against " + ledgeOdds);
        helper.succeed();
    }

    /**
     * The engine's checks cache path types level-wide, and a draw box reaches into neighbouring
     * tests, whose own checks look for cache entries. Forget every one these calls could make.
     */
    private static void forgetEnginePathTypes(GameTestHelper helper, BlockPos at) {
        var cache = helper.getLevel().getPathTypeCache();
        for (BlockPos pos : BlockPos.betweenClosed(at.offset(-H - 1, -V - 2, -H - 1), at.offset(H + 1, V + 1, H + 1))) {
            cache.invalidate(pos);
        }
    }

    private static double odds(WanderSampler sampler, WanderGrid.Pick pick, BlockPos spot) {
        for (int i = 0; i < sampler.targetCount(); i++) if (sampler.target(i) == spot.asLong()) return pick.odds()[i];
        return 0;
    }

    private static void compare(PathfinderMob mob, WalkRules rules, boolean land, List<String> differences, int[] totals) {
        BlockPos at = mob.blockPosition();
        var sampler = new WanderSampler(rules, land, at.getX() - H, at.getY() - V, at.getZ() - H, 2 * H + 1, 2 * V + 1, 2 * H + 1);
        sampler.advance(Long.MAX_VALUE);
        for (int dx = -H; dx <= H; dx++) {
            for (int dz = -H; dz <= H; dz++) {
                int[] column = sampler.column(at.getX() + dx, at.getZ() + dz);
                for (int dy = -V; dy <= V; dy++) {
                    var offset = new BlockPos(dx, dy, dz);
                    int value = column[dy + V];
                    String where = mob.getType().getDescriptionId() + (land ? " land " : " exact ") + offset.toShortString();
                    if (value == WanderGrid.UNKNOWN) {
                        differences.add(where + ": unknown");
                        continue;
                    }
                    BlockPos ours = value >= 0 ? BlockPos.of(sampler.target(value)) : null;
                    BlockPos engine = land ? landDraw(mob, offset) : exactDraw(mob, offset);
                    if (!Objects.equals(ours, engine)) {
                        differences.add(where + ": engine " + engine + ", ours " + ours);
                    } else if (ours == null) {
                        totals[2]++;
                    } else {
                        float score = mob.getWalkTargetValue(ours);
                        if (Float.compare(score, sampler.score(value)) != 0) {
                            differences.add(where + ": engine scores " + score + ", ours " + sampler.score(value));
                        }
                        totals[0]++;
                        if (!ours.equals(at.offset(offset))) totals[1]++;
                    }
                }
            }
        }
    }

    /** LandRandomPos.getPos's step for one draw, through the engine's public functions. */
    @Nullable
    private static BlockPos landDraw(PathfinderMob mob, BlockPos offset) {
        BlockPos toward = LandRandomPos.generateRandomPosTowardDirection(mob, H, false, offset);
        return toward == null ? null : LandRandomPos.movePosUpOutOfSolid(mob, toward);
    }

    /** DefaultRandomPos.generateRandomPosTowardDirection, which is private, from the checks it makes. */
    @Nullable
    private static BlockPos exactDraw(PathfinderMob mob, BlockPos offset) {
        BlockPos raw = RandomPos.generateRandomPosTowardDirection(mob, H, mob.getRandom(), offset);
        return !GoalUtils.isOutsideLimits(raw, mob) && !GoalUtils.isRestricted(false, mob, raw)
                && !GoalUtils.isNotStable(mob.getNavigation(), raw) && !GoalUtils.hasMalus(mob, raw) ? raw : null;
    }

    private static <T extends PathfinderMob> T spawn(GameTestHelper helper, EntityType<T> type, BlockPos at) {
        T mob = helper.spawn(type, at);
        mob.setNoAi(true);
        return mob;
    }

    private static void arena(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                helper.setBlock(x, 0, z, Blocks.STONE);
                boolean pool = x >= 2 && x <= 4 && z >= 2 && z <= 4;
                boolean grass = x <= 5 && z >= 10;
                helper.setBlock(x, 1, z, pool ? Blocks.WATER : grass ? Blocks.GRASS_BLOCK : Blocks.STONE);
            }
        }
        // Shade for the creeper: a stone roof with a torch-lit corner.
        for (int x = 7; x <= 9; x++) for (int z = 7; z <= 9; z++) helper.setBlock(x, GROUND + 2, z, Blocks.STONE);
        helper.setBlock(9, GROUND, 9, Blocks.TORCH);
        helper.setBlock(14, GROUND, 8, Blocks.OAK_LEAVES);
        helper.setBlock(14, GROUND + 1, 8, Blocks.OAK_LEAVES);
        helper.setBlock(13, GROUND, 13, Blocks.GLASS);
        helper.setBlock(6, 1, 13, Blocks.MAGMA_BLOCK);
        for (int z = 0; z <= 4; z++) helper.setBlock(6, GROUND, z, Blocks.OAK_FENCE);
        // A floating 5-block pillar and a one-block ledge, both topped at the same height.
        for (int y = GROUND + 2; y <= GROUND + 6; y++) helper.setBlock(PILLAR_TOP.getX(), y, PILLAR_TOP.getZ(), Blocks.STONE);
        helper.setBlock(LEDGE_TOP.below(), Blocks.STONE);
    }
}
