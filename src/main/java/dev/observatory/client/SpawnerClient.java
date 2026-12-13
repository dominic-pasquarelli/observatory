package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.InspectionData.BlockPoint;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;

/**
 * Picking a monster spawner in the world. The check itself is the World tab's Mob spawner layer;
 * the server decides whether the clicked block is a spawner it can read.
 */
final class SpawnerClient {
    private SpawnerClient() {}

    /** True for a loaded vanilla spawner block, the only block that starts a spawner check. */
    static boolean isSpawner(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        return game.level != null && !game.level.isOutsideBuildHeight(position)
                && game.level.hasChunk(position.getX() >> 4, position.getZ() >> 4)
                && game.level.getBlockState(position).is(Blocks.SPAWNER);
    }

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
}
