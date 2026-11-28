package dev.observatory.client;

import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.network.ObservatoryNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ObjectSelectionList;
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
import net.minecraft.world.phys.HitResult;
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
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientSmoke.class);
    private static float penYaw, penPitch;
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<Boolean> worldFixture;
    private static CompletableFuture<BlockPos> penFixture;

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
        } else if (stage == Stage.CLIENT_VIEW_READY && clientViewReady()) {
            stage = Stage.CLIENT_VIEW_PANEL;
            LOGGER.info("Observatory smoke CLIENT_VIEW_READY");
        }
    }

    @SubscribeEvent
    public static void simulateMissingCompanion(InputEvent.Key event) {
        if (!ENABLED || stage != Stage.CLIENT_VIEW_ENABLE || event.getKey() != GLFW.GLFW_KEY_F8
                || event.getAction() != GLFW.GLFW_PRESS) return;
        // Keep the same disposable world and tracked mobs while removing access to its mod channel.
        ObservatoryNetwork.configureClientTransport(() -> false, ignored -> {
            throw new AssertionError("Client view attempted to send an Observatory query");
        });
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
                    stage = Stage.CLIENT_VIEW_ENABLE;
                    LOGGER.info("Observatory smoke ENCLOSURE_LOCATE_HIDDEN");
                }
            }
            case CLIENT_VIEW_PANEL -> {
                if (clientViewReady() && hasInactiveWidget(event.getScreen(), "Nearby")) {
                    stage = Stage.CLIENT_VIEW_WORLD_OPEN;
                    LOGGER.info("Observatory smoke CLIENT_VIEW_RENDERED");
                } else if (clientViewReady()) {
                    locate(event.getScreen(), "Nearby", "CLIENT_VIEW_NEARBY_TAB");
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

    @SubscribeEvent
    public static void worldRendered(RenderGuiEvent.Post event) {
        if (!ENABLED || Minecraft.getInstance().screen != null) return;
        if (stage == Stage.OVERLAY && scanComplete()) {
            stage = Stage.STRUCTURE_OPEN;
            LOGGER.info("Observatory smoke OVERLAY_RENDERED");
        } else if (stage == Stage.STRUCTURE_OVERLAY && structureScanComplete()) {
            stage = Stage.SPAWNER_OPEN;
            LOGGER.info("Observatory smoke STRUCTURE_OVERLAY_RENDERED");
        } else if (stage == Stage.SPAWNER_OVERLAY && spawnerScanComplete()) {
            stage = Stage.ENCLOSURE_OPEN;
            LOGGER.info("Observatory smoke SPAWNER_OVERLAY_RENDERED");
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
        return ClientState.isFresh() && overlay != null && overlay.layer() == WorldLayer.SPAWNER
                && overlay.complete() && overlay.spawner() != null && "minecraft:zombie".equals(overlay.spawner().entityId())
                && overlay.spawner().active() && overlay.attemptBounds() != null && !overlay.tiles().isEmpty();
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
        return !ObservatoryNetwork.canQuery() && !ClientState.serverToolsAvailable() && ClientState.isFresh() && ClientState.clientOnly()
                && "Client view".equals(ClientState.sessionLabel())
                && snapshot.world() == null && snapshot.scan() == null && snapshot.enclosure() == null
                && snapshot.mobs().stream().anyMatch(mob -> FIRST_HORSE.equals(mob.name()) && mob.horse() == null);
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

    private enum Stage {
        TITLE, SURVIVAL, FIXTURE, INSPECTOR, WORLD_TAB, SCAN, OVERLAY,
        STRUCTURE_OPEN, STRUCTURE_LAYER, STRUCTURE_CHOICE, STRUCTURE_TAB, STRUCTURE_SCAN, STRUCTURE_OVERLAY,
        SPAWNER_OPEN, SPAWNER_LAYER, SPAWNER_CHOICE, SPAWNER_TAB, SPAWNER_SCAN, SPAWNER_OVERLAY,
        ENCLOSURE_OPEN, ENCLOSURE_FIXTURE, ENCLOSURE_PAIR, ENCLOSURE_HIGHLIGHT, ENCLOSURE_OVERLAY,
        ENCLOSURE_LOCATE_ROW, ENCLOSURE_LOCATE_BUTTON, ENCLOSURE_LOCATE_OVERLAY, ENCLOSURE_HIDE_BUTTON,
        ENCLOSURE_HIDE_COMPLETE,
        CLIENT_VIEW_ENABLE, CLIENT_VIEW_READY, CLIENT_VIEW_PANEL, CLIENT_VIEW_WORLD_OPEN, CLIENT_VIEW_WORLD, COMPLETE
    }
}
