package dev.observatory.client.palette.site;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.integration.SableSiteFrames;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.site.Paint;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix3d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.jetbrains.annotations.Nullable;

/**
 * Draws the open site in the world: its box, the planned blocks as see-through ghosts with their real
 * textures wherever something else stands now, outlines on kept blocks, and the brush while
 * painting. On an assembled Sable ship everything is drawn where the ship is now. The cells drawn
 * are chosen every few ticks from the live world, nearest first and capped, never every frame.
 */
public final class SiteGhosts {
    /** Ghost blocks drawn at once, nearest first. */
    static final int MAX_GHOSTS = 1024;
    static final int MAX_KEPT = 1024;
    private static final float GHOST_ALPHA = 0.55F;
    private static final float[] BOX = {1F, 0.85F, 0.3F};
    private static final float[] KEPT = {0.3F, 0.9F, 1F};
    private static final float[] BRUSH = {1F, 1F, 1F};

    private record Ghost(int dx, int dy, int dz, BlockState state) {}

    private static List<Ghost> ghosts = List.of();
    private static List<int[]> kept = List.of();
    private static SiteBox box;
    private static String frame;
    private static int hidden;
    private static long frames;
    private static boolean shipUnavailable;
    private static ByteBufferBuilder allocation;
    private static MultiBufferSource.BufferSource buffers;

    private SiteGhosts() {}

    /** Ghosts the cap left out on the last refresh. */
    public static int hidden() { return hidden; }

    /** Ghosts waiting to be drawn, nearest first, after the cap. */
    public static int shown() { return ghosts.size(); }

    /** Frames that drew the site so far; tells a smoke test the world pass ran. */
    public static long frames() { return frames; }

    /** True when the open site is on a ship that can't be drawn now. */
    public static boolean shipUnavailable() { return shipUnavailable; }

    /** Chooses what to draw from the layout and the live world. */
    static void refresh(ClientLevel level, SiteLayout layout) {
        SitePlan plan = layout.plan();
        box = plan.box();
        frame = plan.frame();
        var game = Minecraft.getInstance();
        Vector3d viewer = local(level, game.player == null ? Vec3.ZERO : game.player.position());
        var wanted = new ArrayList<Ghost>();
        var keptCells = new ArrayList<int[]>();
        for (int i = 0; i < box.volume(); i++) {
            int x = box.x(i), y = box.y(i), z = box.z(i);
            if (layout.action(i) == SiteLayout.Action.KEEP) {
                keptCells.add(new int[] {x - box.minX(), y - box.minY(), z - box.minZ()});
                continue;
            }
            Entry block = layout.block(i);
            if (block == null) continue;
            String now = SiteWorld.idAt(level, x, y, z);
            if (now == null || now.equals(block.block())) continue;
            BlockState state = state(block.block());
            if (state != null) wanted.add(new Ghost(x - box.minX(), y - box.minY(), z - box.minZ(), state));
        }
        wanted.sort(Comparator.comparingDouble(g -> distance(viewer, g.dx(), g.dy(), g.dz())));
        keptCells.sort(Comparator.comparingDouble(c -> distance(viewer, c[0], c[1], c[2])));
        hidden = Math.max(0, wanted.size() - MAX_GHOSTS);
        ghosts = List.copyOf(wanted.subList(0, Math.min(MAX_GHOSTS, wanted.size())));
        kept = List.copyOf(keptCells.subList(0, Math.min(MAX_KEPT, keptCells.size())));
    }

    private static double distance(Vector3d viewer, int dx, int dy, int dz) {
        double x = dx + 0.5 - viewer.x, y = dy + 0.5 - viewer.y, z = dz + 0.5 - viewer.z;
        return x * x + y * y + z * z;
    }

    /** A world position in the box's own coordinates, counted from its low corner. */
    private static Vector3d local(ClientLevel level, Vec3 world) {
        double[] basis = SiteWorld.ship(frame) ? SableSiteFrames.basis(level, box.minX(), box.minY(), box.minZ()) : null;
        if (basis == null) return new Vector3d(world.x - box.minX(), world.y - box.minY(), world.z - box.minZ());
        var axes = new Matrix3d(basis[3], basis[4], basis[5], basis[6], basis[7], basis[8], basis[9], basis[10], basis[11]);
        if (Math.abs(axes.determinant()) < 1e-9) return new Vector3d(0, 0, 0);
        return axes.invert().transform(new Vector3d(world.x - basis[0], world.y - basis[1], world.z - basis[2]));
    }

