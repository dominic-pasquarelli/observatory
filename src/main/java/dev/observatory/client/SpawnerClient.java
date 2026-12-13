package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.SpawnerData;
import dev.observatory.spawner.ActivationCoverage;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client side of the spawner check: picking a spawner with an Inspect click, which parts of the check to draw,
 * and which feet heights to show. The server runs the check through the World spawner layer and decides whether
 * the clicked block is a spawner it can read; see docs/SPAWNERS.md.
 */
public final class SpawnerClient {
    /** Parts of the spawner overlay the player can hide one by one. */
    public enum Part {
        /** The attempt blocks at each feet height, coloured by what attempts landing there meet. */
        SPACE,
        /** The box where mobs of the spawner's kind count against its limit, and the mobs counted. */
        COUNT,
        /** Where a player keeps the spawner running, and where one spot runs several. */
        REACH
    }

    /** Which feet heights of the attempt volume to draw. Attempts use each one a third of the time. */
    public enum Heights {
        ALL, LOWER, LEVEL, UPPER;

        /** Whether a cell at this offset from the spawner block's Y is drawn. */
        public boolean includes(int dy) {
            return switch (this) {
                case ALL -> true;
                case LOWER -> dy == -1;
                case LEVEL -> dy == 0;
                case UPPER -> dy == 1;
            };
        }
    }

    private static final Set<Part> shown = EnumSet.allOf(Part.class);
    private static Heights heights = Heights.ALL;
    private static SpawnerData.Check plannedFor;
    private static ActivationCoverage.Plan plan;

    private SpawnerClient() {}

    public static boolean shown(Part part) { return shown.contains(part); }

    public static void setShown(Part part, boolean value) {
        if (value) shown.add(part);
        else shown.remove(part);
    }

    public static Heights heights() { return heights; }

    public static void setHeights(Heights value) { heights = value; }

    /** Ordinary monster spawners only: trial spawners run different rules. */
    static boolean isSpawner(BlockState state) { return state.is(Blocks.SPAWNER); }

    /** True for a loaded vanilla spawner block, the only block that starts a spawner check. */
    static boolean isSpawner(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        return game.level != null && !game.level.isOutsideBuildHeight(position)
                && game.level.hasChunk(position.getX() >> 4, position.getZ() >> 4)
                && isSpawner(game.level.getBlockState(position));
    }

    static boolean isTrialSpawner(BlockState state) { return state.is(Blocks.TRIAL_SPAWNER); }

    /** A click on a spawner in the world: check that spawner and open the World tab. */
    static void inspect(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!ClientState.serverToolsAvailable()) {
            game.player.displayClientMessage(Component.literal(ClientState.serverToolsRestriction()), true);
            return;
        }
        if (isSpawner(position)
                && ClientPanel.checkSpawner(new BlockPoint(position.getX(), position.getY(), position.getZ()))) {
            game.setScreen(new ObservatoryScreen(Tab.WORLD));
        }
    }

    /**
     * Where one standing spot runs the most of the listed spawners, nearest to where you stood when the check
     * arrived, or null for fewer than two spawners. Computed once per check.
     */
    static ActivationCoverage.Plan plan(SpawnerData.Check check) {
        if (check == null || check.sites().size() < 2) return null;
        if (check == plannedFor) return plan;
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return null;
        var spheres = check.sites().stream().map(SpawnerText::sphere).toList();
        plan = ActivationCoverage.plan(spheres, game.player.getX(), game.player.getY(), game.player.getZ(),
                game.level.getMinBuildHeight(), game.level.getMaxBuildHeight() - 1);
        plannedFor = check;
        return plan;
    }

    static void resetPlan() {
        plannedFor = null;
        plan = null;
    }

    /** The shown spawner overlay when it is current, fresh and in this dimension; else null. */
    static WorldOverlay overlay() {
        Minecraft game = Minecraft.getInstance();
        WorldOverlay world = ClientState.snapshot().world();
        if (!ClientState.enabled || game.level == null || world == null || world.layer() != WorldLayer.SPAWNER
                || ClientState.worldLayer != WorldLayer.SPAWNER || !ClientState.isFresh()
                || ClientState.worldScanPending() || ClientState.enclosureFocused()
                || !ClientState.snapshot().dimension().equals(game.level.dimension().location().toString())) {
            return null;
        }
        return world;
    }

    /** The live activation line for the HUD, or null when the player range part is hidden or nothing is checked. */
    static String liveText() {
        Minecraft game = Minecraft.getInstance();
        SpawnerData.Check check = shown(Part.REACH) ? check() : null;
        if (check == null || game.player == null) return null;
        return SpawnerText.live(check, game.player.getX(), game.player.getY(), game.player.getZ());
    }

    /** The shown spawner check, or null. */
    static SpawnerData.Check check() {
        WorldOverlay world = overlay();
        SpawnerView view = world == null ? null : world.spawner();
        return view == null ? null : view.check();
    }
}
