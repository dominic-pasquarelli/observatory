package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Preference;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Source;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Which wander rule each vanilla mob gets, and a whole wander check on a cow by grass and
 * stone: its odds add up, the grass draws the cow, and nothing about the cow, its navigation,
 * the time or the loaded chunks changes.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WanderScanGameTests {
    @GameTest(template = "empty", skyAccess = true)
    public static void wanderRulesFollowEachMobsOwnGoals(GameTestHelper helper) {
        floor(helper);
        var level = helper.getLevel();
        Mob cow = spawn(helper, EntityType.COW, new BlockPos(2, 1, 2));
        Mob creeper = spawn(helper, EntityType.CREEPER, new BlockPos(5, 1, 2));
        Mob golem = spawn(helper, EntityType.IRON_GOLEM, new BlockPos(9, 1, 2));
        Mob villager = spawn(helper, EntityType.VILLAGER, new BlockPos(13, 1, 2));
        Mob spider = spawn(helper, EntityType.SPIDER, new BlockPos(2, 1, 9));
        Mob tethered = spawn(helper, EntityType.SHEEP, new BlockPos(8, 1, 9));
        tethered.restrictTo(tethered.blockPosition(), 5);
        // A one-block pool walled two high, so the water stays put and the cow stays in it.
        for (var side : new BlockPos[] {new BlockPos(11, 0, 9), new BlockPos(13, 0, 9), new BlockPos(12, 0, 8), new BlockPos(12, 0, 10)}) {
            helper.setBlock(side.above(), Blocks.STONE);
            helper.setBlock(side.above(2), Blocks.STONE);
        }
        helper.setBlock(new BlockPos(12, 1, 9), Blocks.WATER);
        Mob swimmer = spawn(helper, EntityType.COW, new BlockPos(12, 1, 9));

        WanderRule rule = WanderRule.next(level, cow);
        helper.assertTrue(rule.source() == Source.STROLL_DRY && rule.sampler() == Sampler.LAND && rule.horizontal() == 10
                && rule.vertical() == 7 && Math.abs(rule.exactShare() - 0.001F) < 1e-6 && rule.preference() == Preference.GRASS,
                "A cow strolls avoiding water, prefers grass, and rarely skips the move to the surface: " + rule);
        rule = WanderRule.next(level, creeper);
        helper.assertTrue(rule.supported() && rule.preference() == Preference.DARK, "A creeper prefers darkness: " + rule);
        rule = WanderRule.next(level, golem);
        helper.assertTrue(rule.source() == Source.GOLEM && rule.share() < 1, "An iron golem's picks anywhere are only part: " + rule);
        helper.assertTrue(!WanderRule.next(level, villager).supported() && WanderRule.area(level, villager).supported()
                && WanderRule.area(level, villager).source() == Source.VILLAGER_IDLE,
                "A villager outside any village has no modelled next pick but an idle area rule");
        rule = WanderRule.next(level, spider);
        helper.assertTrue(rule.supported() && rule.note() != null && rule.note().contains("climbs"),
                "A spider picks like a creeper but climbs, so reach is left open: " + rule);
        helper.assertTrue(!WanderRule.next(level, tethered).supported(), "A tethered mob's picks bend toward its tether");
        // Being in water is read on the mob's next tick.
        helper.succeedWhen(() -> {
            helper.assertTrue(swimmer.isInWaterOrBubble(), "The cow is in its pool");
            WanderRule wet = WanderRule.next(level, swimmer);
            helper.assertTrue(wet.horizontal() == 15 && wet.fallback() && wet.exactShare() == 0,
                    "In water a cow draws from the wider box and falls back to the plain stroll: " + wet);
            WanderRule area = WanderRule.area(level, swimmer);
            helper.assertTrue(area.horizontal() == 10 && !area.fallback(), "Its area pull stays the dry stroll: " + area);
        });
    }

    @GameTest(template = "empty", skyAccess = true, timeoutTicks = 200)
    public static void wanderCheckAddsUpAndChangesNothing(GameTestHelper helper) {
        floor(helper);
        for (int x = 0; x < 8; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.GRASS_BLOCK);
        Mob cow = spawn(helper, EntityType.COW, new BlockPos(8, 1, 8));
        var level = helper.getLevel();
        List<String> before = state(helper, cow);
        WanderScan scan = WanderScan.of(level, cow, 16);
        helper.assertTrue(scan.running(), "The check starts");
        scan.advance(Long.MAX_VALUE);
        List<String> after = state(helper, cow);
        for (int i = 0; i < before.size(); i++) {
            helper.assertTrue(before.get(i).equals(after.get(i)), "Unchanged: " + before.get(i) + " became " + after.get(i));
        }
        helper.succeedWhen(() -> {
            helper.assertFalse(scan.running(), "The model is still running");
            View view = scan.snapshot();
            helper.assertTrue(view.status() == Status.READY, "The check is ready: " + view.notes());
            double next = view.nextNone(), grass = 0, stone = 0;
            for (WanderData.Cell cell : view.cells()) {
                next += view.next(cell);
                BlockPos relative = helper.relativePos(new BlockPos(cell.x(), cell.y(), cell.z()));
                if (relative.getY() != 1 || relative.getZ() < 0 || relative.getZ() > 15) continue;
                if (relative.getX() >= 0 && relative.getX() < 8) grass += view.pull(cell);
                else if (relative.getX() >= 8 && relative.getX() < 16) stone += view.pull(cell);
            }
            helper.assertTrue(Math.abs(next - 1) < 0.01, "Next-pick odds and no pick add up to 1, not " + next);
            helper.assertTrue(view.starts() > 100 && view.pullScale() > 0, "The area pull averages the pen's spots");
            helper.assertTrue(grass > 2 * stone, "Grass draws the cow: " + grass + " on grass, " + stone + " on stone");
        });
    }

    private static List<String> state(GameTestHelper helper, Mob mob) {
        var level = helper.getLevel();
        var state = new ArrayList<String>();
        state.add("mob data: " + mob.saveWithoutId(new CompoundTag()));
        state.add("navigation: " + mob.getNavigation().getPath() + " to " + mob.getNavigation().getTargetPos());
        state.add("time: " + level.getDayTime() + " " + level.getGameTime());
        state.add("loaded chunks: " + level.getChunkSource().getLoadedChunksCount());
        return state;
    }

    private static Mob spawn(GameTestHelper helper, EntityType<? extends Mob> type, BlockPos at) {
        Mob mob = helper.spawn(type, at);
        mob.setNoAi(true);
        return mob;
    }

    private static void floor(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        // A two-high stone wall keeps the walkable area to the arena.
        for (int i = -1; i <= 16; i++) {
            for (int y = 1; y <= 2; y++) {
                helper.setBlock(i, y, -1, Blocks.STONE);
                helper.setBlock(i, y, 16, Blocks.STONE);
                helper.setBlock(-1, y, i, Blocks.STONE);
                helper.setBlock(16, y, i, Blocks.STONE);
            }
        }
    }
}
