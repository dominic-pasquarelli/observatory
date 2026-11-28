package dev.observatory.client;

import dev.observatory.model.InspectionData.WorldLayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Test fixture for the X11 smoke script; excluded from the distributable JAR. */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class ClientSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.clientSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientSmoke.class);
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<Boolean> worldFixture;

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
        }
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
                if (locate(event.getScreen(), "World", "STRUCTURE_WORLD_TAB")) stage = Stage.STRUCTURE_LAYER;
            }
            case STRUCTURE_LAYER -> {
                if (locate(event.getScreen(), "Hostile spawn", "STRUCTURE_LAYER_SELECTOR")) stage = Stage.STRUCTURE_TAB;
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
                if (locate(event.getScreen(), "World", "SPAWNER_WORLD_TAB")) stage = Stage.SPAWNER_LAYER;
            }
            case SPAWNER_LAYER -> {
                if (locate(event.getScreen(), "Structure borders", "SPAWNER_LAYER_SELECTOR")) stage = Stage.SPAWNER_TAB;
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
            stage = Stage.COMPLETE;
            LOGGER.info("Observatory smoke SPAWNER_OVERLAY_RENDERED");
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

    private static boolean hasWidget(Screen screen, String label) {
        return screen.children().stream().anyMatch(child -> child instanceof AbstractWidget widget && matches(widget, label));
    }

    private static boolean matches(AbstractWidget widget, String label) {
        return widget.active && widget.visible && widget.getMessage().getString().equals(label);
    }

    private static boolean locate(Screen screen, String label, String marker) {
        var window = Minecraft.getInstance().getWindow();
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget widget && matches(widget, label)) {
                int x = (int) ((widget.getX() + widget.getWidth() / 2.0) * window.getScreenWidth() / window.getGuiScaledWidth());
                int y = (int) ((widget.getY() + widget.getHeight() / 2.0) * window.getScreenHeight() / window.getGuiScaledHeight());
                LOGGER.info("Observatory smoke {} {} {}", marker, x, y);
                return true;
            }
        }
        return false;
    }

    private enum Stage {
        TITLE, SURVIVAL, FIXTURE, INSPECTOR, WORLD_TAB, SCAN, OVERLAY,
        STRUCTURE_OPEN, STRUCTURE_LAYER, STRUCTURE_TAB, STRUCTURE_SCAN, STRUCTURE_OVERLAY,
        SPAWNER_OPEN, SPAWNER_LAYER, SPAWNER_TAB, SPAWNER_SCAN, SPAWNER_OVERLAY, COMPLETE
    }
}
