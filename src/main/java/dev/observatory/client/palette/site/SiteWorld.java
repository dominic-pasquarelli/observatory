package dev.observatory.client.palette.site;

import dev.observatory.integration.SableSiteFrames;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteCapture;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

/**
 * What a site plan reads from the client's own world: the blocks in its box, only where the client
 * already has the chunk, and which frame a marked block belongs to. Never loads, changes or asks the
 * server for anything. Client thread only.
 */
public final class SiteWorld {
    private SiteWorld() {}

    /** The frame of a clicked block: an assembled Sable ship's, or the dimension's. */
    public static String frame(ClientLevel level, BlockPos pos) {
        String ship = SableSiteFrames.shipFrame(level, pos);
        return ship != null ? ship : "world:" + level.dimension().location();
    }

    /** True when the frame belongs to a ship rather than the world. */
    public static boolean ship(String frame) { return frame.startsWith("sable:"); }

    /** Reads the box's blocks; unloaded chunks read as unknown. */
    public static SiteCapture capture(ClientLevel level, SiteBox box) {
        var pos = new BlockPos.MutableBlockPos();
        return SiteCapture.read(box, (x, y, z) -> {
            if (!level.hasChunk(x >> 4, z >> 4) || level.isOutsideBuildHeight(y)) return null;
            pos.set(x, y, z);
            BlockState state = level.getBlockState(pos);
            return new SiteCapture.Reader.Block(id(state), surface(level, pos, state));
        });
    }

    /** A plain full cube without a block entity: the blocks a surface is made of. */
    static boolean surface(ClientLevel level, BlockPos pos, BlockState state) {
        return !state.isAir() && !state.hasBlockEntity() && state.isCollisionShapeFullBlock(level, pos)
                && state.getFluidState().isEmpty();
    }

    public static String id(BlockState state) { return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(); }

    /** The block ID at a position, or null when the chunk isn't loaded. */
    public static @Nullable String idAt(ClientLevel level, int x, int y, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) return null;
        return id(level.getBlockState(new BlockPos(x, y, z)));
    }

    /**
     * A file name for the world being played: the save folder in singleplayer, the server address in
     * multiplayer, made safe for a file name and kept apart by a short hash.
     */
    public static @Nullable String worldKey(Minecraft game) {
        String raw;
        var server = game.getSingleplayerServer();
        if (server != null) {
            var folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
            raw = "local-" + (folder == null ? server.getWorldData().getLevelName() : folder.toString());
        } else if (game.getCurrentServer() != null) {
            raw = "server-" + game.getCurrentServer().ip;
        } else {
            return null;
        }
        String safe = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "_");
        if (safe.length() > 48) safe = safe.substring(0, 48);
        int hash = 0;
        for (byte b : raw.getBytes(StandardCharsets.UTF_8)) hash = 31 * hash + b;
        return safe + "-" + Integer.toHexString(hash);
    }
}
