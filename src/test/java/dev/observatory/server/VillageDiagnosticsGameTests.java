package dev.observatory.server;

import com.mojang.authlib.GameProfile;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.PoiView;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Optional;
import java.util.UUID;

@GameTestHolder("observatory_debug")
@PrefixGameTestTemplate(false)
public final class VillageDiagnosticsGameTests {
    @GameTest(template = "empty")
    public static void diagnosesBedsBellAndBreedingWithoutTakingTickets(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 1; x < 16; x++) {
            for (int z = 1; z < 16; z++) helper.setBlock(x, 0, z, Blocks.STONE);
        }
        BlockPos home = bed(helper, new BlockPos(8, 1, 5));
        BlockPos freeBed = bed(helper, new BlockPos(9, 1, 7));
        BlockPos outside = bed(helper, new BlockPos(14, 1, 5));
        BlockPos bellPosition = new BlockPos(7, 1, 8);
        helper.setBlock(bellPosition, Blocks.BELL);
        BlockPos bell = helper.absolutePos(bellPosition);
        var poiManager = level.getPoiManager();
        var types = level.registryAccess().registryOrThrow(Registries.POINT_OF_INTEREST_TYPE);
        var homeType = types.getHolderOrThrow(PoiTypes.HOME);
        var meetingType = types.getHolderOrThrow(PoiTypes.MEETING);
        // Register the world fixture synchronously. Actual block changes can queue POI updates.
        poiManager.add(home, homeType);
        poiManager.add(freeBed, homeType);
        poiManager.add(outside, homeType);
        poiManager.add(bell, meetingType);
        helper.assertTrue(poiManager.take(type -> type.is(PoiTypes.HOME),
                (type, position) -> position.equals(home), home, 0).isPresent(), "Fixture home must be claimed");

