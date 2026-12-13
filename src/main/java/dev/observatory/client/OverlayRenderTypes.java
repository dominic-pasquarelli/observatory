package dev.observatory.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

/**
 * Line styles for world overlays beyond vanilla's {@link RenderType#lines()}: a wider line for
 * what the reader is focused on, and a line that is not hidden by blocks in front of it.
 */
final class OverlayRenderTypes {
    /** Vanilla lines are 2.5 pixels at 1080p and scale with the window; emphasis is this much wider. */
    private static final float EMPHASIS_WIDTH = 4.5F;

    private static final RenderType EMPHASIS = RenderType.create("observatory_emphasis_lines",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                    .setLineState(new WindowScaledLine(EMPHASIS_WIDTH))
                    .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setOutputState(RenderStateShard.ITEM_ENTITY_TARGET)
                    .setWriteMaskState(RenderStateShard.COLOR_DEPTH_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));

    private static final RenderType SEE_THROUGH = RenderType.create("observatory_see_through_lines",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                    .setLineState(new RenderStateShard.LineStateShard(OptionalDouble.empty()))
                    .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setOutputState(RenderStateShard.ITEM_ENTITY_TARGET)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));

    private OverlayRenderTypes() {}

    /** Depth-tested lines, wider than vanilla's, for the selected mob's markers. */
    static RenderType emphasis() { return EMPHASIS; }

    /** Lines drawn whatever is in front of them. Draw them faint, before the depth-tested pass. */
    static RenderType seeThrough() { return SEE_THROUGH; }

    /** A line width that grows with the window as vanilla's default does, from a wider base. */
    private static final class WindowScaledLine extends RenderStateShard.LineStateShard {
        private final float base;

        WindowScaledLine(float base) {
            super(OptionalDouble.of(base));
            this.base = base;
        }

        @Override public void setupRenderState() {
            RenderSystem.lineWidth(Math.max(base, Minecraft.getInstance().getWindow().getWidth() / 1920.0F * base));
        }

        @Override public void clearRenderState() { RenderSystem.lineWidth(1.0F); }
    }
}
