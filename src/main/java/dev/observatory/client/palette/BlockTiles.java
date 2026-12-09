package dev.observatory.client.palette;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.observatory.client.palette.BlockLook.FlatQuad;
import dev.observatory.client.palette.BlockLook.View;
import dev.observatory.palette.BlockSwatch.Face;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * Draws blocks as flat texture tiles in screens. Looks are read on first use and kept until
 * resources reload. Client render thread only.
 */
public final class BlockTiles {
    /** Enough for every block a few screens show; cleared rather than grown past this. */
    private static final int CACHE_LIMIT = 4096;
    private static final Map<String, BlockLook> LOOKS = new HashMap<>();

    private BlockTiles() {}

    /** The look of a block's default state, or {@link BlockLook#EMPTY} for unknown blocks. */
    public static BlockLook look(String block) {
        BlockLook cached = LOOKS.get(block);
        if (cached != null) return cached;
        if (LOOKS.size() >= CACHE_LIMIT) LOOKS.clear();
        BlockLook look;
        ResourceLocation id = ResourceLocation.tryParse(block);
        var entry = id == null ? null : BuiltInRegistries.BLOCK.get(id);
        if (entry == null || entry == Blocks.AIR) look = BlockLook.EMPTY;
        else {
            try {
                look = BlockLook.capture(entry.defaultBlockState());
            } catch (RuntimeException exception) {
                // A model that needs a real world; the tile falls back to the block's color.
                look = BlockLook.EMPTY;
            }
        }
        LOOKS.put(block, look);
        return look;
    }

    /** Called when resources reload: texture coordinates in the cached looks are no longer valid. */
    public static void invalidate() { LOOKS.clear(); }

    /**
     * Draws {@code block} into the square at ({@code x}, {@code y}), or fills it with
     * {@code fallbackRgb} when the block shows nothing from that side.
     *
     * @param tintScale per-channel factors for tinted faces, to show a block as it was saved in a
     *     particular biome; null for the game's default tint
     */
    public static void draw(GuiGraphics graphics, String block, Face face, int fallbackRgb, int x, int y, int size,
            @Nullable float[] tintScale) {
        try (var batch = new Batch(graphics)) {
            batch.add(block, face, fallbackRgb, x, y, size, tintScale);
        }
    }

    /**
     * Draws many tiles with as few draw calls as possible. Tiles must not overlap: blocks with
     * nothing to show are filled with their color after the textures.
     */
    public static final class Batch implements AutoCloseable {
        private final GuiGraphics graphics;
        private final Matrix4f matrix;
        private final List<int[]> fills = new ArrayList<>();
        private ResourceLocation atlas;
        private BufferBuilder buffer;

        public Batch(GuiGraphics graphics) {
            this.graphics = graphics;
            graphics.flush();
            matrix = new Matrix4f(graphics.pose().last().pose());
        }

        public void add(String block, Face face, int fallbackRgb, int x, int y, int size, @Nullable float[] tintScale) {
            BlockLook look = look(block);
            View view = look.view(face);
            if (look.quads(view).isEmpty()) {
                fills.add(new int[] {x, y, size, fallbackRgb});
                return;
            }
            for (FlatQuad quad : look.quads(view)) {
                if (buffer == null || !quad.atlas().equals(atlas)) {
                    upload();
                    atlas = quad.atlas();
                    buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                }
                int color = 0xFF000000 | scaled(quad.tint(), tintScale);
                for (int vertex = 0; vertex < 4; vertex++) {
                    buffer.addVertex(matrix, x + quad.x()[vertex] * size, y + quad.y()[vertex] * size, 0)
                            .setUv(quad.u()[vertex], quad.v()[vertex]).setColor(color);
                }
            }
        }

        private void upload() {
            if (buffer == null) return;
            var mesh = buffer.build();
            buffer = null;
            if (mesh == null) return;
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, atlas);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            BufferUploader.drawWithShader(mesh);
            RenderSystem.disableBlend();
        }

        @Override public void close() {
            upload();
            for (int[] fill : fills) graphics.fill(fill[0], fill[1], fill[0] + fill[2], fill[1] + fill[2], 0xFF000000 | fill[3]);
        }
    }

    private static int scaled(int tint, @Nullable float[] scale) {
        if (scale == null || tint == 0xFFFFFF) return tint;
        int r = Math.min(255, Math.round((tint >> 16 & 0xFF) * scale[0]));
        int g = Math.min(255, Math.round((tint >> 8 & 0xFF) * scale[1]));
        int b = Math.min(255, Math.round((tint & 0xFF) * scale[2]));
        return r << 16 | g << 8 | b;
    }

    /**
     * Factors that turn a block's default color into {@code saved}, for {@link #draw}'s tint scale;
     * null when they are the same or either has a black channel.
     */
    @Nullable
    public static float[] tintScale(int saved, int catalog) {
        if ((saved & 0xFFFFFF) == (catalog & 0xFFFFFF)) return null;
        float[] scale = new float[3];
        for (int channel = 0; channel < 3; channel++) {
            int shift = 16 - channel * 8;
            int from = catalog >> shift & 0xFF, to = saved >> shift & 0xFF;
            if (from == 0) return null;
            scale[channel] = (float) to / from;
        }
        return scale;
    }
}
