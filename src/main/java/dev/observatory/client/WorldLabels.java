package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToIntFunction;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Short names floating beside overlay markers, so a box in the world says what it is. Overlays
 * queue labels while they draw a frame; {@link #flush} then draws the nearest ones facing the
 * camera and empties the queue. Client render thread only.
 */
final class WorldLabels {
    /** Beyond this many blocks a label is too small to read and only adds clutter. */
    static final double RANGE = 40;
    static final int MAX_SHOWN = 32;
    /** Two labels with the same text this close together say one thing, so only the nearer is drawn. */
    private static final double SAME_REACH = 1.5;
    /** Font pixels a label's plate takes up: a line of text and its border. */
    private static final float LINE_PIXELS = 11;
    private static final float SIDE_PIXELS = 3;
    private static final float BASE_SCALE = 0.025F;
    /** Blocks the text is drawn nearer the camera than its plate, enough to win the depth test at range. */
    private static final float TEXT_LIFT = 0.03F;
    private static final List<Label> queued = new ArrayList<>();

    /** @param seeThrough also draw a faint copy that blocks in front do not hide */
    record Label(double x, double y, double z, String text, int rgb, boolean seeThrough) {}

    private WorldLabels() {}

    static void add(double x, double y, double z, String text, int rgb, boolean seeThrough) {
        if (!text.isBlank()) queued.add(new Label(x, y, z, text, rgb, seeThrough));
    }

    static void clear() { queued.clear(); }

    /** A label to draw: where its text starts, moved up the screen when it would cover a nearer one. */
    record Placed(Label label, double x, double y, double z, float size) {}

    /** Where a placed label sits on screen, in units of distance across per distance ahead. */
    private record Plate(float left, float right, float bottom, float top) {
        boolean covers(Plate other) {
            return left < other.right && other.left < right && bottom < other.top && other.bottom < top;
        }
    }

    /**
     * The labels to draw from {@code labels}: those ahead of the camera and in range, nearest first,
     * at most {@link #MAX_SHOWN}. A label that would cover a nearer one on screen is moved up the
     * screen until it is clear, and a repeat of a nearer label's text at about the same spot is left out.
     *
     * @param orientation the camera's rotation, as the renderer reports it
     * @param width a text's width in font pixels
     */
    static List<Placed> arrange(List<Label> labels, Vec3 camera, Quaternionf orientation, ToIntFunction<String> width) {
        var near = new ArrayList<Label>();
        for (Label label : labels) {
            if (camera.distanceToSqr(label.x(), label.y(), label.z()) <= RANGE * RANGE) near.add(label);
        }
        near.sort(Comparator.comparingDouble(label -> camera.distanceToSqr(label.x(), label.y(), label.z())));
        Quaternionf toView = new Quaternionf(orientation).conjugate();
        Vector3f up = orientation.transform(new Vector3f(0, 1, 0));
        var placed = new ArrayList<Placed>();
        var plates = new ArrayList<Plate>();
        for (Label label : near) {
            if (placed.size() >= MAX_SHOWN) break;
            Vector3f view = toView.transform(new Vector3f((float) (label.x() - camera.x), (float) (label.y() - camera.y),
                    (float) (label.z() - camera.z)));
            float ahead = -view.z;
            if (ahead < 0.1F || repeats(label, placed)) continue;
            float size = scale(view.length());
            float across = view.x / ahead, half = (width.applyAsInt(label.text()) / 2F + SIDE_PIXELS) * size / ahead;
            float height = LINE_PIXELS * size / ahead, top = view.y / ahead;
            Plate plate = new Plate(across - half, across + half, top - height, top);
            // Each move is upward past one plate, so this ends within one pass per placed label.
            for (int pass = 0; pass <= plates.size(); pass++) {
                Plate covered = null;
                for (Plate other : plates) {
                    if (plate.covers(other)) { covered = other; break; }
                }
                if (covered == null) break;
                float raised = covered.top + height * 1.01F;
                plate = new Plate(plate.left, plate.right, raised - height, raised);
            }
            float lift = (plate.top - top) * ahead;
            plates.add(plate);
            placed.add(new Placed(label, label.x() + up.x * lift, label.y() + up.y * lift, label.z() + up.z * lift, size));
        }
        return placed;
    }

    private static boolean repeats(Label label, List<Placed> placed) {
        for (Placed other : placed) {
            Label first = other.label();
            if (first.text().equals(label.text()) && Math.abs(first.x() - label.x()) < SAME_REACH
                    && Math.abs(first.y() - label.y()) < SAME_REACH && Math.abs(first.z() - label.z()) < SAME_REACH) return true;
        }
        return false;
    }

    /** Text size at {@code distance} blocks: the same size on screen from close up out to mid range, shrinking beyond. */
    static float scale(double distance) {
        return BASE_SCALE * (float) Math.clamp(distance / 7.0, 0.3, 3.0);
    }

    static void flush(PoseStack pose, Vec3 camera, Quaternionf orientation, MultiBufferSource buffers, Font font, float alpha) {
        if (queued.isEmpty()) return;
        List<Placed> shown = arrange(queued, camera, orientation, font::width);
        queued.clear();
        int textAlpha = Math.round(Math.clamp(0.35F + alpha * 0.65F, 0F, 1F) * 255);
        int background = Math.round(textAlpha * 0.55F) << 24;
        for (Placed spot : shown) {
            Label label = spot.label();
            float size = spot.size();
            pose.pushPose();
            pose.translate(spot.x() - camera.x, spot.y() - camera.y, spot.z() - camera.z);
            pose.mulPose(orientation);
            pose.scale(size, -size, size);
            Matrix4f matrix = pose.last().pose();
            float x = -font.width(label.text()) / 2F;
            int rgb = readable(label.rgb());
            int color = textAlpha << 24 | rgb;
            // The plate Font draws sits slightly in front of its own text, so the plate and the readable
            // text are separate passes: plate first (its glyphs too faint to pass the text shader's
            // cutout, or see-through as vanilla name tags do), then the text lifted clear of it.
            if (label.seeThrough()) {
                font.drawInBatch(label.text(), x, 0, 0x50000000 | rgb, false, matrix, buffers,
                        Font.DisplayMode.SEE_THROUGH, background, LightTexture.FULL_BRIGHT);
            } else {
                font.drawInBatch(label.text(), x, 0, 0x04000000 | rgb, false, matrix, buffers,
                        Font.DisplayMode.NORMAL, background, LightTexture.FULL_BRIGHT);
            }
            pose.translate(0, 0, TEXT_LIFT / size);
            font.drawInBatch(label.text(), x, 0, color, false, pose.last().pose(), buffers,
                    Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
            pose.popPose();
        }
    }

    /** An overlay colour lightened halfway to white, so text in it reads on the dark plate. */
    static int readable(int rgb) {
        int red = (rgb >> 16 & 0xFF) + 255 >> 1, green = (rgb >> 8 & 0xFF) + 255 >> 1, blue = (rgb & 0xFF) + 255 >> 1;
        return red << 16 | green << 8 | blue;
    }
}
