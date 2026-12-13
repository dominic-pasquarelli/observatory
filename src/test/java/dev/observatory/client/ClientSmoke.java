package dev.observatory.client;

import dev.observatory.api.Observation;
import dev.observatory.api.ClientDisplay;
import dev.observatory.api.ClientRoute;
import dev.observatory.api.ObservatoryClient;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.network.ObservatoryNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.narration.NarrationThunk;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutPiece;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Test fixture for the X11 smoke script; excluded from the distributable JAR. */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class ClientSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.clientSmoke");
    private static final String FIRST_HORSE = "Juniper";
    private static final String SECOND_HORSE = "Bramble";
    private static final String PEN_COW = "Clover";
    private static final String WARDEN = "Smoke Warden";
    private static final String WARDEN_TARGET = "Smoke Target";
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientSmoke.class);
    private static float penYaw, penPitch;
    private static float spawnerYaw, spawnerPitch;
    private static volatile BlockPos spawnerFixture;
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<Boolean> worldFixture;
    private static CompletableFuture<BlockPos> penFixture;
    private static CompletableFuture<CombatFixture> combatFixture;
    private static CompletableFuture<ObservatoryPanel.ExportResult> sdkExport;
    private static ClientDisplay sdkPreviousDisplay;
    private static int sdkSampleY;
    private static UUID pinTarget;

    private ClientSmoke() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        Minecraft game = Minecraft.getInstance();
        if (game.getOverlay() != null) return;
        if (stage == Stage.TITLE && game.screen instanceof TitleScreen title) {
            stage = Stage.SURVIVAL;
            GameRules rules = new GameRules();
            rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
            rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
            var settings = new LevelSettings("Observatory smoke", GameType.SURVIVAL, false,
                    Difficulty.NORMAL, false, rules, WorldDataConfiguration.DEFAULT);
            game.createWorldOpenFlows().createFreshLevel("observatory-smoke", settings,
                    new WorldOptions(0L, false, false), registry -> registry.registryOrThrow(Registries.WORLD_PRESET)
                            .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), title);
        } else if (stage == Stage.SURVIVAL && game.screen == null && game.player != null
                && game.getSingleplayerServer() != null && game.gameMode != null
                && game.gameMode.getPlayerMode() == GameType.SURVIVAL) {
            stage = Stage.FIXTURE;
            MinecraftServer server = game.getSingleplayerServer();
            UUID playerId = game.player.getUUID();
            worldFixture = server.submit(() -> installWorldFixture(server, playerId));
        } else if (stage == Stage.FIXTURE && worldFixture.isDone()) {
            if (!worldFixture.join()) throw new IllegalStateException("Could not install Observatory smoke fixture in loaded chunks");
            stage = Stage.INSPECTOR;
            LOGGER.info("Observatory smoke SURVIVAL_READY");
        } else if (stage == Stage.ENCLOSURE_OPEN && game.screen == null && ClientState.inspect
                && game.getSingleplayerServer() != null && game.player != null) {
            stage = Stage.ENCLOSURE_FIXTURE;
            MinecraftServer server = game.getSingleplayerServer();
            UUID playerId = game.player.getUUID();
            penFixture = server.submit(() -> installPenFixture(server, playerId));
        } else if (stage == Stage.ENCLOSURE_FIXTURE && penFixture.isDone()) {
            BlockPos fence = penFixture.join();
            if (game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                    && hit.getBlockPos().equals(fence) && game.level != null
                    && game.level.getBlockState(fence).is(Blocks.OAK_FENCE)) {
                stage = Stage.ENCLOSURE_PAIR;
                LOGGER.info("Observatory smoke ENCLOSURE_FENCE_AIMED");
            }
        } else if (stage == Stage.TARGETS_START && game.screen == null) {
            stage = Stage.TARGETS_FIXTURE;
            var server = game.getSingleplayerServer();
            UUID playerId = game.player.getUUID();
            combatFixture = server.submit(() -> installCombatFixture(server, playerId));
        } else if (stage == Stage.WARDEN_PICK && ClientState.inspect && game.hitResult instanceof EntityHitResult hit
                && hit.getEntity().getUUID().equals(combatFixture.join().warden())) {
            stage = Stage.WARDEN_INSPECT;
            LOGGER.info("Observatory smoke WARDEN_AIMED");
        } else if (stage == Stage.KEYBOARD_CLOSE && game.screen == null) {
            // The script pressed the Open Observatory key again; it closes the panel.
            stage = Stage.SDK_CLIENT_ENABLE;
            LOGGER.info("Observatory smoke KEYBOARD_CLOSED");
        } else if (stage == Stage.SDK_CLIENT_START && game.screen == null) {
            startSdkControl(game);
        } else if (stage == Stage.SDK_CLIENT_SCAN && sdkScanFinished()) {
            require(ObservatoryPanel.open(ObservatoryPanel.Tab.WORLD), "SDK could not open the World panel");
            stage = Stage.SDK_CLIENT_PANEL;
        } else if (stage == Stage.SDK_CLIENT_CLOSING && game.screen == null) {
            stage = Stage.SDK_EXAMPLE_PANEL;
            LOGGER.info("Observatory smoke SDK_CLIENT_CLOSED");
        } else if (stage == Stage.CLIENT_VIEW_READY && clientViewReady()) {
            require(!ObservatoryClient.scanWorld(WorldLayer.BLOCK_LIGHT, 0)
                            && !ObservatoryPanel.scanWorldDraft() && !ObservatoryClient.scanTerrain(false),
                    "Client view must refuse server scan actions through the SDK");
            stage = Stage.CLIENT_VIEW_PANEL;
            LOGGER.info("Observatory smoke CLIENT_VIEW_READY");
        }
    }

    @SubscribeEvent
    public static void simulateMissingCompanion(InputEvent.Key event) {
        if (!ENABLED || event.getAction() != GLFW.GLFW_PRESS) return;
        if (stage == Stage.SDK_CLIENT_ENABLE && event.getKey() == GLFW.GLFW_KEY_F7) {
            stage = Stage.SDK_CLIENT_START;
            return;
        }
        if (stage == Stage.SDK_CLIENT_VISIBLE && event.getKey() == GLFW.GLFW_KEY_F6) {
            ObservatoryClient.setDisplay(sdkPreviousDisplay);
            ObservatoryClient.setPinned(combatFixture.join().warden(), false);
            ObservatoryClient.clearRoute();
            ObservatoryPanel.setNearbyFilter(ObservatoryPanel.NearbyCategory.ALL, "");
            ObservatoryPanel.setWorldDraft(WorldLayer.BLOCK_LIGHT, 2);
            require(ObservatoryPanel.close(), "SDK could not close the World panel");
            stage = Stage.SDK_CLIENT_CLOSING;
            return;
        }
        if (stage != Stage.CLIENT_VIEW_ENABLE || event.getKey() != GLFW.GLFW_KEY_F8) return;
        // Keep the same disposable world and tracked mobs while removing access to its mod channel.
        ObservatoryNetwork.configureClientTransport(() -> false, ignored -> {
            throw new AssertionError("Client view attempted to send an Observatory query");
        });
        if (ObservatoryClient.latest().isPresent()) {
            throw new AssertionError("Client API retained authoritative data after losing the companion");
        }
        stage = Stage.CLIENT_VIEW_READY;
    }

    @SubscribeEvent
    public static void screenRendered(ScreenEvent.Render.Post event) {
        if (!ENABLED || !(event.getScreen() instanceof ObservatoryScreen) || !ClientState.isFresh()) return;
        switch (stage) {
            case INSPECTOR -> {
                if (locate(event.getScreen(), "World", "INSPECTOR_RENDERED")) stage = Stage.WORLD_TAB;
            }
            case WORLD_TAB -> {
                if (locate(event.getScreen(), "Scan area", "WORLD_TAB_RENDERED")) stage = Stage.SCAN;
            }
            case SCAN -> {
                if (scanComplete()) {
                    stage = Stage.OVERLAY;
                    LOGGER.info("Observatory smoke SCAN_RENDERED");
                }
            }
            case STRUCTURE_OPEN -> {
                if (locate(event.getScreen(), "Hostile spawn", "STRUCTURE_LAYER_SELECTOR")) stage = Stage.STRUCTURE_CHOICE;
                else if (locate(event.getScreen(), "World", "STRUCTURE_WORLD_TAB")) stage = Stage.STRUCTURE_LAYER;
            }
            case STRUCTURE_LAYER -> {
                if (locate(event.getScreen(), "Hostile spawn", "STRUCTURE_LAYER_SELECTOR")) stage = Stage.STRUCTURE_CHOICE;
            }
            case STRUCTURE_CHOICE -> {
                if (locate(event.getScreen(), "Structure borders", "STRUCTURE_LAYER_CHOICE")) stage = Stage.STRUCTURE_TAB;
            }
            case STRUCTURE_TAB -> {
                if (hasWidget(event.getScreen(), "Structure borders") && locate(event.getScreen(), "Scan area", "STRUCTURE_SCAN_BUTTON")) {
                    stage = Stage.STRUCTURE_SCAN;
                }
            }
            case STRUCTURE_SCAN -> {
                if (structureScanComplete()) {
                    stage = Stage.STRUCTURE_OVERLAY;
                    LOGGER.info("Observatory smoke STRUCTURE_SCAN_RENDERED");
                }
            }
            case SPAWNER_OPEN -> {
                if (locate(event.getScreen(), "Structure borders", "SPAWNER_LAYER_SELECTOR")) stage = Stage.SPAWNER_CHOICE;
                else if (locate(event.getScreen(), "World", "SPAWNER_WORLD_TAB")) stage = Stage.SPAWNER_LAYER;
            }
            case SPAWNER_LAYER -> {
                if (locate(event.getScreen(), "Structure borders", "SPAWNER_LAYER_SELECTOR")) stage = Stage.SPAWNER_CHOICE;
            }
            case SPAWNER_CHOICE -> {
                if (locate(event.getScreen(), "Mob spawner", "SPAWNER_LAYER_CHOICE")) stage = Stage.SPAWNER_TAB;
            }
            case SPAWNER_TAB -> {
                if (hasWidget(event.getScreen(), "Mob spawner") && locate(event.getScreen(), "Scan area", "SPAWNER_SCAN_BUTTON")) {
                    stage = Stage.SPAWNER_SCAN;
                }
            }
            case SPAWNER_SCAN -> {
                if (spawnerScanComplete()) {
                    stage = Stage.SPAWNER_OVERLAY;
                    LOGGER.info("Observatory smoke SPAWNER_SCAN_RENDERED");
                }
            }
            case SPAWNER_PICK -> {
                if (spawnerPicked()) {
                    stage = Stage.SPAWNER_PICK_OVERLAY;
                    var check = ClientState.snapshot().world().spawner().check();
                    LOGGER.info("Observatory smoke SPAWNER_PICK_RENDERED fit {} pass {} cells {}",
                            check.fitOdds(), check.passOdds(), check.cells().size());
                }
            }
            case ENCLOSURE_PAIR -> {
                if (enclosureReady() && locate(event.getScreen(), "Highlight pair", "ENCLOSURE_PAIR_READY")) {
                    stage = Stage.ENCLOSURE_HIGHLIGHT;
                }
            }
            case ENCLOSURE_HIGHLIGHT -> {
                if (pairHighlighted()) {
                    stage = Stage.ENCLOSURE_OVERLAY;
                    LOGGER.info("Observatory smoke ENCLOSURE_PAIR_HIGHLIGHTED");
                }
            }
            case ENCLOSURE_LOCATE_ROW -> {
                if (locateCowRow(event.getScreen())) stage = Stage.ENCLOSURE_LOCATE_BUTTON;
            }
            case ENCLOSURE_LOCATE_BUTTON -> {
                var player = Minecraft.getInstance().player;
                if (player != null && locate(event.getScreen(), "Locate", "ENCLOSURE_LOCATE_BUTTON")) {
                    penYaw = player.getYRot();
                    penPitch = player.getXRot();
                    stage = Stage.ENCLOSURE_LOCATE_OVERLAY;
                }
            }
            case ENCLOSURE_HIDE_BUTTON -> {
                if (locate(event.getScreen(), "Hide marker", "ENCLOSURE_HIDE_BUTTON")) stage = Stage.ENCLOSURE_HIDE_COMPLETE;
            }
            case ENCLOSURE_HIDE_COMPLETE -> {
                if (ClientState.locatedEnclosureAnimal() == null && pairHighlighted()) {
                    stage = Stage.TARGETS_START;
                    LOGGER.info("Observatory smoke ENCLOSURE_LOCATE_HIDDEN");
                }
            }
            case WARDEN_INSPECT -> {
                if (ClientState.selectedView() != null && WARDEN.equals(ClientState.selectedView().name())
                        && inspectorNarrationMatches(event.getScreen(), combatFixture.join())) {
                    var observation = ObservatoryClient.latest().orElseThrow();
                    if (observation.source() != Observation.Source.AUTHORITATIVE
                            || !combatFixture.join().warden().equals(observation.selectedMob())
                            || observation.snapshot() != ClientState.snapshot()) {
                        throw new AssertionError("Client API should return the same authoritative Warden observation");
                    }
                    stage = Stage.KEYBOARD_TAB;
                    LOGGER.info("Observatory smoke WARDEN_INSPECTOR_RENDERED");
                }
            }
            case KEYBOARD_TAB -> {
                // The script pressed 3, the third tab in the navigation column: a digit opens a tab when no text box has focus.
                if (ObservatoryPanel.state().tab() == ObservatoryPanel.Tab.ROUTES && hasWidget(event.getScreen(), "Record")) {
                    stage = Stage.KEYBOARD_CLOSE;
                    LOGGER.info("Observatory smoke KEYBOARD_TAB_SWITCHED");
                }
            }
            case SDK_CLIENT_PANEL -> {
                if (ObservatoryPanel.state().tab() == ObservatoryPanel.Tab.WORLD
                        && hasWidget(event.getScreen(), "Block light")) {
                    require(ObservatoryPanel.state().worldOffset() == 2
                                    && ObservatoryClient.display().opacity() == 0.45F,
                            "The open panel should retain the SDK's layer and display choices");
                    ObservatoryPanel.setWorldDraft(WorldLayer.SKY_LIGHT, -2);
                    stage = Stage.SDK_CLIENT_LIVE_CHANGE;
                    LOGGER.info("Observatory smoke SDK_CLIENT_WORLD_RENDERED");
                }
            }
            case SDK_CLIENT_LIVE_CHANGE -> {
                if (hasWidget(event.getScreen(), "Skylight")) {
                    require(ObservatoryPanel.state().worldOffset() == -2
                                    && ObservatoryClient.latest().orElseThrow().snapshot().world().layer() == WorldLayer.BLOCK_LIGHT,
                            "The open panel should show the new draft while retaining the completed scan");
                    stage = Stage.SDK_CLIENT_VISIBLE;
                    LOGGER.info("Observatory smoke SDK_CLIENT_DRAFT_RENDERED");
                }
            }
            case SDK_EXAMPLE_PANEL -> {
                if (ObservatoryPanel.state().tab() == ObservatoryPanel.Tab.WORLD
                        && hasWidget(event.getScreen(), "Block light")) {
                    stage = Stage.CLIENT_VIEW_ENABLE;
                    LOGGER.info("Observatory smoke SDK_EXAMPLE_PANEL_VISIBLE");
                }
            }
            case CLIENT_VIEW_PANEL -> {
                if (clientViewReady() && hasInactiveWidget(event.getScreen(), "Nearby")) {
                    stage = Stage.CLIENT_VIEW_PIN;
                    LOGGER.info("Observatory smoke CLIENT_VIEW_RENDERED");
                } else if (clientViewReady()) {
                    locate(event.getScreen(), "Nearby", "CLIENT_VIEW_NEARBY_TAB");
                }
            }
            case CLIENT_VIEW_PIN -> {
                // Pin the first Nearby row from its chip; the row must not be inspected.
                if (pinTarget == null) {
                    pinTarget = (UUID) ClientPanel.nearbyOrder().getFirst();
                    require(!ClientState.isPinned(pinTarget), "The first Nearby row should start unpinned");
                    markPinChip(event.getScreen());
                } else if (ClientState.isPinned(pinTarget)) {
                    require(ObservatoryPanel.state().tab() == ObservatoryPanel.Tab.NEARBY,
                            "Pinning from a row must not open the Inspector");
                    stage = Stage.CLIENT_VIEW_WORLD_OPEN;
                    LOGGER.info("Observatory smoke CLIENT_VIEW_PINNED");
                }
            }
            case CLIENT_VIEW_WORLD_OPEN -> {
                if (locate(event.getScreen(), "World", "CLIENT_VIEW_WORLD_TAB")) stage = Stage.CLIENT_VIEW_WORLD;
            }
            case CLIENT_VIEW_WORLD -> {
                if (clientViewReady() && hasInactiveWidget(event.getScreen(), "Scan area")) {
                    stage = Stage.COMPLETE;
                    LOGGER.info("Observatory smoke CLIENT_VIEW_WORLD_LOCKED");
                }
            }
            default -> { }
        }
    }

    private static void startSdkControl(Minecraft game) {
        UUID warden = combatFixture.join().warden();
        ObservatoryPanel.setNearbyFilter(ObservatoryPanel.NearbyCategory.HOSTILE, WARDEN);
        var nearby = ObservatoryPanel.nearbyMobs();
        require(nearby.size() == 1 && nearby.getFirst().id().equals(warden)
                        && ObservatoryPanel.highlightNearby(warden) && ObservatoryPanel.inspectHighlightedMob(),
                "SDK could not filter and inspect the Warden");
        require(ObservatoryClient.setPinned(warden, true) && ObservatoryClient.session().pinnedMobs().contains(warden),
                "SDK could not pin the Warden");
        require(ObservatoryClient.recordRoute(), "SDK could not start a Warden route");
        ObservatoryClient.setRoutePlayback(0);
        ObservatoryClient.stopRoute();
        ClientRoute route = ObservatoryClient.route();
        require(warden.equals(route.target()) && route.status() == ClientRoute.Status.STOPPED
                        && !route.samples().isEmpty() && route.playbackIndex() == 0 && route.heatmap().sampleCount() == 1,
                "SDK route capture, playback and heatmap should share the client's data");

        sdkPreviousDisplay = ObservatoryClient.display();
        ObservatoryClient.setOpacity(0.45F);
        long dayTime = game.level.getDayTime();
        ObservatoryPanel.setSchedulePreviewTick(13000);
        require(ObservatoryPanel.state().schedulePreviewTick() == 13000 && game.level.getDayTime() == dayTime,
                "SDK schedule preview must leave the world's clock alone");
        sdkExport = ObservatoryPanel.exportJson();
        sdkSampleY = game.player.blockPosition().getY() + 2;
        ObservatoryPanel.setWorldDraft(WorldLayer.BLOCK_LIGHT, 2);
        require(ObservatoryPanel.scanWorldDraft() && game.screen == null,
                "SDK could not request a World scan with the panel closed");
        stage = Stage.SDK_CLIENT_SCAN;
    }

    private static boolean sdkScanFinished() {
        var observation = ObservatoryClient.latest();
        if (observation.isEmpty() || !sdkExport.isDone()) return false;
        var world = observation.get().snapshot().world();
        if (world == null || world.layer() != WorldLayer.BLOCK_LIGHT || !world.complete()) return false;
        require(!world.tiles().isEmpty() && world.origin().y() == sdkSampleY,
                "SDK World scan should honor the drafted Y offset");
        var export = sdkExport.join();
        require(export.status() == ObservatoryPanel.ExportStatus.SAVED
                        && export.path().filter(java.nio.file.Files::isRegularFile).isPresent(),
                "SDK export should return the completed JSON file");
        return true;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SubscribeEvent
    public static void worldRendered(RenderGuiEvent.Post event) {
        if (!ENABLED || Minecraft.getInstance().screen != null) return;
        if (stage == Stage.OVERLAY && scanComplete()) {
            // Look slightly down so the crosshair meets the scanned floor beyond vanilla's 4.5-block reach.
            var player = Minecraft.getInstance().player;
            if (Math.abs(player.getXRot() - 8F) > 0.01F) {
                player.setXRot(8F);
                player.xRotO = 8F;
                return;
            }
            var tile = AimedTileReadout.tile();
            String readout = AimedTileReadout.text();
            if (tile == null || readout == null) return;
            double distance = Math.hypot(tile.x() + 0.5 - player.getX(), tile.z() + 0.5 - player.getZ());
            require(readout.startsWith("Hostile spawn: ") && distance > 6,
                    "Expected a distant hostile spawn readout, saw " + readout + " at " + distance);
            stage = Stage.STRUCTURE_OPEN;
            LOGGER.info("Observatory smoke AIMED_READOUT {} at {} blocks", readout, Math.round(distance));
            LOGGER.info("Observatory smoke OVERLAY_RENDERED");

        } else if (stage == Stage.STRUCTURE_OVERLAY && structureScanComplete()) {
            stage = Stage.SPAWNER_OPEN;
            LOGGER.info("Observatory smoke STRUCTURE_OVERLAY_RENDERED");
        } else if (stage == Stage.SPAWNER_OVERLAY && spawnerScanComplete()) {
            var player = Minecraft.getInstance().player;
            spawnerYaw = player.getYRot();
            spawnerPitch = player.getXRot();
            stage = Stage.SPAWNER_AIM;
            LOGGER.info("Observatory smoke SPAWNER_OVERLAY_RENDERED");
        } else if (stage == Stage.SPAWNER_AIM && ClientState.inspect && aimAtSpawner()) {
            stage = Stage.SPAWNER_PICK;
            LOGGER.info("Observatory smoke SPAWNER_AIMED");
        } else if (stage == Stage.SPAWNER_PICK_OVERLAY && spawnerPicked()) {
            String live = SpawnerClient.liveText();
            require(live != null && live.startsWith("Spawner ") && live.contains("running"),
                    "Expected a running live spawner line, saw " + live);
            LOGGER.info("Observatory smoke SPAWNER_LIVE {}", live);
            var player = Minecraft.getInstance().player;
            player.setYRot(spawnerYaw);
            player.yRotO = spawnerYaw;
            player.setXRot(spawnerPitch);
            player.xRotO = spawnerPitch;
            stage = Stage.ENCLOSURE_OPEN;
            LOGGER.info("Observatory smoke SPAWNER_PICK_OVERLAY_RENDERED");
        } else if (stage == Stage.ENCLOSURE_OVERLAY && ClientState.enclosureFocused() && pairHighlighted()) {
            stage = Stage.ENCLOSURE_LOCATE_ROW;
            LOGGER.info("Observatory smoke ENCLOSURE_OVERLAY_RENDERED");
        } else if (stage == Stage.ENCLOSURE_LOCATE_OVERLAY && !ClientState.inspect && pairHighlighted() && locatedCow()) {
            var player = Minecraft.getInstance().player;
            if (player == null || Math.abs(Mth.wrapDegrees(player.getYRot() - penYaw)) > 0.25F
                    || Math.abs(player.getXRot() - penPitch) > 0.25F) {
                throw new AssertionError("Locate moved the camera away from the enclosure");
            }
            stage = Stage.ENCLOSURE_HIDE_BUTTON;
            LOGGER.info("Observatory smoke ENCLOSURE_LOCATE_RENDERED");
        } else if (stage == Stage.TARGETS_FIXTURE && combatFixture.isDone() && targetsReady()) {
            var game = Minecraft.getInstance();
            if (!(game.hitResult instanceof EntityHitResult hit)
                    || !hit.getEntity().getUUID().equals(combatFixture.join().warden())) return;
            if (ClientState.selected() != null || !ClientState.showAll || !ClientState.intents || !ClientState.attackTargets) {
                throw new AssertionError("Target overlays must show in All nearby scope before selecting the Warden");
            }
            stage = Stage.WARDEN_PICK;
            LOGGER.info("Observatory smoke WARDEN_TARGETS_RENDERED");
        }
    }

    private static boolean scanComplete() {
        var overlay = ClientState.snapshot().world();
        return ClientState.isFresh() && overlay != null && overlay.layer() == WorldLayer.HOSTILE_SPAWN
                && overlay.complete() && !overlay.tiles().isEmpty();
    }

    private static boolean structureScanComplete() {
        var overlay = ClientState.snapshot().world();
        return ClientState.isFresh() && overlay != null && overlay.layer() == WorldLayer.STRUCTURES
                && overlay.complete() && overlay.structures().stream().anyMatch(box ->
                        !box.piece() && box.kind().equals(BuiltinStructures.SWAMP_HUT.location().toString()));
    }

    private static boolean spawnerScanComplete() {
        var overlay = ClientState.snapshot().world();
        var check = overlay == null || overlay.spawner() == null ? null : overlay.spawner().check();
        return ClientState.isFresh() && check != null && overlay.layer() == WorldLayer.SPAWNER
                && overlay.complete() && "minecraft:zombie".equals(overlay.spawner().entityId())
                && overlay.spawner().active() && overlay.attemptBounds() != null && !overlay.tiles().isEmpty()
                && check.cellsComplete() && check.fitOdds() >= 0 && check.countBox() != null;
    }

    /** The World tab shows a finished check of the spawner the Inspect click picked. */
    private static boolean spawnerPicked() {
        var overlay = ClientState.snapshot().world();
        var check = overlay == null || overlay.spawner() == null ? null : overlay.spawner().check();
        BlockPos fixture = spawnerFixture;
        return spawnerScanComplete() && check.clicked() && fixture != null && check.block().x() == fixture.getX()
                && check.block().y() == fixture.getY() && check.block().z() == fixture.getZ();
    }

    /** Turns the camera to the fixture spawner; true once the Inspect click ray meets it. */
    private static boolean aimAtSpawner() {
        var player = Minecraft.getInstance().player;
        BlockPos fixture = spawnerFixture;
        if (player == null || fixture == null) return false;
        Vec3 eye = player.getEyePosition(1.0F);
        double dx = fixture.getX() + 0.5 - eye.x, dy = fixture.getY() + 0.5 - eye.y, dz = fixture.getZ() + 0.5 - eye.z;
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90F;
        float pitch = (float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG);
        player.setYRot(yaw);
        player.yRotO = yaw;
        player.setXRot(pitch);
        player.xRotO = pitch;
        return player.pick(ClientState.radius, 1.0F, false) instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(fixture);
    }

    private static boolean enclosureReady() {
        var enclosure = ClientState.snapshot().enclosure();
        return ClientState.isFresh() && enclosure != null && enclosure.status() == EnclosureStatus.CLOSED
                && !enclosure.cells().isEmpty() && enclosure.totalAnimals() == 3
                && enclosure.animals().stream().anyMatch(member -> PEN_COW.equals(member.name()) && member.horse() == null)
                && enclosure.animals().stream().anyMatch(member -> FIRST_HORSE.equals(member.name()) && member.horse() != null)
                && enclosure.animals().stream().anyMatch(member -> SECOND_HORSE.equals(member.name()) && member.horse() != null);
    }

    private static boolean pairHighlighted() {
        return enclosureReady() && ClientState.snapshot().enclosure().animals().stream()
                .allMatch(member -> ClientState.isPairHighlighted(member.id()) == (member.horse() != null));
    }

    private static boolean locatedCow() {
        return ClientState.snapshot().enclosure().animals().stream().anyMatch(member ->
                PEN_COW.equals(member.name()) && member.id().equals(ClientState.locatedEnclosureAnimal()));
    }

    private static boolean clientViewReady() {
        var snapshot = ClientState.snapshot();
        var observation = ObservatoryClient.latest();
        return !ObservatoryNetwork.canQuery() && !ClientState.serverToolsAvailable() && ClientState.isFresh() && ClientState.clientOnly()
                && observation.filter(value -> value.source() == Observation.Source.CLIENT_TRACKED
                        && value.snapshot() == snapshot).isPresent()
                && "Client view".equals(ClientState.sessionLabel())
                && snapshot.world() == null && snapshot.scan() == null && snapshot.enclosure() == null
                && snapshot.mobs().stream().anyMatch(mob -> FIRST_HORSE.equals(mob.name()) && mob.horse() == null)
                && snapshot.mobs().stream().anyMatch(mob -> WARDEN.equals(mob.name()) && mob.warden() != null
                        && mob.targetBlock() == null && mob.attackTarget() == null
                        && mob.warden().suspect() == null && mob.warden().disturbance() == null);
    }

    private static boolean targetsReady() {
        CombatFixture fixture = combatFixture.join();
        return ClientState.isFresh() && ClientState.snapshot().mobs().stream().anyMatch(mob -> {
            if (!fixture.warden().equals(mob.id()) || mob.warden() == null || mob.attackTarget() == null
                    || mob.targetBlock() == null || mob.warden().disturbance() == null || mob.warden().suspect() == null) return false;
            var warden = mob.warden();
            return warden.anger() >= warden.angryThreshold() && "angry".equals(warden.state())
                    && WARDEN_TARGET.equals(warden.suspect().name()) && WARDEN_TARGET.equals(mob.attackTarget().name())
                    && fixture.walk().toShortString().equals(coords(mob.targetBlock()))
                    && fixture.disturbance().toShortString().equals(coords(warden.disturbance()));
        });
    }

    private static String coords(dev.observatory.model.InspectionData.BlockPoint position) {
        return position.x() + ", " + position.y() + ", " + position.z();
    }

    private static boolean inspectorNarrationMatches(Screen screen, CombatFixture fixture) {
        StringBuilder content = new StringBuilder();
        NarrationElementOutput capture = new NarrationElementOutput() {
            @Override public void add(NarratedElementType type, NarrationThunk<?> narration) {
                narration.getText(value -> content.append(value).append('\n'));
            }

            @Override public NarrationElementOutput nest() { return this; }
        };
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget widget && widget.visible) widget.updateNarration(capture);
        }
        String details = content.toString();
        return details.contains("Warden anger") && details.contains("Anger 100")
                && details.contains("Target block  " + fixture.walk().toShortString())
                && details.contains("Attack target  " + WARDEN_TARGET)
                && details.contains("Leading suspect  " + WARDEN_TARGET)
                && details.contains("Remembered disturbance  " + fixture.disturbance().toShortString());
    }

    private static boolean installWorldFixture(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) return false;
        var level = player.serverLevel();
        var chunkPos = player.chunkPosition();
        var chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
        if (chunk == null) return false;
        // Store valid start metadata in the disposable smoke world, without placing the hut.
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                .getHolderOrThrow(BuiltinStructures.SWAMP_HUT).value();
        var center = player.blockPosition().relative(player.getDirection(), 12);
        var piece = new SwampHutPiece(RandomSource.create(0L), center.getX(), center.getZ());
        var box = piece.getBoundingBox();
        var currentCenter = box.getCenter();
        piece.move(center.getX() - currentCenter.getX(), center.getY() - box.minY(), center.getZ() - currentCenter.getZ());
        chunk.setStartForStructure(structure, new StructureStart(structure, chunkPos, 0, new PiecesContainer(List.of(piece))));

        // Use a normal zombie spawner with a delay beyond the smoke run, without spawning test mobs.
        var facing = player.getDirection();
        var spawnerPos = player.blockPosition().relative(facing, 7).relative(facing.getClockWise(), 3);
        if (level.getChunkSource().getChunkNow(spawnerPos.getX() >> 4, spawnerPos.getZ() >> 4) == null) return false;
        level.setBlock(spawnerPos, Blocks.SPAWNER.defaultBlockState(), Block.UPDATE_ALL);
        if (!(level.getBlockEntity(spawnerPos) instanceof SpawnerBlockEntity spawner)) return false;
        var entity = new CompoundTag();
        entity.putString("id", "minecraft:zombie");
        var spawnData = new CompoundTag();
        spawnData.put("entity", entity);
        var configuration = new CompoundTag();
        configuration.putShort("Delay", (short)20_000);
        configuration.put("SpawnData", spawnData);
        spawner.getSpawner().load(level, spawnerPos, configuration);
        spawner.setChanged();
        spawnerFixture = spawnerPos.immutable();
        return true;
    }

    private static BlockPos installPenFixture(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for Observatory smoke enclosure");
        var level = player.serverLevel();
        var origin = player.blockPosition();
        for (int x = -3; x <= 3; x++) {
            for (int z = 3; z <= 10; z++) {
                if (x != -3 && x != 3 && z != 3 && z != 10) continue;
                var block = origin.offset(x, 0, z);
                if (level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4) == null) {
                    throw new IllegalStateException("No loaded chunk for Observatory smoke enclosure");
                }
                level.setBlock(block, Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        var names = List.of(FIRST_HORSE, SECOND_HORSE);
        for (int i = 0; i < names.size(); i++) {
            var horse = EntityType.HORSE.create(level);
            if (horse == null) throw new IllegalStateException("Could not create Observatory smoke horse");
            horse.setNoAi(true);
            horse.setTamed(true);
            horse.setAge(0);
            horse.setCustomName(Component.literal(names.get(i)));
            horse.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.21 + i * 0.02);
            horse.setHealth(horse.getMaxHealth());
            horse.moveTo(origin.getX() + (i == 0 ? -1.0 : 2.0), origin.getY(), origin.getZ() + 7.0, 180F, 0F);
            if (!level.addFreshEntity(horse)) throw new IllegalStateException("Could not add Observatory smoke horse");
        }
        var cow = EntityType.COW.create(level);
        if (cow == null) throw new IllegalStateException("Could not create Observatory smoke cow");
        cow.setNoAi(true);
        cow.setCustomName(Component.literal(PEN_COW));
        cow.moveTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 5.4, 180F, 0F);
        if (!level.addFreshEntity(cow)) throw new IllegalStateException("Could not add Observatory smoke cow");
        player.connection.teleport(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5, 0F, 14F);
        return origin.south(3);
    }

    private static CombatFixture installCombatFixture(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for Observatory smoke targets");
        var level = player.serverLevel();
        var origin = player.blockPosition();
        var walk = origin.offset(4, 0, -9);
        var disturbance = origin.offset(3, 0, -7);
        var warden = EntityType.WARDEN.create(level);
        var target = EntityType.VILLAGER.create(level);
        if (warden == null || target == null) throw new IllegalStateException("Could not create Observatory target fixture");
        // Freeze only the disposable world so vanilla AI cannot consume the sampled memories.
        server.tickRateManager().setFrozen(true);
        warden.setCustomName(Component.literal(WARDEN));
        warden.moveTo(origin.getX() + 0.5, origin.getY(), origin.getZ() - 2.2, 180F, 0F);
        target.setNoAi(true);
        target.setCustomName(Component.literal(WARDEN_TARGET));
        target.moveTo(origin.getX() - 3.5, origin.getY(), origin.getZ() - 7.5, 0F, 0F);
        if (!level.addFreshEntity(warden) || !level.addFreshEntity(target)) {
            throw new IllegalStateException("Could not add Observatory smoke targets");
        }
        warden.increaseAngerAt(target, 100, false);
        warden.setAttackTarget(target);
        warden.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(walk, 1F, 0));
        warden.getBrain().setMemory(MemoryModuleType.DISTURBANCE_LOCATION, disturbance);
        player.connection.teleport(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5, 180F, 9F);
        return new CombatFixture(warden.getUUID(), walk, disturbance);
    }

    private static boolean hasWidget(Screen screen, String label) {
        return screen.children().stream().anyMatch(child -> child instanceof AbstractWidget widget && matches(widget, label));
    }

    static boolean hasInactiveWidget(Screen screen, String label) {
        return screen.children().stream().anyMatch(child -> child instanceof AbstractWidget widget && !widget.active
                && widget.visible && widget.getMessage().getString().equals(label));
    }

    private static boolean matches(AbstractWidget widget, String label) {
        return widget.active && widget.visible && widget.getMessage().getString().equals(label);
    }

    static boolean locate(Screen screen, String label, String marker) {
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget widget && matches(widget, label)) {
                markScreenPoint(marker, widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0);
                return true;
            }
        }
        return false;
    }

    /** As {@link #locate}, but also looks inside row lists such as the Overlays tab's switches. */
    static boolean locateNested(Screen screen, String label, String marker) {
        return locateIn(screen.children(), label, marker);
    }

    private static boolean locateIn(List<? extends GuiEventListener> children, String label, String marker) {
        for (var child : children) {
            if (child instanceof AbstractWidget widget && matches(widget, label)) {
                markScreenPoint(marker, widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0);
                return true;
            }
            if (child instanceof ContainerEventHandler container && locateIn(container.children(), label, marker)) return true;
        }
        return false;
    }

    private static void markPinChip(Screen screen) {
        var font = Minecraft.getInstance().font;
        int chipWidth = Math.max(font.width(Component.translatable("observatory_debug.nearby.pin")),
                font.width(Component.translatable("observatory_debug.nearby.pinned"))) + 8;
        for (var child : screen.children()) {
            if (child instanceof ObjectSelectionList<?> list && !list.children().isEmpty()) {
                // Row content starts 4 pixels below the list top; the chip is centred in the 22-pixel row.
                markScreenPoint("CLIENT_VIEW_PIN_CHIP", list.getRowLeft() + list.getRowWidth() - 6 - chipWidth / 2.0,
                        list.getY() + 4 + 11);
                return;
            }
        }
        throw new AssertionError("No Nearby list to pin from");
    }

    private static boolean locateCowRow(Screen screen) {
        for (var child : screen.children()) {
            if (child instanceof ObjectSelectionList<?> list && !list.children().isEmpty()
                    && list.children().getFirst().getNarration().getString().startsWith(PEN_COW + ", ")) {
                markScreenPoint("ENCLOSURE_LOCATE_ROW", list.getX() + list.getWidth() / 2.0, list.getY() + 12);
                return true;
            }
        }
        return false;
    }

    private static void markScreenPoint(String marker, double x, double y) {
        var window = Minecraft.getInstance().getWindow();
        int screenX = (int) (x * window.getScreenWidth() / window.getGuiScaledWidth());
        int screenY = (int) (y * window.getScreenHeight() / window.getGuiScaledHeight());
        LOGGER.info("Observatory smoke {} {} {}", marker, screenX, screenY);
    }

    private record CombatFixture(UUID warden, BlockPos walk, BlockPos disturbance) {}

    private enum Stage {
        TITLE, SURVIVAL, FIXTURE, INSPECTOR, WORLD_TAB, SCAN, OVERLAY,
        STRUCTURE_OPEN, STRUCTURE_LAYER, STRUCTURE_CHOICE, STRUCTURE_TAB, STRUCTURE_SCAN, STRUCTURE_OVERLAY,
        SPAWNER_OPEN, SPAWNER_LAYER, SPAWNER_CHOICE, SPAWNER_TAB, SPAWNER_SCAN, SPAWNER_OVERLAY,
        SPAWNER_AIM, SPAWNER_PICK, SPAWNER_PICK_OVERLAY,
        ENCLOSURE_OPEN, ENCLOSURE_FIXTURE, ENCLOSURE_PAIR, ENCLOSURE_HIGHLIGHT, ENCLOSURE_OVERLAY,
        ENCLOSURE_LOCATE_ROW, ENCLOSURE_LOCATE_BUTTON, ENCLOSURE_LOCATE_OVERLAY, ENCLOSURE_HIDE_BUTTON,
        ENCLOSURE_HIDE_COMPLETE, TARGETS_START, TARGETS_FIXTURE, WARDEN_PICK, WARDEN_INSPECT, KEYBOARD_TAB, KEYBOARD_CLOSE,
        SDK_CLIENT_ENABLE, SDK_CLIENT_START, SDK_CLIENT_SCAN, SDK_CLIENT_PANEL, SDK_CLIENT_LIVE_CHANGE, SDK_CLIENT_VISIBLE,
        SDK_CLIENT_CLOSING,
        SDK_EXAMPLE_PANEL,
        CLIENT_VIEW_ENABLE, CLIENT_VIEW_READY, CLIENT_VIEW_PANEL, CLIENT_VIEW_PIN, CLIENT_VIEW_WORLD_OPEN, CLIENT_VIEW_WORLD,
        COMPLETE

    }
}
