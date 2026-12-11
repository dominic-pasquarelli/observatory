package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Route;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The village check on real blocks and villagers: a bell, an open bed and a composter one
 * villager can walk to, and a bed walled in for another. The check must plan the routes the
 * villagers would try and change nothing: not the villagers, their memories or paths, the POI
 * tickets, the time or the loaded chunks. The smallest box keeps neighbouring tests' villagers out.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VillageScanGameTests {
    private static final BlockPos BELL = new BlockPos(8, 1, 8);
    private static final BlockPos OPEN_BED = new BlockPos(3, 1, 4);
    private static final BlockPos WALLED_BED = new BlockPos(12, 1, 13);
    private static final BlockPos COMPOSTER = new BlockPos(12, 1, 3);

    @GameTest(template = "empty", skyAccess = true)
    public static void villageCheckPlansRoutesAndChangesNothing(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        village(helper);
        Villager farmer = villager(helper, new BlockPos(6, 1, 6), OPEN_BED, COMPOSTER);
        Villager walledOut = villager(helper, new BlockPos(9, 1, 10), WALLED_BED, null);
        var before = state(helper, List.of(farmer, walledOut));

        VillageScan scan = VillageScan.bell(level, helper.absolutePos(BELL), 8);
        for (int slice = 0; slice < 10_000 && scan.running(); slice++) scan.advance(System.nanoTime() + 5_000_000L);
        View view = scan.snapshot();

        helper.assertTrue(!scan.running(), "The check finishes");
        helper.assertTrue(view.status() == Status.READY, "The check is ready: " + view.note());
        helper.assertTrue(view.residents().size() == 2, "Both villagers are in the check: " + view.residents().size());
        helper.assertTrue(!view.cells().isEmpty(), "The walk area has standing spots");
        int farmerIndex = index(view, farmer), walledIndex = index(view, walledOut);
        for (Purpose purpose : Purpose.values()) {
            Route route = route(view, farmerIndex, null, purpose);
            helper.assertTrue(route != null && route.outcome().arrives(),
                    "The farmer's route to its " + purpose + " arrives: " + (route == null ? "none" : route.outcome()));
        }
        Route walled = route(view, walledIndex, null, Purpose.HOME);
        helper.assertTrue(walled != null && walled.outcome() == Outcome.SHORT && walled.gap() > Purpose.HOME.arrive(),
                "The walled-in bed's route falls short: " + (walled == null ? "none" : walled.outcome() + " " + walled.gap()));
        helper.assertTrue(route(view, walledIndex, Purpose.HOME, Purpose.MEET) == null,
                "No day route leaves a bed the villager never reaches");
        Route back = route(view, walledIndex, Purpose.MEET, Purpose.HOME);
        helper.assertTrue(back != null && back.outcome() == Outcome.SHORT, "The day route from the bell back to the walled bed falls short");
        helper.assertTrue(route(view, farmerIndex, Purpose.HOME, Purpose.WORK) != null, "The farmer's day goes from bed to work");
        helper.assertTrue(view.findings().stream().anyMatch(finding -> finding.text().startsWith("1 villager can't walk to its bed")),
                "A finding names the villager that can't reach its bed: " + view.findings());
        helper.assertTrue(view.markers().stream().anyMatch(marker -> marker.kind() == VillageData.MarkerKind.SHORT_END),
                "Where the short route stops is marked");

        var after = state(helper, List.of(farmer, walledOut));
        for (int index = 0; index < before.size(); index++) {
            helper.assertTrue(before.get(index).equals(after.get(index)), "The check changed " + before.get(index).split(":")[0]
                    + ": " + before.get(index) + " became " + after.get(index));
        }

        VillageScan single = VillageScan.villager(level, walledOut, 8);
        for (int slice = 0; slice < 10_000 && single.running(); slice++) single.advance(System.nanoTime() + 5_000_000L);
        View one = single.snapshot();
        helper.assertTrue(one.scope() == VillageData.Scope.VILLAGER && one.residents().size() == 1
                && one.residents().getFirst().has(VillageData.RESIDENT_SELECTED), "A villager check holds only that villager");
        helper.succeed();
    }

    /** Everything the check must leave alone, as comparable text. */
    private static List<String> state(GameTestHelper helper, List<Villager> villagers) {
        ServerLevel level = helper.getLevel();
        var state = new ArrayList<String>();
        for (Villager villager : villagers) {
            state.add("villager data: " + villager.saveWithoutId(new CompoundTag()));
            state.add("navigation: " + villager.getNavigation().getPath() + " to " + villager.getNavigation().getTargetPos());
            for (var memory : List.of(MemoryModuleType.HOME, MemoryModuleType.JOB_SITE, MemoryModuleType.MEETING_POINT,
                    MemoryModuleType.WALK_TARGET, MemoryModuleType.PATH, MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE)) {
                state.add("memory " + memory + ": " + villager.getBrain().getMemory(memory));
            }
        }
        for (BlockPos relative : List.of(BELL, OPEN_BED.south(), WALLED_BED.south(), COMPOSTER)) {
            BlockPos at = helper.absolutePos(relative);
            state.add("POI tickets at " + relative.toShortString() + ": "
                    + level.getPoiManager().getFreeTickets(at) + " " + level.getPoiManager().getType(at).map(Object::toString));
        }
        state.add("time: " + level.getDayTime() + " " + level.getGameTime());
        state.add("loaded chunks: " + level.getChunkSource().getLoadedChunksCount());
        return state;
    }

    private static int index(View view, Villager villager) {
        for (int index = 0; index < view.residents().size(); index++) {
            if (view.residents().get(index).id().equals(villager.getUUID())) return index;
        }
        throw new AssertionError("Villager missing from the check");
    }

    private static Route route(View view, int resident, Purpose from, Purpose to) {
        for (Route route : view.routes()) {
            if (route.resident() == resident && route.from() == from && route.to() == to) return route;
        }
        return null;
    }

    /** A villager that remembers a bed, a workstation if given, and the bell, each claimed as the game would. */
    private static Villager villager(GameTestHelper helper, BlockPos at, BlockPos bedFoot, BlockPos job) {
        ServerLevel level = helper.getLevel();
        Villager villager = helper.spawn(EntityType.VILLAGER, at);
        BlockPos head = helper.absolutePos(bedFoot.south());
        helper.assertTrue(level.getPoiManager().take(type -> type.is(PoiTypes.HOME), (type, pos) -> pos.equals(head), head, 1)
                .isPresent(), "The bed is claimed");
        villager.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), head));
        BlockPos bell = helper.absolutePos(BELL);
        helper.assertTrue(level.getPoiManager().take(type -> type.is(PoiTypes.MEETING), (type, pos) -> pos.equals(bell), bell, 1)
                .isPresent(), "The bell is claimed");
        villager.getBrain().setMemory(MemoryModuleType.MEETING_POINT, GlobalPos.of(level.dimension(), bell));
        if (job != null) {
            BlockPos station = helper.absolutePos(job);
            helper.assertTrue(level.getPoiManager().take(type -> type.is(PoiTypes.FARMER), (type, pos) -> pos.equals(station),
                    station, 1).isPresent(), "The workstation is claimed");
            villager.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), station));
        }
        return villager;
    }

    /** A stone floor with a bell, an open bed, a composter, and a bed walled in two blocks high. */
    private static void village(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        helper.setBlock(BELL, Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.FLOOR));
        bed(helper, OPEN_BED);
        helper.setBlock(COMPOSTER, Blocks.COMPOSTER);
        for (int x = WALLED_BED.getX() - 1; x <= WALLED_BED.getX() + 1; x++) {
            for (int z = WALLED_BED.getZ() - 1; z <= WALLED_BED.getZ() + 2; z++) {
                if (x == WALLED_BED.getX() && (z == WALLED_BED.getZ() || z == WALLED_BED.getZ() + 1)) continue;
                for (int y = 1; y <= 2; y++) helper.setBlock(x, y, z, Blocks.STONE);
            }
        }
        bed(helper, WALLED_BED);
    }

    private static void bed(GameTestHelper helper, BlockPos foot) {
        var state = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        helper.setBlock(foot, state.setValue(BedBlock.PART, BedPart.FOOT));
        helper.setBlock(foot.south(), state.setValue(BedBlock.PART, BedPart.HEAD));
    }
}
