package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Set;
import java.util.UUID;

/** Real server-world integration tests. This source set is excluded from the release JAR. */
@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class ObservatoryGameTests {
    @GameTest(template = "empty")
    public static void inspectorCopiesAuthoritativeStateWithoutChangingIt(GameTestHelper helper) {
        floor(helper);
        Villager villager = villager(helper, new BlockPos(4, 1, 4));
        BlockPos home = helper.absolutePos(new BlockPos(11, 1, 4));
        var level = helper.getLevel();
        var poiType = level.registryAccess().registryOrThrow(Registries.POINT_OF_INTEREST_TYPE)
                .getHolderOrThrow(PoiTypes.HOME);
        // Fixture setup intentionally creates and claims this POI. The inspector
        // must neither release it nor claim another ticket while observing it.
        level.getPoiManager().add(home, poiType);
        helper.assertTrue(level.getPoiManager().take(type -> type.is(PoiTypes.HOME),
                (type, pos) -> pos.equals(home), home, 1).isPresent(), "Fixture must reserve its home POI");
        GlobalPos assignment = GlobalPos.of(level.dimension(), home);
        villager.getBrain().setMemory(MemoryModuleType.HOME, assignment);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 3));
        Path path = path(helper, villager, new BlockPos(7, 1, 4));
        int pathIndex = path.getNextNodeIndex();
        int freeTickets = level.getPoiManager().getFreeTickets(home);
        long gameTick = level.getGameTime();
        long dayTime = level.getDayTime();
        Set<?> activities = Set.copyOf(villager.getBrain().getActiveActivities());
        var scheduledNow = villager.getBrain().getSchedule().getActivityAt((int) (dayTime % 24000));

        ServerPlayer viewer = viewer(helper, villager.blockPosition());
        var snapshot = VillagerInspector.snapshot(viewer, 16, 1, villager.getUUID(), null);
        helper.assertTrue(snapshot.villagers().size() == 1, "Selected villager must be included within cap");
        var view = snapshot.villagers().getFirst();
        helper.assertTrue(view.id().equals(villager.getUUID()), "Collector must preserve entity UUID");
        helper.assertTrue(view.destinations().stream().anyMatch(destination -> destination.kind().equals("home")
                && destination.x() == home.getX() && destination.y() == home.getY()
                && destination.z() == home.getZ()), "Home must come from its actual brain assignment");
        helper.assertTrue(view.path().size() == path.getNodeCount(), "Live navigation nodes must be copied");
        helper.assertTrue(view.pathIndex() == pathIndex, "Live navigation progress must be copied");
        helper.assertTrue(view.inventoryFoodUnits() == 12, "Food units must reflect actual carried bread");
        helper.assertTrue(view.schedule().size() == 24, "Selected runtime schedule must be sampled hourly");
        helper.assertTrue(snapshot.pois().stream().anyMatch(poi -> poi.x() == home.getX()
                && poi.y() == home.getY() && poi.z() == home.getZ() && poi.freeTickets() == freeTickets),
                "Observed POI must expose its actual reservation count");
        helper.assertTrue(villager.getNavigation().getPath() == path
                && path.getNextNodeIndex() == pathIndex, "Inspection must not replace or advance navigation");
        helper.assertTrue(villager.getBrain().getMemory(MemoryModuleType.HOME).orElseThrow().equals(assignment),
                "Inspection must preserve the home assignment");
        helper.assertTrue(villager.getBrain().getActiveActivities().equals(activities),
                "Schedule preview must not change active brain activities");
        helper.assertTrue(villager.getBrain().getSchedule().getActivityAt((int) (dayTime % 24000)) == scheduledNow,
                "Sampling another time must preserve schedule answers for the live time");
        helper.assertTrue(level.getPoiManager().getFreeTickets(home) == freeTickets,
                "Inspection must preserve POI reservations");
        helper.assertTrue(villager.getInventory().getItem(0).getCount() == 3,
                "Inspection must not consume food");
        helper.assertTrue(level.getGameTime() == gameTick && level.getDayTime() == dayTime,
                "Inspection must not advance or set world time");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void geometryEstimatesLoadedSurfacesWithoutMovingVillager(GameTestHelper helper) {
        floor(helper);
        Villager villager = villager(helper, new BlockPos(8, 1, 8));
        helper.setBlock(9, 1, 8, Blocks.OAK_FENCE);
        Path path = path(helper, villager, new BlockPos(6, 1, 8));
        int pathIndex = path.getNextNodeIndex();
        long gameTick = helper.getLevel().getGameTime();
        long dayTime = helper.getLevel().getDayTime();
        BlockPos origin = villager.blockPosition();
        var scan = new GeometryScan(helper.getLevel(), villager, 4, origin, 16);
        for (int batch = 0; batch < 100 && !scan.complete(); batch++) {
            scan.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        var result = scan.snapshot();
        BlockPos open = helper.absolutePos(new BlockPos(8, 1, 9));
        BlockPos fence = helper.absolutePos(new BlockPos(9, 1, 8));
        helper.assertTrue(scan.complete(), "Bounded fixture scan should finish");
        helper.assertTrue(result.tiles().stream().anyMatch(tile -> tile.status() == 0
                && tile.x() == open.getX() && tile.y() == open.getY() && tile.z() == open.getZ()),
                "Adjacent clear supported surface must be estimated connected");
        helper.assertTrue(result.tiles().stream().anyMatch(tile -> tile.status() == 1
                && tile.x() == fence.getX() && tile.y() == fence.getY() && tile.z() == fence.getZ()),
                "Fence collision must remain a blocked frontier");
        helper.assertTrue(result.origin().x() == origin.getX() && result.origin().z() == origin.getZ(),
                "Cached result must preserve its scan origin");
        helper.assertTrue(result.tiles().size() <= InspectionLimits.MAX_TILES,
                "Scan output must respect the protocol tile cap");
        helper.assertTrue(result.note().contains("ESTIMATED"), "Geometry must be labeled an estimate");
        helper.assertTrue(villager.getNavigation().getPath() == path
                && path.getNextNodeIndex() == pathIndex, "Scan must not change current navigation");
        helper.assertTrue(helper.getLevel().getGameTime() == gameTick
                && helper.getLevel().getDayTime() == dayTime, "Scan must not alter world time");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void selectionAndAreaRequestsStayWithinServerBounds(GameTestHelper helper) {
        floor(helper);
        Villager villager = villager(helper, new BlockPos(11, 1, 8));
        ServerPlayer viewer = viewer(helper, helper.absolutePos(new BlockPos(1, 1, 8)));
        helper.assertTrue(VillagerInspector.selected(viewer, villager.getUUID(), 8) == null,
                "Out-of-radius UUID requests must not return the entity");
        helper.assertTrue(VillagerInspector.selected(viewer, villager.getUUID(), 16) == villager,
                "Loaded in-radius villager should be selectable");
        helper.assertTrue(VillagerInspector.selected(viewer, UUID.randomUUID(), 16) == null,
                "Unknown UUID must stay unavailable");
        var scan = new GeometryScan(helper.getLevel(), villager, Integer.MAX_VALUE,
                villager.blockPosition(), 64);
        for (int batch = 0; batch < 100 && !scan.complete(); batch++) {
            scan.advance(helper.getLevel(), Long.MAX_VALUE, 64);
        }
        var result = scan.snapshot();
        helper.assertTrue(result.radius() == InspectionLimits.MAX_SCAN_RADIUS,
                "Extreme requested scan radius must be capped before geometry arithmetic");
        helper.assertTrue(result.tiles().size() <= InspectionLimits.MAX_TILES,
                "Large requests must never exceed the tile cap");
        helper.succeed();
    }

    private static void floor(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                // Relative origin is the harness structure block, not our fixture floor.
                if (x != 0 || z != 0) helper.setBlock(x, 0, z, Blocks.STONE);
            }
        }
    }

    private static Villager villager(GameTestHelper helper, BlockPos relative) {
        Villager villager = helper.spawn(EntityType.VILLAGER, relative);
        villager.setNoAi(true);
        villager.setOnGround(true);
        return villager;
    }

    private static Path path(GameTestHelper helper, Villager villager, BlockPos relativeGoal) {
        Path path = villager.getNavigation().createPath(helper.absolutePos(relativeGoal), 0);
        helper.assertTrue(path != null && !path.isDone(), "Fixture navigation must find a live path");
        helper.assertTrue(villager.getNavigation().moveTo(path, 0.5), "Fixture path must become current navigation");
        return villager.getNavigation().getPath();
    }

    private static ServerPlayer viewer(GameTestHelper helper, BlockPos position) {
        // No connection or PlayerList entry is needed for read-only collector queries.
        ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(),
                new GameProfile(UUID.randomUUID(), "observatory-test"), ClientInformation.createDefault());
        player.moveTo(position.getX() + 0.5, position.getY(), position.getZ() + 0.5, 0, 0);
        return player;
    }
}
