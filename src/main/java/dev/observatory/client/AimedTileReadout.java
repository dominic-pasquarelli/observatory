package dev.observatory.client;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Names the World overlay cell under the crosshair, as far away as the scan reaches.
 *
 * <p>The crosshair ray first meets the overlay's own plane at the sample height, which matches
 * the coloured quad the player sees even when the slice floats above the ground. If a block hides
 * that plane, the hit block's column is used instead. The ray is a client-side {@code Entity.pick},
 * the same block clip vanilla runs for the crosshair: it reads the client's copy of loaded chunks,
 * loads nothing and sends nothing to the server.
 */
final class AimedTileReadout {
    private static final double MAX_REACH = 160;
    private static final double QUAD_HEIGHT = 0.018;
    private static TileIndex index;
    private static WorldTile shownTile;
    private static String text;

    private AimedTileReadout() {}

    /** The readout for this tick, or null when nothing sampled is under the crosshair. */
    static String text() { return text; }

    /** The tile behind {@link #text()}, or null. */
    static WorldTile tile() { return shownTile; }

    static void reset() {
        index = null;
        shownTile = null;
        text = null;
    }

    static void tick(Minecraft game) {
        if (SpawnerClient.overlay() != null) {
            // Spawner checks hold three feet heights per column; the readout names all three.
            shownTile = null;
            text = game.screen == null ? aimedSpawnerColumn(game) : null;
            return;
        }
        WorldTile tile = aimedTile(game);
        if (tile == null) {
            shownTile = null;
            text = null;
        } else if (!tile.equals(shownTile)) {
            shownTile = tile;
            text = WorldLegendText.readout(index.world().layer(), tile).getString();
        }
    }

    /** The spawner column under the crosshair, by the spawner's own level first, then the block hit. */
    private static String aimedSpawnerColumn(Minecraft game) {
        WorldOverlay world = SpawnerClient.overlay();
        var view = world == null ? null : world.spawner();
        var check = view == null ? null : view.check();
        Entity camera = game.getCameraEntity();
        if (check == null || check.cells().isEmpty() || camera == null) return null;
        Vec3 eye = camera.getEyePosition(1.0F);
        Vec3 look = camera.getViewVector(1.0F);
        double reach = Math.min(MAX_REACH, eye.distanceTo(new Vec3(check.block().x() + 0.5, check.block().y(),
                check.block().z() + 0.5)) + check.cellRadius() * Mth.SQRT_OF_TWO + 8);
        HitResult hit = camera.pick(reach, 1.0F, false);
        double blocked = hit.getType() == HitResult.Type.MISS ? reach : eye.distanceTo(hit.getLocation());
        for (int dy : new int[] {0, -1, 1}) {
            if (Math.abs(look.y) <= 1.0E-6) break;
            double distance = (check.block().y() + dy + QUAD_HEIGHT - eye.y) / look.y;
            if (distance <= 0 || distance > blocked) continue;
            String text = SpawnerText.aimed(check, view.spawnRange(), Mth.floor(eye.x + look.x * distance),
                    Mth.floor(eye.z + look.z * distance));
            if (text != null) return text;
        }
        if (hit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
            return SpawnerText.aimed(check, view.spawnRange(), block.getBlockPos().getX(), block.getBlockPos().getZ());
        }
        return null;
    }

    private static WorldTile aimedTile(Minecraft game) {
        var snapshot = ClientState.snapshot();
        WorldOverlay world = snapshot.world();
        if (game.level == null || game.screen != null || !ClientState.enabled || ClientState.enclosureFocused()
                || world == null || world.layer() != ClientState.worldLayer || world.layer() == WorldLayer.STRUCTURES
                || world.tiles().isEmpty() || !ClientState.isFresh() || ClientState.worldScanPending()
                || !snapshot.dimension().equals(game.level.dimension().location().toString())) {
            return null;
        }
        Entity camera = game.getCameraEntity();
        if (camera == null) return null;
        if (index == null || index.world() != world) index = TileIndex.of(world);

        Vec3 eye = camera.getEyePosition(1.0F);
        Vec3 look = camera.getViewVector(1.0F);
        Point origin = world.origin();
        double reach = Math.min(MAX_REACH,
                Math.hypot(eye.x - origin.x(), eye.z - origin.z()) + world.radius() * Mth.SQRT_OF_TWO + 8);
        HitResult hit = camera.pick(reach, 1.0F, false);
        double blocked = hit.getType() == HitResult.Type.MISS ? reach : eye.distanceTo(hit.getLocation());

        if (Math.abs(look.y) > 1.0E-6) {
            double distance = (index.sampleY() + QUAD_HEIGHT - eye.y) / look.y;
            if (distance > 0 && distance <= blocked) {
                WorldTile tile = index.at(Mth.floor(eye.x + look.x * distance), Mth.floor(eye.z + look.z * distance));
                if (tile != null) return tile;
            }
        }
        if (hit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
            return index.at(block.getBlockPos().getX(), block.getBlockPos().getZ());
        }
        return null;
    }
}