    private static @Nullable BlockState state(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null || !BuiltInRegistries.BLOCK.containsKey(key)) return null;
        return BuiltInRegistries.BLOCK.get(key).defaultBlockState();
    }

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        var game = Minecraft.getInstance();
        SitePlan plan = SiteSession.plan();
        boolean showing = SiteTools.ghosts() || SiteTools.active();
        if (game.level == null || plan == null || !showing || !plan.box().equals(box)) return;
        if (!SiteWorld.ship(plan.frame()) && !plan.frame().equals("world:" + game.level.dimension().location())) return;
        Matrix4f frameMatrix = frameMatrix(game.level, event.getCamera().getPosition());
        shipUnavailable = frameMatrix == null;
        if (frameMatrix == null) return;
        if (allocation == null) {
            allocation = new ByteBufferBuilder(1 << 18);
            buffers = MultiBufferSource.immediate(allocation);
        }
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        try {
            pose.mulPose(frameMatrix);
            drawGhosts(game, pose);
            VertexConsumer lines = buffers.getBuffer(RenderType.lines());
            LevelRenderer.renderLineBox(pose, lines, 0, 0, 0, box.sizeX(), box.sizeY(), box.sizeZ(), BOX[0], BOX[1], BOX[2], 0.9F);
            for (int[] cell : kept) {
                LevelRenderer.renderLineBox(pose, lines, cell[0] + 0.02, cell[1] + 0.02, cell[2] + 0.02, cell[0] + 0.98,
                        cell[1] + 0.98, cell[2] + 0.98, KEPT[0], KEPT[1], KEPT[2], 0.8F);
            }
            drawBrush(game, pose, lines, plan);
            buffers.endBatch(RenderType.lines());
            frames++;
        } finally {
            pose.popPose();
        }
    }

    /** Camera-relative transform from the box's own coordinates to where it is drawn; null when a ship can't be placed. */
    private static @Nullable Matrix4f frameMatrix(ClientLevel level, Vec3 camera) {
        if (!SiteWorld.ship(frame)) {
            return new Matrix4f().translation((float) (box.minX() - camera.x), (float) (box.minY() - camera.y),
                    (float) (box.minZ() - camera.z));
        }
        double[] b = SableSiteFrames.basis(level, box.minX(), box.minY(), box.minZ());
        if (b == null) return null;
        return new Matrix4f((float) b[3], (float) b[4], (float) b[5], 0, (float) b[6], (float) b[7], (float) b[8], 0,
                (float) b[9], (float) b[10], (float) b[11], 0, (float) (b[0] - camera.x), (float) (b[1] - camera.y),
                (float) (b[2] - camera.z), 1);
    }

    private static void drawGhosts(Minecraft game, PoseStack pose) {
        if (ghosts.isEmpty()) return;
        var dispatcher = game.getBlockRenderer();
        RenderType type = Sheets.translucentCullBlockSheet();
        MultiBufferSource faded = requested -> new Faded(buffers.getBuffer(type), GHOST_ALPHA);
        for (Ghost ghost : ghosts) {
            pose.pushPose();
            // A hair larger than a block, so a ghost over a standing block shows on top instead of flickering.
            pose.translate(ghost.dx() - 0.003, ghost.dy() - 0.003, ghost.dz() - 0.003);
            pose.scale(1.006F, 1.006F, 1.006F);
            try {
                dispatcher.renderSingleBlock(ghost.state(), pose, faded, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                        ModelData.EMPTY, type);
            } catch (RuntimeException failure) {
                // A modded block that can't be drawn on its own is skipped, not fatal.
            }
            pose.popPose();
        }
        buffers.endBatch(type);
    }

    private static void drawBrush(Minecraft game, PoseStack pose, VertexConsumer lines, SitePlan plan) {
        if (SiteTools.tool() != SiteTools.Tool.PAINT && SiteTools.tool() != SiteTools.Tool.KEEP) return;
        if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;
        BlockPos pos = SiteTools.tool() == SiteTools.Tool.PAINT && net.minecraft.client.gui.screens.Screen.hasShiftDown()
                ? hit.getBlockPos().relative(hit.getDirection()) : hit.getBlockPos();
        if (!box.contains(pos.getX(), pos.getY(), pos.getZ())) return;
        Paint paint = SiteTools.brush().paint();
        float[] color = paint == null ? new float[] {1F, 0.4F, 0.4F} : BRUSH;
        int dx = pos.getX() - box.minX(), dy = pos.getY() - box.minY(), dz = pos.getZ() - box.minZ();
        LevelRenderer.renderLineBox(pose, lines, dx - 0.01, dy - 0.01, dz - 0.01, dx + 1.01, dy + 1.01, dz + 1.01,
                color[0], color[1], color[2], 1F);
    }

    static void reset() {
        ghosts = List.of();
        kept = List.of();
        box = null;
        frame = null;
        hidden = 0;
    }

    /** Passes vertices through with their alpha scaled, so solid block models draw see-through. */
    private record Faded(VertexConsumer inner, float alpha) implements VertexConsumer {
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            inner.addVertex(x, y, z);
            return this;
        }

        @Override public VertexConsumer setColor(int red, int green, int blue, int a) {
            inner.setColor(red, green, blue, Math.round(a * alpha));
            return this;
        }

        @Override public VertexConsumer setUv(float u, float v) {
            inner.setUv(u, v);
            return this;
        }

        @Override public VertexConsumer setUv1(int u, int v) {
            inner.setUv1(u, v);
            return this;
        }

        @Override public VertexConsumer setUv2(int u, int v) {
            inner.setUv2(u, v);
            return this;
        }

        @Override public VertexConsumer setNormal(float x, float y, float z) {
            inner.setNormal(x, y, z);
            return this;
        }
    }
}
