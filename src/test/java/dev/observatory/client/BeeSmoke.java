package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.ApiaryClient.Layer;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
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
 * Test fixture for {@code scripts/bee-smoke.sh}: a real client clicks a hive in Inspect mode,
 * reads the Bees tab, sees the overlay, switches to full hives, hides a layer and clears the
 * check, while this fixture says where to click and checks what each input did. Excluded from
 * the distributable JAR.
 */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class BeeSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.beeSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(BeeSmoke.class);
    /** Ticks a view stays still so the script can take its screenshot. */
    private static final int SHOT_TICKS = 60;
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<BlockPos> fixture;
    private static BlockPos hive;
    private static int firstRequest;
    private static int wait;

    private BeeSmoke() {}

    private enum Stage {
        TITLE, WORLD, FIXTURE, AIM, CLICKED, READY, PANEL_SHOWN, OVERLAY, OVERLAY_SHOWN, REOPENED, FULL_CLICK, FULL_READY,
        HEAT_CLICK, HEAT_HIDDEN, CLEAR_CLICK, CLEARED, DONE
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
                fixture = server.submit(() -> installFixture(server, player));
                stage = Stage.FIXTURE;
            }
            case FIXTURE -> {
                if (!fixture.isDone()) return;
                hive = fixture.join();
                stage = Stage.AIM;
            }
            case AIM -> {
                if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                        || !hit.getBlockPos().equals(hive)) return;
                ClientState.setInspect(true);
                stage = Stage.CLICKED;
                mark("BEE_HIVE_AIMED");
            }
            case PANEL_SHOWN -> {
                stage = Stage.OVERLAY;
                mark("BEE_PANEL_RENDERED");
            }
            case OVERLAY -> {
                if (game.screen != null) return;
                View view = ApiaryClient.view();
                require(view != null && ApiaryOverlay.drawable(view), "The finished check stays drawn after closing the panel");
                require(ApiaryOverlay.hasMap(view), "The overlay has a ground map");
                wait = SHOT_TICKS;
                stage = Stage.OVERLAY_SHOWN;
            }
            case OVERLAY_SHOWN -> {
                stage = Stage.REOPENED;
                mark("BEE_OVERLAY_RENDERED");
            }
            case CLEARED -> {
                var snapshot = ClientState.snapshot();
                if (ApiaryClient.hasAnchor() || snapshot.apiary() != null || !ClientState.isFresh()) return;
                stage = Stage.DONE;
                mark("BEE_CLEARED");
                mark("BEE_SMOKE_COMPLETE");
            }
            default -> {}
        }
    }

    @SubscribeEvent
    public static void screenRendered(ScreenEvent.Render.Post event) {
        if (!ENABLED || !(event.getScreen() instanceof ObservatoryScreen screen) || wait > 0) return;
        var tab = ObservatoryPanel.state().tab();
        if (tab != ObservatoryPanel.Tab.BEES) return;
        View view = ApiaryClient.view();
        switch (stage) {
            case CLICKED -> {
                // The click opened the Bees tab; wait for the server's finished check.
                if (view == null || view.status() != Status.READY) return;
                checkFirst(view);
                firstRequest = view.requestId();
                wait = SHOT_TICKS;
                stage = Stage.PANEL_SHOWN;
            }
            case REOPENED -> {
                if (ClientSmoke.locate(screen, "Full hives", "BEE_FULL_BUTTON")) stage = Stage.FULL_CLICK;
            }
            case FULL_CLICK -> {
                if (!ApiaryClient.fillHives() || view == null || view.status() != Status.READY
                        || view.requestId() == firstRequest) return;
                require(view.stats().bees() == 3, "Full hives models three new bees: " + view.stats());
                stage = Stage.FULL_READY;
                mark("BEE_FULL_READY runs=" + view.stats().runs() + " home=" + view.stats().home());
            }
            case FULL_READY -> {
                if (ClientSmoke.locate(screen, "Heat", "BEE_HEAT_TOGGLE")) stage = Stage.HEAT_CLICK;
            }
            case HEAT_CLICK -> {
                if (ApiaryClient.shown(Layer.HEAT)) return;
                stage = Stage.HEAT_HIDDEN;
                mark("BEE_HEAT_HIDDEN");
            }
            case HEAT_HIDDEN -> {
                if (ClientSmoke.locate(screen, "Clear", "BEE_CLEAR_BUTTON")) stage = Stage.CLEAR_CLICK;
            }
            case CLEAR_CLICK -> {
                if (ApiaryClient.hasAnchor()) return;
                stage = Stage.CLEARED;
            }
            default -> {}
        }
    }

    private static void checkFirst(View view) {
        var stats = view.stats();
        ApiaryData.Hive clicked = view.hives().getFirst();
        require(clicked.has(ApiaryData.HIVE_CLICKED) && clicked.x() == hive.getX() && clicked.z() == hive.getZ(),
                "The clicked hive comes first: " + clicked);
        require(stats.runs() >= 2 && stats.bees() == 3, "Models the hive's three bees: " + stats);
        require(view.reachCells() > 0 && !view.columns().isEmpty(), "Reachable airspace is mapped");
        require(view.markers().stream().anyMatch(marker -> marker.kind() == MarkerKind.WITHER_ROSE),
                "The wither rose is marked");
        require(view.markers().stream().anyMatch(marker -> marker.kind() == MarkerKind.FLOWER), "Flowers are marked");
        require(view.findings().stream().anyMatch(ApiaryData.Finding::modelled), "The model reports a finding");
        require(ApiaryText.title(view, false, true).startsWith("Beehive · 1 hive"), ApiaryText.title(view, false, true));
        mark("BEE_CHECK runs=" + stats.runs() + " home=" + stats.home() + " homeless=" + stats.homeless()
                + " died=" + stats.died() + " reach=" + view.reachCells() + " columns=" + view.columns().size()
                + " markers=" + view.markers().size());
        for (ApiaryData.Finding finding : view.findings()) {
            LOGGER.info("Bee smoke finding {}: {}", finding.modelled() ? "model" : "now", finding.text());
        }
    }

    private static void createWorld(Minecraft game) {
        if (!(game.screen instanceof TitleScreen title)) return;
        stage = Stage.WORLD;
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        var settings = new LevelSettings("Observatory bee smoke", GameType.SURVIVAL, false, Difficulty.NORMAL, false,
                rules, WorldDataConfiguration.DEFAULT);
        game.createWorldOpenFlows().createFreshLevel("observatory-bee-smoke", settings, new WorldOptions(0L, false, false),
                registry -> registry.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(), title);
    }

    /**
     * A hive facing the player with three bees inside, a ring of flowers, a wither rose, a pond
     * and a cactus; the player looks at the hive.
     */
    private static BlockPos installFixture(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the bee smoke");
        var level = player.serverLevel();
        var origin = player.blockPosition();
        BlockPos hivePos = origin.offset(0, 1, 5);
        level.setBlockAndUpdate(hivePos, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.FACING, Direction.NORTH));
        level.setBlockAndUpdate(hivePos.below(), Blocks.OAK_LOG.defaultBlockState());
        if (!(level.getBlockEntity(hivePos) instanceof BeehiveBlockEntity entity)) {
            throw new IllegalStateException("No beehive entity for the bee smoke");
        }
        for (int bee = 0; bee < 3; bee++) entity.storeBee(BeehiveBlockEntity.Occupant.create(0));
        for (int angle = 0; angle < 360; angle += 30) {
            double radians = Math.toRadians(angle);
            BlockPos flower = origin.offset((int) Math.round(7 * Math.cos(radians)), 0, 5 + (int) Math.round(7 * Math.sin(radians)));
            level.setBlockAndUpdate(flower, (angle / 30) % 2 == 0 ? Blocks.POPPY.defaultBlockState()
                    : Blocks.DANDELION.defaultBlockState());
        }
        level.setBlockAndUpdate(origin.offset(3, 0, 9), Blocks.WITHER_ROSE.defaultBlockState());
        for (int x = -7; x <= -4; x++) {
            for (int z = 9; z <= 11; z++) level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.WATER.defaultBlockState());
        }
        level.setBlockAndUpdate(origin.offset(5, -1, 2), Blocks.SAND.defaultBlockState());
        level.setBlockAndUpdate(origin.offset(5, 0, 2), Blocks.CACTUS.defaultBlockState());
        // Stand well within Survival's 4.5-block reach of the hive's face.
        double standZ = origin.getZ() + 2.5;
        double dy = hivePos.getY() + 0.5 - (origin.getY() + player.getEyeHeight());
        double dz = hivePos.getZ() - standZ;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, dz));
        player.connection.teleport(origin.getX() + 0.5, origin.getY(), standZ, 0F, pitch);
        return hivePos;
    }

    private static void mark(String marker) {
        LOGGER.info("Observatory smoke {}", marker);
    }

    private static void require(boolean condition, String message) {
        if (condition) return;
        LOGGER.error("Observatory smoke BEE_FAILED {}", message);
        throw new AssertionError(message);
    }
}
