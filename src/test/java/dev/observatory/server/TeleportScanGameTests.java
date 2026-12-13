package dev.observatory.server;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.EndermanView;
import dev.observatory.model.TeleportData;
import dev.observatory.model.TeleportData.Status;
import dev.observatory.model.TeleportData.View;
import dev.observatory.teleport.LandingTally.Outcome;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The teleport check against the engine's own enderman teleport. In tests only, the engine teleport is
 * called by reflection and the enderman is put back after every draw; the production check never calls it.
 */
@GameTestHolder(Observatory.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TeleportScanGameTests {
    private static final int PARITY_DRAWS = 1500;
    private static final int SPREAD_DRAWS = 20_000;

    /**
     * Seeded draws at exact points across a sealed arena of awkward spots: a low ceiling, a cave ceiling,
     * water, waterlogged slabs, lava, a boat, partial shapes, cobweb, scaffolding and powder snow. Every draw's
     * outcome and landing height must match what the engine does.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void eachDrawMatchesTheEngineTeleport(GameTestHelper helper) throws ReflectiveOperationException {
        arena(helper);
        EnderMan enderman = spawn(helper, new BlockPos(15, 1, 15));
        var level = helper.getLevel();
        var scan = TeleportScan.of(level, enderman, null);
        Method teleport = EnderMan.class.getDeclaredMethod("teleport", double.class, double.class, double.class);
        teleport.setAccessible(true);
        Vec3 home = enderman.position();
        var random = new Random(2024);
        var seen = new EnumMap<Outcome, Integer>(Outcome.class);
        var mismatches = new ArrayList<String>();
        for (int i = 0; i < PARITY_DRAWS; i++) {
            Vec3 at = helper.absoluteVec(new Vec3(random.nextDouble() * 16, random.nextDouble() * 8, random.nextDouble() * 16));
            var predicted = scan.predict(at.x, at.y, at.z);
            seen.merge(predicted.outcome(), 1, Integer::sum);
            boolean landed = (boolean) teleport.invoke(enderman, at.x, at.y, at.z);
            Vec3 now = enderman.position();
            boolean expected = predicted.outcome() == Outcome.LANDED;
            if (landed != expected) {
                mismatches.add(helper.relativeVec(at) + ": model " + predicted.outcome() + ", engine " + (landed ? "landed" : "failed"));
            } else if (landed && (Math.abs(now.y - predicted.feet()) > 1e-9 || Math.abs(now.x - at.x) > 1e-9
                    || Math.abs(now.z - at.z) > 1e-9)) {
                mismatches.add(helper.relativeVec(at) + ": model feet " + predicted.feet() + ", engine at " + helper.relativeVec(now));
            } else if (!landed && now.distanceToSqr(home) > 1e-12) {
                mismatches.add(helper.relativeVec(at) + ": a failed teleport left it at " + helper.relativeVec(now));
            }
            enderman.teleportTo(home.x, home.y, home.z);
        }
        helper.assertTrue(mismatches.isEmpty(), mismatches.size() + " of " + PARITY_DRAWS + " draws differ, first: "
                + mismatches.subList(0, Math.min(5, mismatches.size())));
        for (Outcome needed : new Outcome[] {Outcome.LANDED, Outcome.BLOCKED, Outcome.LIQUID, Outcome.WATER_FLOOR}) {
            helper.assertTrue(seen.getOrDefault(needed, 0) > 10, "The arena should exercise " + needed + ": " + seen);
        }
        helper.assertTrue(seen.getOrDefault(Outcome.UNKNOWN, 0) == 0, "Nothing in the arena is unknown: " + seen);
        helper.succeed();
    }

    /**
     * The whole random teleport, integrated across the column, against the engine's own draw formula replayed
     * with a seeded random. Draws near chunks that aren't loaded are skipped on both sides.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void landingOddsMatchTheEnginesSpread(GameTestHelper helper) throws ReflectiveOperationException {
        arena(helper);
        EnderMan enderman = spawn(helper, new BlockPos(7, 1, 7));
        var level = helper.getLevel();
        var scan = TeleportScan.of(level, enderman, null);
        scan.advance(Long.MAX_VALUE);
        View view = scan.snapshot();
        helper.assertTrue(view.status() == Status.READY && view.random() != null, "The check is ready: " + view.notes());
        TeleportData.Layer layer = view.random();
        double counted = layer.landed() + layer.noFloor() + layer.waterFloor() + layer.blocked() + layer.liquid() + layer.unknown();
        helper.assertTrue(Math.abs(counted - 1) < 1e-4, "Every draw has one outcome: " + counted);
        double modelLanded = layer.landed() / (1 - layer.unknown());

        Method teleport = EnderMan.class.getDeclaredMethod("teleport", double.class, double.class, double.class);
        teleport.setAccessible(true);
        Vec3 home = enderman.position();
        var random = new Random(77);
        int tried = 0, landed = 0;
        for (int i = 0; i < SPREAD_DRAWS; i++) {
            // EnderMan.teleport(): x and z +/- 32 evenly, y + nextInt(64) - 32.
            double x = home.x + (random.nextDouble() - 0.5) * 64.0;
            double y = home.y + (random.nextInt(64) - 32);
            double z = home.z + (random.nextDouble() - 0.5) * 64.0;
            if (!loadedAround(level, x, z)) continue;
            tried++;
            if ((boolean) teleport.invoke(enderman, x, y, z)) landed++;
            enderman.teleportTo(home.x, home.y, home.z);
        }
        helper.assertTrue(tried > SPREAD_DRAWS / 4, "Enough draws over loaded chunks: " + tried);
        double engine = (double) landed / tried;
        double sigma = Math.sqrt(Math.max(modelLanded * (1 - modelLanded), 1e-4) / tried);
        helper.assertTrue(Math.abs(engine - modelLanded) < 5 * sigma + 0.01,
                "Model lands " + modelLanded + " of loaded draws, the engine " + engine + " over " + tried);
        helper.succeed();
    }

    /** The check and the Inspector details change nothing about the enderman, the level or its loaded chunks. */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void checkingChangesNothing(GameTestHelper helper) {
        arena(helper);
        EnderMan enderman = spawn(helper, new BlockPos(7, 1, 12));
        enderman.setCarriedBlock(Blocks.GRASS_BLOCK.defaultBlockState());
        var level = helper.getLevel();
        // A viewer in this level but never added to it or the player list: a registered mock player would
        // linger and make other tests, such as the spawner's idle check, see a player in the level.
        var player = new net.minecraft.server.level.ServerPlayer(level.getServer(), level,
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "teleport-viewer"),
                net.minecraft.server.level.ClientInformation.createDefault());
        player.setPos(helper.absoluteVec(new Vec3(2.5, 1, 12.5)));
        enderman.getRandom().setSeed(42);
        level.random.setSeed(43);
        List<String> before = state(helper, enderman);

        var scan = TeleportScan.of(level, enderman, player);
        scan.advance(Long.MAX_VALUE);
        EndermanView details = EndermanInspector.view(enderman, player);
        enderman.setCarriedBlock(null);
        EndermanView empty = EndermanInspector.view(enderman, player);
        enderman.setCarriedBlock(Blocks.GRASS_BLOCK.defaultBlockState());

        List<String> after = state(helper, enderman);
        for (int i = 0; i < before.size(); i++) {
            helper.assertTrue(before.get(i).equals(after.get(i)), "Unchanged: " + before.get(i) + " became " + after.get(i));
        }
        helper.assertTrue(enderman.getRandom().nextLong() == RandomSource.create(42).nextLong(), "The enderman's random wasn't drawn from");
        helper.assertTrue(level.random.nextLong() == RandomSource.create(43).nextLong(), "The level's random wasn't drawn from");

        View view = scan.snapshot();
        helper.assertTrue(view.status() == Status.READY, "The check is ready: " + view.notes());
        helper.assertTrue(view.chase() != null && view.chase().hypothetical(), "With no target the chase is worked out toward the viewer");
        for (var layer : new TeleportData.Layer[] {view.random(), view.chase()}) {
            double sum = layer.landed() + layer.noFloor() + layer.waterFloor() + layer.blocked() + layer.liquid() + layer.unknown();
            helper.assertTrue(Math.abs(sum - 1) < 1e-4, layer.kind() + " outcomes add up to 1, not " + sum);
        }
        helper.assertTrue("minecraft:grass_block".equals(details.carried()), "It reports what it carries: " + details.carried());
        helper.assertTrue(empty.carried() == null && !empty.holdable().isEmpty() && empty.pickupChance() > 0,
                "Empty-handed on grass and dirt it has blocks to take: " + empty.holdable());
        helper.assertTrue(details.viewerDistance() > 4 && details.viewerDistance() < 6, "Viewer distance: " + details.viewerDistance());
        helper.succeed();
    }

    private static List<String> state(GameTestHelper helper, EnderMan enderman) {
        var level = helper.getLevel();
        var state = new ArrayList<String>();
        state.add("enderman data: " + enderman.saveWithoutId(new CompoundTag()));
        state.add("target: " + enderman.getTarget());
        state.add("carried: " + enderman.getCarriedBlock());
        state.add("navigation: " + enderman.getNavigation().getPath());
        state.add("time: " + level.getDayTime() + " " + level.getGameTime());
        state.add("loaded chunks: " + level.getChunkSource().getLoadedChunksCount());
        state.add("entities: " + level.getEntities((Entity) null, new AABB(helper.absolutePos(BlockPos.ZERO)).inflate(48), e -> true).size());
        return state;
    }

    private static boolean loadedAround(net.minecraft.server.level.ServerLevel level, double x, double z) {
        for (int dx = -3; dx <= 3; dx += 3) {
            for (int dz = -3; dz <= 3; dz += 3) {
                int cx = ((int) Math.floor(x) + dx) >> 4, cz = ((int) Math.floor(z) + dz) >> 4;
                if (level.getChunkSource().getChunkNow(cx, cz) == null) return false;
            }
        }
        return true;
    }

    private static EnderMan spawn(GameTestHelper helper, BlockPos at) {
        EnderMan enderman = helper.spawn(EntityType.ENDERMAN, at);
        enderman.setNoAi(true);
        enderman.setSilent(true);
        return enderman;
    }

    /** A stone floor with a spot of each kind that changes a teleport's answer. */
    private static void arena(GameTestHelper helper) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        // A low ceiling two blocks over the floor: draws under it come down with too little room.
        for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) helper.setBlock(x, 3, z, Blocks.STONE);
        // A cave ceiling: draws inside it pass the first search and fall through to the floor.
        for (int x = 4; x < 8; x++) for (int z = 0; z < 8; z++) helper.setBlock(x, 5, z, Blocks.STONE);
        // Water held in by stone; lava in its own basin.
        for (int x = 8; x < 11; x++) for (int z = 0; z < 4; z++) helper.setBlock(x, 1, z, Blocks.WATER);
        helper.setBlock(13, 1, 1, Blocks.LAVA);
        // Waterlogged slabs: the first block under the draw holds water, so it fails even over dry stone.
        var wetSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                .setValue(BlockStateProperties.WATERLOGGED, true);
        for (int z = 4; z < 7; z++) helper.setBlock(11, 1, z, wetSlab);
        // Partial shapes and blocks whose collision depends on who stands there.
        for (int x = 1; x < 4; x++) helper.setBlock(x, 1, 10, Blocks.OAK_FENCE);
        for (int x = 4; x < 7; x++) helper.setBlock(x, 1, 10, Blocks.STONE_SLAB);
        for (int x = 7; x < 10; x++) helper.setBlock(x, 1, 10, Blocks.GLASS_PANE);
        helper.setBlock(10, 1, 10, Blocks.WHITE_CARPET);
        helper.setBlock(12, 1, 12, Blocks.COBWEB);
        helper.setBlock(13, 2, 12, Blocks.COBWEB);
        helper.setBlock(2, 1, 14, Blocks.SCAFFOLDING);
        helper.setBlock(2, 2, 14, Blocks.SCAFFOLDING);
        helper.setBlock(5, 1, 14, Blocks.POWDER_SNOW);
        helper.setBlock(9, 1, 13, Blocks.GRASS_BLOCK);
        helper.setBlock(8, 1, 13, Blocks.DIRT);
        Boat boat = helper.spawn(EntityType.BOAT, new BlockPos(13, 1, 6));
        boat.setNoGravity(true);
    }
}
