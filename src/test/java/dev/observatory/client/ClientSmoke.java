package dev.observatory.client;

import dev.observatory.model.InspectionData.WorldLayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Test fixture for the X11 smoke script; excluded from the distributable JAR. */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class ClientSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.clientSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientSmoke.class);
    private static Stage stage = Stage.TITLE;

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
            default -> { }
        }
    }

    @SubscribeEvent
    public static void worldRendered(RenderGuiEvent.Post event) {
        if (!ENABLED || stage != Stage.OVERLAY || Minecraft.getInstance().screen != null || !scanComplete()) return;
        stage = Stage.COMPLETE;
        LOGGER.info("Observatory smoke OVERLAY_RENDERED");
    }

    private static boolean scanComplete() {
        var overlay = ClientState.snapshot().world();
        return ClientState.isFresh() && overlay != null && overlay.layer() == WorldLayer.HOSTILE_SPAWN
                && overlay.complete() && !overlay.tiles().isEmpty();
    }

    private static boolean locate(Screen screen, String label, String marker) {
        var window = Minecraft.getInstance().getWindow();
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget widget && widget.active && widget.visible
                    && widget.getMessage().getString().equals(label)) {
                int x = (int) ((widget.getX() + widget.getWidth() / 2.0) * window.getScreenWidth() / window.getGuiScaledWidth());
                int y = (int) ((widget.getY() + widget.getHeight() / 2.0) * window.getScreenHeight() / window.getGuiScaledHeight());
                LOGGER.info("Observatory smoke {} {} {}", marker, x, y);
                return true;
            }
        }
        return false;
    }

    private enum Stage { TITLE, SURVIVAL, INSPECTOR, WORLD_TAB, SCAN, OVERLAY, COMPLETE }
}
