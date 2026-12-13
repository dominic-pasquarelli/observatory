package dev.observatory.client;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared parts of the graphical smoke fixtures: a step runner, a disposable flat world, aiming,
 * server queries and the numbered {@code <PREFIX>_DO} lines the driving script acts on. One kit per
 * fixture, named by its log prefix. Test code only.
 */
final class SmokeKit {
    interface Step { boolean run(Minecraft game); }

    private static final Logger LOGGER = LoggerFactory.getLogger(SmokeKit.class);
    private static final int TIMEOUT_TICKS = 200;

    private final String prefix;
    private final List<Step> steps = new ArrayList<>();
    private int index, waited, sequence;
    private boolean started;
    UUID playerId;

    SmokeKit(String prefix) { this.prefix = prefix; }

    void add(Step step) { steps.add(step); }

    void pause(int ticks) {
        int[] left = {ticks};
        steps.add(game -> --left[0] <= 0);
    }

    /** Runs one tick: creates the world from the title screen, then the next step until it reports done. */
    void tick(Minecraft game, String worldName, Runnable plan) {
        if (game.getOverlay() != null) return;
        if (!started) {
            if (!(game.screen instanceof TitleScreen title)) return;
            started = true;
            plan.run();
            createWorld(game, title, worldName);
            return;
        }
        if (index >= steps.size()) return;
        try {
            if (steps.get(index).run(game)) {
                index++;
                waited = 0;
            } else if (++waited > TIMEOUT_TICKS) {
                throw new AssertionError("Step " + index + " timed out");
            }
        } catch (Throwable failure) {
            LOGGER.error("Observatory smoke {}_FAILED {}", prefix, failure.toString(), failure);
            index = steps.size();
        }
    }

    private static void createWorld(Minecraft game, TitleScreen title, String name) {
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        var settings = new LevelSettings("Observatory " + name, GameType.SURVIVAL, false, Difficulty.PEACEFUL, false,
                rules, WorldDataConfiguration.DEFAULT);
        game.createWorldOpenFlows().createFreshLevel("observatory-" + name, settings, new WorldOptions(0L, false, false),
                registry -> registry.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(), title);
    }

    ServerPlayer player(ServerLevel level) {
        var player = level.getServer().getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the smoke");
        return player;
    }

    /** Turns the player to look at the middle of {@code block}'s {@code face}; true once the game reports that aim. */
    static boolean aimAt(Minecraft game, BlockPos block, Direction face) {
        var player = game.player;
        Vec3 target = Vec3.atCenterOf(block).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.49));
        Vec3 d = target.subtract(player.getEyePosition());
        float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90);
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        return game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(block) && hit.getDirection() == face;
    }

    static <T> T server(Minecraft game, Function<ServerLevel, T> query) {
        var server = game.getSingleplayerServer();
        return server.submit(() -> query.apply(server.overworld())).join();
    }

    static AbstractWidget widget(Screen screen, Predicate<Object> test) {
        if (screen == null) return null;
        for (var child : screen.children()) if (test.test(child) && child instanceof AbstractWidget widget) return widget;
        return null;
    }

    /** The active button whose label is exactly {@code label}, or null. */
    static AbstractWidget button(Screen screen, String label) {
        return widget(screen, child -> child instanceof AbstractWidget w && w.active && w.visible && w.getMessage().getString().equals(label));
    }

    /** Window pixels of a GUI point, for the script's mouse. */
    static String point(double x, double y) {
        var window = Minecraft.getInstance().getWindow();
        return (int) (x * window.getScreenWidth() / window.getGuiScaledWidth()) + " "
                + (int) (y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    static String middle(AbstractWidget widget) { return point(widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0); }

    void act(String action) { log(prefix + "_DO " + sequence++ + " " + action); }

    void log(String text) { LOGGER.info("Observatory smoke {}", text); }
}