        var villager = helper.spawn(EntityType.VILLAGER, new BlockPos(6, 1, 5));
        villager.setNoAi(true);
        villager.getInventory().setItem(0, new ItemStack(Items.BREAD, 2));
        villager.foodLevel = 4;
        var homeMemory = GlobalPos.of(level.dimension(), home);
        villager.getBrain().setMemory(MemoryModuleType.HOME, homeMemory);
        villager.getBrain().setMemory(MemoryModuleType.MEETING_POINT, GlobalPos.of(level.dimension(), bell));
        villager.getBrain().setMemory(MemoryModuleType.HEARD_BELL_TIME, level.getGameTime() - 25);
        villager.getBrain().setMemory(MemoryModuleType.LAST_SLEPT, level.getGameTime() - 100);
        villager.getBrain().setMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY, true);

        var viewer = viewer(helper, new BlockPos(4, 1, 5));
        var snapshot = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null);
        var view = snapshot.mobs().getFirst();
        helper.assertTrue(view.canBreed() && view.inventoryFoodUnits() == 8,
                "The individual check must include stored food without inflating the carried count");
        helper.assertTrue(view.notes().stream().anyMatch(note -> note.contains("8 carried and 4 stored")
                        && note.contains("reachable free bed")), "Breeding note must report individual food and remaining world checks");
        helper.assertTrue(view.notes().stream().anyMatch(note -> note.contains("1 of 2 observed home beds")
                        && note.contains("Reachability is unchecked")), "Only the two in-range beds count, and only one is free");
        helper.assertTrue(view.notes().stream().anyMatch(note -> note.contains("home bed is present and empty")
                        && note.contains("ticket is reserved")), "A claimed bed can be physically empty");
        helper.assertTrue(view.notes().stream().anyMatch(note -> note.contains("32-block hearing radius")
                        && note.contains("32 free tickets") && note.contains("25 ticks ago")), "Bell hearing and POI reservations are distinct observations");
        helper.assertTrue(view.notes().stream().anyMatch(note -> note.contains("recently detected golem")),
                "A recent golem memory must explain the failed individual prerequisite");
        helper.assertTrue(snapshot.pois().stream().anyMatch(poi -> at(poi, freeBed) && poi.freeTickets() == 1),
                "A free observed bed can have a POI marker without any remembered assignment");
        helper.assertTrue(snapshot.pois().stream().noneMatch(poi -> at(poi, outside)), "The viewer's radius limits marker coordinates");
        helper.assertTrue(poiManager.getFreeTickets(home) == 0 && poiManager.getFreeTickets(freeBed) == 1
                        && poiManager.getFreeTickets(bell) == 32, "Inspection must preserve all fixture POI tickets");
        helper.assertTrue(villager.foodLevel == 4 && villager.getInventory().getItem(0).getCount() == 2
                        && villager.getBrain().getMemory(MemoryModuleType.HOME).orElseThrow().equals(homeMemory),
                "Inspection must preserve stored food, carried food and the remembered assignment");

        villager.setAge(310);
        var coolingDown = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null).mobs().getFirst();
        helper.assertTrue(!coolingDown.canBreed() && coolingDown.notes().stream().anyMatch(note -> note.contains("310 ticks remaining")),
                "A fed adult can still be blocked by its breeding cooldown");
        level.setBlock(home, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        var missing = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null).mobs().getFirst();
        helper.assertTrue(missing.notes().stream().anyMatch(note -> note.contains("No registered home bed block")),
                "The inspector must distinguish a stale remembered position from a real bed");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void observesOnlyResidentSelectedMeetingBell(GameTestHelper helper) {
        var level = helper.getLevel();
        var relativeBell = new BlockPos(10, 1, 5);
        helper.setBlock(relativeBell, Blocks.BELL);
        BlockPos bell = helper.absolutePos(relativeBell);
        var chunk = level.getChunkSource().getChunkNow(bell.getX() >> 4, bell.getZ() >> 4);
        var bellEntity = (BellBlockEntity) chunk.getBlockEntities().get(bell);
        helper.assertTrue(bellEntity != null && !bellEntity.shaking && bellEntity.ticks == 0,
                "The vanilla test bell must start at rest");

        var villager = helper.spawn(EntityType.VILLAGER, new BlockPos(6, 1, 5));
        villager.setNoAi(true);
        var brain = villager.getBrain();
        var assignment = GlobalPos.of(level.dimension(), bell);
        long heardAt = level.getGameTime() - 17;
        brain.setMemory(MemoryModuleType.MEETING_POINT, assignment);
        brain.setMemory(MemoryModuleType.HEARD_BELL_TIME, heardAt);
        var viewer = viewer(helper, new BlockPos(4, 1, 5));
        var id = villager.getUUID();

        var coverage = MobInspector.snapshot(viewer, 8, 1, id, null).mobs().getFirst().bell();
        helper.assertTrue(coverage != null && coverage.hearingRadius() == 32.0
                        && coverage.center().equals(new Point(bell.getX() + 0.5, bell.getY() + 0.5, bell.getZ() + 0.5)),
                "Coverage must use the exact bell block center and nominal hearing radius");
        helper.assertTrue(!bellEntity.shaking && bellEntity.ticks == 0
                        && brain.getMemory(MemoryModuleType.HEARD_BELL_TIME).orElseThrow() == heardAt,
                "Observing coverage must neither ring the bell nor change a villager's memory");

        helper.assertTrue(MobInspector.snapshot(viewer, 8, 1, null, null).mobs().getFirst().bell() == null,
                "Bell coverage must only be published for the selected villager");
        var outsideViewer = viewer(helper, new BlockPos(1, 1, 5));
        helper.assertTrue(MobInspector.snapshot(outsideViewer, 8, 1, id, null).mobs().getFirst().bell() == null,
                "The assigned bell must be within the viewer radius even when the villager is nearby");

        var otherDimension = level.dimension().equals(Level.OVERWORLD) ? Level.NETHER : Level.OVERWORLD;
        brain.setMemory(MemoryModuleType.MEETING_POINT, GlobalPos.of(otherDimension, bell));
        helper.assertTrue(MobInspector.snapshot(viewer, 8, 1, id, null).mobs().getFirst().bell() == null,
                "A cross-dimension assignment must not resolve to a local bell at matching coordinates");
        brain.setMemory(MemoryModuleType.MEETING_POINT, assignment);

        chunk.removeBlockEntity(bell);
        var pending = new CompoundTag();
        pending.putString("id", "DUMMY");
        pending.putInt("x", bell.getX());
        pending.putInt("y", bell.getY());
        pending.putInt("z", bell.getZ());
        chunk.setBlockEntityNbt(pending);
        helper.assertTrue(MobInspector.snapshot(viewer, 8, 1, id, null).mobs().getFirst().bell() == null
                        && chunk.getBlockEntities().get(bell) == null && chunk.getBlockEntityNbt(bell) == pending,
                "A pending bell entity must not be promoted to supply coverage");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void copiesOnlyStoredTradesAtBasePrice(GameTestHelper helper) {
        var level = helper.getLevel();
        var villager = helper.spawn(EntityType.VILLAGER, new BlockPos(6, 1, 5));
        villager.setNoAi(true);
        villager.setVillagerData(villager.getVillagerData().setLevel(2));
        villager.setVillagerXp(37);
        villager.setOffers(null);
        var viewer = viewer(helper, new BlockPos(4, 1, 5));

        var missing = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null).mobs().getFirst().trades();
        helper.assertTrue(!missing.generated() && missing.offers().isEmpty() && villager.offers == null,
                "Reading the inspector must never generate a villager's offers");

        var offers = new MerchantOffers();
        villager.setOffers(offers);
        var empty = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null).mobs().getFirst().trades();
        helper.assertTrue(empty.generated() && empty.offers().isEmpty(), "An observed empty list is distinct from ungenerated offers");

        var enchantment = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.UNBREAKING);
        var book = EnchantedBookItem.createForEnchantment(new EnchantmentInstance(enchantment, 3));
        var sale = new MerchantOffer(new ItemCost(Items.EMERALD, 7), Optional.of(new ItemCost(Items.BOOK)), book,
                4, 4, 3, 0.2F);
        sale.setSpecialPriceDiff(-2);
        offers.add(sale);
        while (offers.size() <= InspectionLimits.MAX_TRADE_OFFERS) {
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD), new ItemStack(Items.APPLE, 2), 5, 1, 0.2F));
        }
        var listing = MobInspector.snapshot(viewer, 8, 1, villager.getUUID(), null).mobs().getFirst().trades();
        var first = listing.offers().getFirst();
        helper.assertTrue(listing.generated() && listing.truncated() && listing.offers().size() == InspectionLimits.MAX_TRADE_OFFERS,
                "Existing offers must be copied within the protocol bound");
        helper.assertTrue(listing.level() == 2 && listing.experience() == 37, "Merchant progression must be copied");
        helper.assertTrue(first.first().item().equals("minecraft:emerald") && first.first().count() == 7
                        && first.second().item().equals("minecraft:book") && first.second().count() == 1,
                "The observer sees original two-part costs even when an existing buyer adjustment is present");
        String detail = first.result().detail().toLowerCase(java.util.Locale.ROOT);
        helper.assertTrue(first.result().item().equals("minecraft:enchanted_book") && detail.contains("unbreaking"),
                "The book result must identify its stored enchantment");
        helper.assertTrue(first.uses() == 4 && first.maxUses() == 4, "Published stock must reflect exhaustion");
        helper.assertTrue(listing.offers().get(1).second() == null && listing.offers().get(1).result().count() == 2,
                "Single-input offers preserve the missing second payment and result amount");
        helper.assertTrue(villager.offers == offers && offers.getFirst() == sale && sale.getUses() == 4
                        && sale.getSpecialPriceDiff() == -2 && villager.getVillagerXp() == 37 && villager.getTradingPlayer() == null,
                "Inspection must leave the offers, discounts, XP and trading state untouched");
        var unselected = MobInspector.snapshot(viewer, 8, 1, null, null).mobs().getFirst();
        helper.assertTrue(unselected.trades() == null, "Only the selected villager needs a trade listing");
        helper.succeed();
    }

    private static ServerPlayer viewer(GameTestHelper helper, BlockPos relative) {
        var level = helper.getLevel();
        var viewer = new ServerPlayer(level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "observatory-village"), ClientInformation.createDefault());
        BlockPos pos = helper.absolutePos(relative);
        viewer.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        return viewer;
    }

    private static BlockPos bed(GameTestHelper helper, BlockPos relativeHead) {
        var level = helper.getLevel();
        var head = helper.absolutePos(relativeHead);
        var foot = helper.absolutePos(relativeHead.west());
        Direction facing = Direction.fromDelta(head.getX() - foot.getX(), 0, head.getZ() - foot.getZ());
        var state = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, facing);
        level.setBlock(foot, state.setValue(BedBlock.PART, BedPart.FOOT), Block.UPDATE_CLIENTS);
        level.setBlock(head, state.setValue(BedBlock.PART, BedPart.HEAD), Block.UPDATE_CLIENTS);
        return head;
    }

    private static boolean at(PoiView poi, BlockPos pos) {
        return poi.x() == pos.getX() && poi.y() == pos.getY() && poi.z() == pos.getZ();
    }
}
