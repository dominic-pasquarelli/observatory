package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.VillageClient.Layer;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import dev.observatory.model.WanderData;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test fixture for {@code scripts/village-smoke.sh}: a real client clicks a bell in Inspect mode,
 * reads the Village tab, sees the overlay, checks one selected villager, hides a layer, checks the
 * villager's wander odds and switches their heat layer, and clears the check, while this fixture
 * says where to click and checks what each input did.
 * Excluded from the distributable JAR.
 */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class VillageSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.villageSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(VillageSmoke.class);
    /** Ticks a view stays still so the script can take its screenshot. */
    private static final int SHOT_TICKS = 60;
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<Layout> layout;
    private static CompletableFuture<Fixture> fixture;
    private static Fixture placed;
    private static int firstRequest;
    private static int wait;

    private VillageSmoke() {}

    private record Layout(BlockPos origin, BlockPos bell, BlockPos openBed, BlockPos composter, BlockPos walledBed) {}
    private record Fixture(BlockPos bell, UUID farmer, UUID walledOut) {}

    private enum Stage {
        TITLE, WORLD, BLOCKS, FIXTURE, AIM, CLICKED, PANEL_SHOWN, OVERLAY, OVERLAY_SHOWN, REOPENED, VILLAGE_TAB, VILLAGER_CLICK,
        VILLAGER_READY, DAY_CLICK, DAY_HIDDEN, WANDER_CLICK, WANDER_READY, WANDER_HEAT_CLICK, WANDER_WORLD, WANDER_WORLD_SHOWN,
        WANDER_REOPEN, CLEAR_TAB, CLEAR_CLICK, CLEARED, DONE
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        Minecraft game = Minecraft.getInstance();
        if (game.getOverlay() != null) return;
        if (wait > 0) {
            wait--;
            return;
        }
        switch (stage) {
            case TITLE -> createWorld(game);
            case WORLD -> {
                if (game.screen != null || game.player == null || game.getSingleplayerServer() == null) return;
                MinecraftServer server = game.getSingleplayerServer();
                UUID player = game.player.getUUID();
                layout = server.submit(() -> placeBlocks(server, player));
                stage = Stage.BLOCKS;
            }
            case BLOCKS -> {
                if (!layout.isDone()) return;
                // A block placed inside a server task registers its POI in a task queued after it, so the
                // villagers claim their places in a later task.
                MinecraftServer server = game.getSingleplayerServer();
                UUID player = game.player.getUUID();
                Layout blocks = layout.join();
                fixture = server.submit(() -> addVillagers(server, player, blocks));
                stage = Stage.FIXTURE;
            }
            case FIXTURE -> {
                if (!fixture.isDone()) return;
                placed = fixture.join();
                stage = Stage.AIM;
            }
            case AIM -> {
                if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                        || !hit.getBlockPos().equals(placed.bell())) return;
                ClientState.setInspect(true);
                stage = Stage.CLICKED;
                mark("VILLAGE_BELL_AIMED");
            }
            case PANEL_SHOWN -> {
                stage = Stage.OVERLAY;
                mark("VILLAGE_PANEL_RENDERED");
            }
            case OVERLAY -> {
                if (game.screen != null) return;
                View view = VillageClient.view();
                require(view != null && VillageOverlay.drawable(view), "The finished check stays drawn after closing the panel");
                require(VillageOverlay.hasMap(view), "The overlay has a walk area map");
                wait = SHOT_TICKS;
                stage = Stage.OVERLAY_SHOWN;
            }
            case OVERLAY_SHOWN -> {
                // Select the farmer as an Inspect click would, for the single-villager check.
                ClientState.select(placed.farmer());
                stage = Stage.REOPENED;
                mark("VILLAGE_OVERLAY_RENDERED");
            }
            case WANDER_WORLD -> {
                if (game.screen != null) return;
                WanderData.View view = WanderClient.view();
                require(WanderOverlay.drawable(view) && WanderClient.layer() == WanderClient.Layer.AREA
                        && WanderOverlay.hasTiles(view), "The area pull's heat tiles are drawn after closing the panel");
                wait = SHOT_TICKS;
                stage = Stage.WANDER_WORLD_SHOWN;
            }
            case WANDER_WORLD_SHOWN -> {
                stage = Stage.WANDER_REOPEN;
                mark("VILLAGE_WANDER_OVERLAY");
            }
            case CLEARED -> {
                var snapshot = ClientState.snapshot();
                if (VillageClient.hasTarget() || snapshot.village() != null || !ClientState.isFresh()) return;
                stage = Stage.DONE;
                mark("VILLAGE_CLEARED");
                mark("VILLAGE_SMOKE_COMPLETE");
            }
            default -> {}
        }
    }

    @SubscribeEvent
    public static void screenRendered(ScreenEvent.Render.Post event) {
        if (!ENABLED || !(event.getScreen() instanceof ObservatoryScreen screen) || wait > 0) return;
        var tab = ObservatoryPanel.state().tab();
        if (stage == Stage.REOPENED && tab == ObservatoryPanel.Tab.INSPECTOR) {
            // A new selection opens the Inspector; the script switches tabs with the 9 key.
            stage = Stage.VILLAGE_TAB;
            mark("VILLAGE_INSPECTOR_SHOWN");
            return;
        }
        if (wanderStage(screen, tab)) return;
        if (tab != ObservatoryPanel.Tab.VILLAGE) return;
        View view = VillageClient.view();
        switch (stage) {
            case CLICKED -> {
                // The click opened the Village tab; wait for the server's finished check.
                if (view == null || view.status() != Status.READY) return;
                checkVillage(view);
                firstRequest = view.requestId();
                wait = SHOT_TICKS;
                stage = Stage.PANEL_SHOWN;
            }
            case VILLAGE_TAB -> {
                if (!placed.farmer().equals(VillageClient.selectedVillager())) return;
                if (ClientSmoke.locate(screen, "Selected villager", "VILLAGE_VILLAGER_BUTTON")) stage = Stage.VILLAGER_CLICK;
            }
            case VILLAGER_CLICK -> {
                if (VillageClient.scope() != Scope.VILLAGER || view == null || view.status() != Status.READY
                        || view.requestId() == firstRequest) return;
                require(view.scope() == Scope.VILLAGER && view.residents().size() == 1
                        && view.residents().getFirst().id().equals(placed.farmer())
                        && view.residents().getFirst().has(VillageData.RESIDENT_SELECTED),
                        "The villager check holds only the selected farmer: " + view.residents());
                require(view.routes().stream().anyMatch(route -> route.now() && route.to() == Purpose.WORK
                        && route.outcome().arrives()), "The farmer's route to its composter arrives");
                wait = SHOT_TICKS;
                stage = Stage.VILLAGER_READY;
                mark("VILLAGE_VILLAGER_READY routes=" + view.routes().size());
            }
            case VILLAGER_READY -> {
                if (ClientSmoke.locate(screen, "Day", "VILLAGE_DAY_TOGGLE")) stage = Stage.DAY_CLICK;
            }
            case DAY_CLICK -> {
                if (VillageClient.shown(Layer.DAY)) return;
                stage = Stage.DAY_HIDDEN;
                mark("VILLAGE_DAY_HIDDEN");
            }
            case DAY_HIDDEN -> {
                if (ClientSmoke.locate(screen, "Wander", "VILLAGE_WANDER_BUTTON")) stage = Stage.WANDER_CLICK;
            }
            case CLEAR_TAB -> {
                if (ClientSmoke.locate(screen, "Clear", "VILLAGE_CLEAR_BUTTON")) stage = Stage.CLEAR_CLICK;
            }
            case CLEAR_CLICK -> {
                if (VillageClient.hasTarget()) return;
                stage = Stage.CLEARED;
            }
            default -> {}
        }
    }

    /**
     * The wander steps: the Village tab's Wander button opens the Inspector with the farmer's
     * odds, the Overlays tab's heat switch moves to the area pull, then the panel reopens.
     * Returns true when this frame belonged to one of them.
     */
    private static boolean wanderStage(ObservatoryScreen screen, ObservatoryPanel.Tab tab) {
        switch (stage) {
            case WANDER_CLICK -> {
                WanderData.View wander = WanderClient.view();
                if (tab != ObservatoryPanel.Tab.INSPECTOR || wander == null || wander.status() != WanderData.Status.READY
                        || WanderClient.pending()) return true;
                checkWander(wander);
                wait = SHOT_TICKS;
                stage = Stage.WANDER_READY;
                return true;
            }
            case WANDER_READY -> {
                if (tab != ObservatoryPanel.Tab.OVERLAYS) return true;
                require(WanderClient.layer() == WanderClient.Layer.NEXT, "Wander heat starts on the next pick");
                if (ClientSmoke.locateNested(screen, "Wander heat: Next pick", "VILLAGE_WANDER_HEAT")) {
                    stage = Stage.WANDER_HEAT_CLICK;
                }
                return true;
            }
            case WANDER_HEAT_CLICK -> {
                if (WanderClient.layer() != WanderClient.Layer.AREA) return true;
                stage = Stage.WANDER_WORLD;
                mark("VILLAGE_WANDER_AREA");
                return true;
            }
            case WANDER_REOPEN -> {
                stage = Stage.CLEAR_TAB;
                mark("VILLAGE_WANDER_REOPENED");
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private static void checkWander(WanderData.View view) {
        require(placed.farmer().equals(view.mob()) && placed.farmer().equals(ClientState.selected())
                && WanderClient.forSelected(), "The wander check is for the selected farmer");
        require(view.area() != null && view.area().source() == WanderData.Source.VILLAGER_IDLE && view.starts() > 0
                && !view.cells().isEmpty(), "The farmer's area pull follows its free stroll: " + view.area() + " starts="
                + view.starts() + " notes=" + view.notes());
        double next = 0;
        for (WanderData.Cell cell : view.cells()) next += view.next(cell);
        if (view.next() != null) {
            require(view.cells().size() == view.allCells() && Math.abs(next + view.nextNone() - 1) < 0.02,
                    "Next-pick odds and no pick add up to one: " + (next + view.nextNone()));
        }
        String name = PanelText.typeName(view.type());
        mark("VILLAGE_WANDER_READY next=" + (view.next() == null ? "none" : view.next().source()) + " starts=" + view.starts()
                + " cells=" + view.cells().size() + " stays=" + WanderText.percent(view.nextNone()) + " title="
                + WanderText.title(view, false, name).replace(' ', '_'));
        for (WanderText.Line line : WanderText.details(view)) {
            if (!line.text().isEmpty()) LOGGER.info("Wander smoke line: {}", line.text());
        }
    }

    private static void checkVillage(View view) {
        var stats = view.stats();
        require(view.scope() == Scope.VILLAGE && view.residents().size() == 2, "Both villagers are in the check: "
                + view.residents());
        require(view.residents().stream().anyMatch(resident -> resident.id().equals(placed.farmer()) && resident.job() >= 0),
                "The farmer's composter is in the check: " + view.residents());
        require(view.pois().stream().anyMatch(poi -> poi.has(VillageData.POI_CLICKED) && poi.x() == placed.bell().getX()
                && poi.z() == placed.bell().getZ()), "The clicked bell is in the check");
        require(!view.cells().isEmpty() && view.walkCells() > 0, "The walk area is mapped");
        int walled = -1;
        for (int index = 0; index < view.residents().size(); index++) {
            if (view.residents().get(index).id().equals(placed.walledOut())) walled = index;
        }
        int walledIndex = walled;
        require(view.routes().stream().anyMatch(route -> route.resident() == walledIndex && route.now()
                && route.to() == Purpose.HOME && route.outcome() == Outcome.SHORT), "The walled-in bed's route falls short");
        require(view.findings().stream().anyMatch(finding -> finding.text().startsWith("1 villager can't walk to its bed")),
                "A finding names the villager that can't reach its bed: " + view.findings());
        require(VillageText.title(view, false, true, Scope.VILLAGE).startsWith("Bell at "),
                VillageText.title(view, false, true, Scope.VILLAGE));
        mark("VILLAGE_CHECK residents=" + view.residents().size() + " routes=" + view.routes().size() + " walk="
                + view.walkCells() + " reached=" + stats.reached() + " close=" + stats.close() + " short=" + stats.fellShort()
                + " markers=" + view.markers().size());
        for (VillageData.Finding finding : view.findings()) LOGGER.info("Village smoke finding: {}", finding.text());
    }

    private static void createWorld(Minecraft game) {
        if (!(game.screen instanceof TitleScreen title)) return;
        stage = Stage.WORLD;
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        var settings = new LevelSettings("Observatory village smoke", GameType.SURVIVAL, false, Difficulty.PEACEFUL, false,
                rules, WorldDataConfiguration.DEFAULT);
        game.createWorldOpenFlows().createFreshLevel("observatory-village-smoke", settings, new WorldOptions(0L, false, false),
                registry -> registry.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(), title);
    }

    /**
     * A floor bell in front of the player, an open bed and a composter for a farmer, and a bed
     * walled in two blocks high for a second villager; morning work time, held still.
     */
    private static Layout placeBlocks(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the village smoke");
        ServerLevel level = player.serverLevel();
        level.setDayTime(3000);
        var origin = player.blockPosition();
        BlockPos bell = origin.offset(0, 0, 4);
        level.setBlockAndUpdate(bell, Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.FLOOR));
        BlockPos openBed = origin.offset(-4, 0, 6);
        bed(level, openBed);
        BlockPos composter = origin.offset(4, 0, 7);
        level.setBlockAndUpdate(composter, Blocks.COMPOSTER.defaultBlockState());
        BlockPos walledBed = origin.offset(6, 0, 11);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 2; z++) {
                if (x == 0 && (z == 0 || z == 1)) continue;
                for (int y = 0; y <= 1; y++) level.setBlockAndUpdate(walledBed.offset(x, y, z), Blocks.STONE.defaultBlockState());
            }
        }
        bed(level, walledBed);
        return new Layout(origin, bell, openBed, composter, walledBed);
    }

    /** A farmer and a walled-out villager that claim their places; the player looks at the bell. */
    private static Fixture addVillagers(MinecraftServer server, UUID playerId, Layout layout) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the village smoke");
        ServerLevel level = player.serverLevel();
        BlockPos origin = layout.origin(), bell = layout.bell();
        Villager farmer = villager(level, origin.offset(-1, 0, 7), layout.openBed(), bell, layout.composter());
        Villager walledOut = villager(level, origin.offset(2, 0, 10), layout.walledBed(), bell, null);
        // Stand within Survival's reach of the bell and look at it.
        double standZ = origin.getZ() + 1.5;
        double dy = bell.getY() + 0.5 - (origin.getY() + player.getEyeHeight());
        double dz = bell.getZ() + 0.5 - standZ;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, dz));
        player.connection.teleport(origin.getX() + 0.5, origin.getY(), standZ, 0F, pitch);
        return new Fixture(bell, farmer.getUUID(), walledOut.getUUID());
    }

    /** A villager that remembers a bed, the bell and a workstation if given, each claimed as the game would. */
    private static Villager villager(ServerLevel level, BlockPos at, BlockPos bedFoot, BlockPos bell, BlockPos job) {
        Villager villager = EntityType.VILLAGER.spawn(level, at, MobSpawnType.COMMAND);
        if (villager == null) throw new IllegalStateException("No villager for the village smoke");
        if (job != null) {
            // The brain checks a workstation against the profession it was built with, so build it as a farmer's.
            villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.FARMER));
            villager.refreshBrain(level);
        }
        BlockPos head = bedFoot.south();
        if (level.getPoiManager().take(type -> type.is(PoiTypes.HOME), (type, pos) -> pos.equals(head), head, 1).isEmpty()) {
            throw new IllegalStateException("The bed couldn't be claimed");
        }
        villager.getBrain().setMemory(MemoryModuleType.HOME, GlobalPos.of(level.dimension(), head));
        if (level.getPoiManager().take(type -> type.is(PoiTypes.MEETING), (type, pos) -> pos.equals(bell), bell, 1).isEmpty()) {
            throw new IllegalStateException("The bell couldn't be claimed");
        }
        villager.getBrain().setMemory(MemoryModuleType.MEETING_POINT, GlobalPos.of(level.dimension(), bell));
        if (job != null) {
            if (level.getPoiManager().take(type -> type.is(PoiTypes.FARMER), (type, pos) -> pos.equals(job), job, 1).isEmpty()) {
                throw new IllegalStateException("The composter's workstation ticket couldn't be taken");
            }
            villager.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), job));
        }
        return villager;
    }

    private static void bed(ServerLevel level, BlockPos foot) {
        var state = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        level.setBlockAndUpdate(foot, state.setValue(BedBlock.PART, BedPart.FOOT));
        level.setBlockAndUpdate(foot.south(), state.setValue(BedBlock.PART, BedPart.HEAD));
    }

    private static void mark(String marker) {
        LOGGER.info("Observatory smoke {}", marker);
    }

    private static void require(boolean condition, String message) {
        if (condition) return;
        LOGGER.error("Observatory smoke VILLAGE_FAILED {}", message);
        throw new AssertionError(message);
    }
}
