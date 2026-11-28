package dev.observatory.client;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.Tile;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.RouteHistory;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.FastColor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** Renders only server-supplied observations; no world queries or navigation probes. */
public final class OverlayRenderer {
    static final int ROUTE_COLOR = 0xF2F6FF;
    private static final float[] RECORDED_COLOR = {0.95F, 0.96F, 1.0F};
    private static final double ROUTE_HEIGHT = 0.24;
    private static final float[] SELECTED_COLOR = {1F, 0.85F, 0.25F};
    private static final float[] REACHABLE_COLOR = {0.15F, 0.95F, 0.6F};
    private static final float[] GATE_ACCESS_COLOR = {0.1F, 0.85F, 1F};
    private static final float[] TARGET_COLOR = {1F, 0.4F, 0.85F};
    private static final float[] BLOCKED_COLOR = {1F, 0.3F, 0.25F};
    private static final float[] UNKNOWN_COLOR = {1F, 0.75F, 0.2F};
    private static final float[] HOME_COLOR = {0.3F, 0.6F, 1F};
    private static final float[] WORK_COLOR = {1F, 0.65F, 0.2F};
    private static final float[] MEETING_COLOR = {0.9F, 0.35F, 1F};
    private static final float[] FREE_POI_COLOR = {0.25F, 0.9F, 0.95F};
    private static final float[] RESERVED_POI_COLOR = {0.85F, 0.45F, 0.95F};
    private static final float[] CURTAIN_COLOR = {0.35F, 0.65F, 1F};
    private static final int UNKNOWN_WORLD = 0xF4B14C;
    private static final int BLOCK_LIGHT_DARK = 0x6244AF;
    private static final int BLOCK_LIGHT_BRIGHT = 0xFFE47B;
    private static final int SKY_LIGHT_DARK = 0x335386;
    private static final int SKY_LIGHT_BRIGHT = 0xADEAFB;
    private static ByteBufferBuilder allocation;
    private static MultiBufferSource.BufferSource buffers;

    private OverlayRenderer() {}

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || !ClientState.enabled) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;
        String dimension = minecraft.level.dimension().location().toString();
        Snapshot snapshot = ClientState.snapshot();
        boolean live = ClientState.isFresh() && dimension.equals(snapshot.dimension());
        RouteHistory route = ClientState.routeHistory();
        boolean recorded = ClientState.routeTrace && dimension.equals(route.dimension()) && !route.samples().isEmpty();
        if (!live && !recorded) return;

        // Keep a private buffer: ending our batch must not flush another mod's geometry.
        if (allocation == null) {
            allocation = new ByteBufferBuilder(262_144);
            buffers = MultiBufferSource.immediate(allocation);
        }
        PoseStack pose = event.getPoseStack();
        Vec3 camera = event.getCamera().getPosition();
        float alpha = Math.clamp(ClientState.opacity, 0.1F, 1.0F);

        // Coordinates are made camera-relative in double precision before conversion
        // to vertices, so overlays also remain usable far from the world origin.
        pose.pushPose();
        try {
            WorldOverlay world = snapshot.world();
            if (live && world != null && world.layer() != WorldLayer.NONE && world.layer() == ClientState.worldLayer
                    && !ClientState.worldScanPending()) {
                drawWorld(pose, camera, world, alpha);
            }
            VertexConsumer lines = buffers.getBuffer(RenderType.lines());
            if (recorded) drawRecordedRoute(pose, lines, camera, route.samples(), alpha);
            if (!live) return;
            for (MobView mob : snapshot.mobs()) {
                if (!ClientState.visible(mob.id())) continue;
                boolean selected = mob.id().equals(ClientState.selected());
                float[] color = selected ? SELECTED_COLOR : entityColor(mob.id());
                if (ClientState.paths) drawPath(pose, lines, camera, mob, color, alpha);
                if (selected && ClientState.intents && mob.target() != null) {
                    drawTarget(pose, lines, camera, mob.position(), mob.target(), alpha);
                }
                if (ClientState.destinations) {
                    for (Destination destination : mob.destinations()) {
                        if (!snapshot.dimension().equals(destination.dimension())) continue;
                        float[] destinationColor = destinationColor(destination.kind());
                        Point end = new Point(destination.x() + 0.5, destination.y() + 0.6,
                                destination.z() + 0.5);
                        line(pose, lines, camera, above(mob.position(), 1), end,
                                destinationColor, alpha * (selected ? 1F : 0.55F));
                        box(pose, lines, camera,
                                new AABB(destination.x() + 0.08, destination.y() + 0.08,
                                        destination.z() + 0.08, destination.x() + 0.92,
                                        destination.y() + 0.92, destination.z() + 0.92),
                                destinationColor, alpha);
                    }
                }
                if (selected) {
                    Entity entity = minecraft.level.getEntity(mob.entityId());
                    if (entity != null && entity.getUUID().equals(mob.id())) {
                        box(pose, lines, camera, entity.getBoundingBox().inflate(0.06), color, alpha);
                    }
                }
            }

            if (ClientState.pois) {
                for (var poi : snapshot.pois()) {
                    float[] color = poi.freeTickets() > 0 ? FREE_POI_COLOR : RESERVED_POI_COLOR;
                    box(pose, lines, camera,
                            new AABB(poi.x() + 0.12, poi.y() + 0.12, poi.z() + 0.12,
                                    poi.x() + 0.88, poi.y() + 0.88, poi.z() + 0.88),
                            color, alpha * 0.8F);
                }
            }

            AreaScan scan = snapshot.scan();
            if (scan != null && scan.mob().equals(ClientState.selected())) {
                if (ClientState.terrain) drawTerrain(pose, lines, camera, scan, alpha);
                if (ClientState.curtains) drawCurtains(pose, lines, camera, scan, alpha,
                        minecraft.level.getMaxBuildHeight());
            }
        } finally {
            pose.popPose();
            // RenderType owns its shader/depth/blend state and restores it after
            // drawing. No raw GL state is changed by this renderer.
            buffers.endBatch(RenderType.lines());
        }
    }

    private static void drawTarget(PoseStack pose, VertexConsumer lines, Vec3 camera,
            Point position, Point target, float alpha) {
        Vec3 start = new Vec3(position.x(), position.y() + 0.45, position.z());
        Vec3 end = new Vec3(target.x(), target.y() + 0.35, target.z());
        int dashes = Math.clamp((int) Math.ceil(start.distanceTo(end)), 1, 48);
        for (int i = 0; i < dashes; i++) {
            Vec3 a = start.lerp(end, (double) i / dashes);
            Vec3 b = start.lerp(end, (i + 0.55) / dashes);
            line(pose, lines, camera, a.x, a.y, a.z, b.x, b.y, b.z, TARGET_COLOR, alpha * 0.8F);
        }
        box(pose, lines, camera, AABB.ofSize(end, 0.5, 0.5, 0.5), TARGET_COLOR, alpha);
    }

    /** Release the native vertex allocation on client disconnect or shutdown. */
    public static void reset() {
        buffers = null;
        if (allocation != null) {
            allocation.close();
            allocation = null;
        }
    }

    private static void drawPath(PoseStack pose, VertexConsumer lines, Vec3 camera,
            MobView mob, float[] color, float alpha) {
        List<Point> path = mob.path();
        for (int i = 1; i < path.size(); i++) {
            float segmentAlpha = i < mob.pathIndex() ? alpha * 0.2F : alpha;
            Point from = path.get(i - 1);
            Point to = path.get(i);
            line(pose, lines, camera, from.x(), from.y() + 0.12, from.z(),
                    to.x(), to.y() + 0.12, to.z(), color, segmentAlpha);
        }
        if (!path.isEmpty()) {
            int next = Math.clamp(mob.pathIndex(), 0, path.size() - 1);
            line(pose, lines, camera, above(mob.position(), 0.15), above(path.get(next), 0.12),
                    color, alpha);
            Point end = path.getLast();
            box(pose, lines, camera,
                    new AABB(end.x() - 0.16, end.y() + 0.02, end.z() - 0.16,
                            end.x() + 0.16, end.y() + 0.34, end.z() + 0.16), color, alpha);
        }
    }

    private static void drawRecordedRoute(PoseStack pose, VertexConsumer lines, Vec3 camera,
            List<RouteHistory.Sample> samples, float alpha) {
        int last = samples.size() - 1;
        int playback = ClientState.routePlaybackIndex < 0 ? last : Math.min(ClientState.routePlaybackIndex, last);
        Point previous = null;
        for (int i = 0; i <= last; i++) {
            RouteHistory.Sample sample = samples.get(i);
            Point position = sample.position();
            float segmentAlpha = alpha * (i <= playback ? 1F : 0.28F);
            if (previous != null && sample.connectedToPrevious()) {
                line(pose, lines, camera, previous.x(), previous.y() + ROUTE_HEIGHT, previous.z(),
                        position.x(), position.y() + ROUTE_HEIGHT, position.z(), RECORDED_COLOR, segmentAlpha);
            } else if (i != playback) {
                box(pose, lines, camera, sampleMarker(position, 0.16), RECORDED_COLOR, segmentAlpha * 0.8F);
            }
            previous = position;
        }
        box(pose, lines, camera, sampleMarker(samples.get(playback).position(), 0.34), RECORDED_COLOR, alpha);
    }

    private static AABB sampleMarker(Point point, double size) {
        return AABB.ofSize(new Vec3(point.x(), point.y() + ROUTE_HEIGHT, point.z()), size, size, size);
    }

    private static void drawTerrain(PoseStack pose, VertexConsumer lines, Vec3 camera,
            AreaScan scan, float alpha) {
        for (Tile tile : scan.tiles()) {
            float[] color = switch (tile.status()) {
                case 0 -> REACHABLE_COLOR;
                case 1 -> BLOCKED_COLOR;
                case 3 -> GATE_ACCESS_COLOR;
                default -> UNKNOWN_COLOR;
            };
            double x = tile.x() + 0.04;
            double y = tile.y() + 0.035;
            double z = tile.z() + 0.04;
            line(pose, lines, camera, x, y, z, x + 0.92, y, z, color, alpha * 0.65F);
            line(pose, lines, camera, x + 0.92, y, z, x + 0.92, y, z + 0.92, color, alpha * 0.65F);
            line(pose, lines, camera, x + 0.92, y, z + 0.92, x, y, z + 0.92, color, alpha * 0.65F);
            line(pose, lines, camera, x, y, z + 0.92, x, y, z, color, alpha * 0.65F);
        }
    }

    private static void drawWorld(PoseStack pose, Vec3 camera, WorldOverlay world, float alpha) {
        if (world.tiles().isEmpty()) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        boolean chunks = world.layer().chunkTiles();
        double size = chunks ? 16.0 : 1.0;
        double padding = chunks ? 0.15 : 0.033;
        try {
            for (WorldTile tile : world.tiles()) {
                int rgb = worldColor(world.layer(), tile.value());
                boolean subdued = chunks || (world.layer() == WorldLayer.HOSTILE_SPAWN && tile.value() == 1);
                int argb = FastColor.ARGB32.color(Math.round(alpha * (subdued ? 90 : 158)), rgb);
                float x0 = (float) (tile.x() + padding - camera.x);
                float z0 = (float) (tile.z() + padding - camera.z);
                float x1 = (float) (tile.x() + size - padding - camera.x);
                float z1 = (float) (tile.z() + size - padding - camera.z);
                float y = (float) (tile.y() + 0.018 - camera.y);
                quads.addVertex(pose.last(), x0, y, z0).setColor(argb);
                quads.addVertex(pose.last(), x0, y, z1).setColor(argb);
                quads.addVertex(pose.last(), x1, y, z1).setColor(argb);
                quads.addVertex(pose.last(), x1, y, z0).setColor(argb);
            }
        } finally {
            buffers.endBatch(renderType);
        }
    }

    static int worldColor(WorldLayer layer, int value) {
        return switch (layer) {
            case HOSTILE_SPAWN -> switch (value) {
                case 1 -> 0x79869A;
                case 2 -> 0x63D2EC;
                case 3 -> 0xF76C63;
                case 4 -> 0xBB97FC;
                default -> UNKNOWN_WORLD;
            };
            case BLOCK_LIGHT -> value < 0 || value > 15 ? 0xB9C2CF
                    : FastColor.ARGB32.lerp(value / 15F, BLOCK_LIGHT_DARK, BLOCK_LIGHT_BRIGHT);
            case SKY_LIGHT -> value < 0 || value > 15 ? 0xB9C2CF
                    : FastColor.ARGB32.lerp(value / 15F, SKY_LIGHT_DARK, SKY_LIGHT_BRIGHT);
            case CHUNKS -> switch (value) {
                case 1 -> 0x67A2FA;
                case 2 -> 0x5EDBE6;
                case 3 -> 0x64DE8D;
                default -> UNKNOWN_WORLD;
            };
            case SLIME_CHUNKS -> switch (value) {
                case 1 -> 0x8597A9;
                case 2 -> 0x9DF266;
                default -> UNKNOWN_WORLD;
            };
            case NONE -> UNKNOWN_WORLD;
        };
    }

    private static void drawCurtains(PoseStack pose, VertexConsumer lines, Vec3 camera,
            AreaScan scan, float alpha, int maxBuildHeight) {
        if (scan.tiles().isEmpty()) return;
        // The collector searches a horizontal disk and a limited Y interval.
        // This is the search envelope, never a claimed maximum wander border.
        Point origin = scan.origin();
        double centerX = Math.floor(origin.x()) + 0.5;
        double centerZ = Math.floor(origin.z()) + 0.5;
        double radius = scan.radius() + 0.5;
        double bottom = origin.y() - scan.radius();
        double ceiling = Math.min(maxBuildHeight, origin.y() + scan.radius() + 1);
        float[] color = CURTAIN_COLOR;
        for (int segment = 0; segment < 64; segment++) {
            double a = segment * Math.PI * 2 / 64;
            double b = (segment + 1) * Math.PI * 2 / 64;
            double ax = centerX + Math.cos(a) * radius;
            double az = centerZ + Math.sin(a) * radius;
            double bx = centerX + Math.cos(b) * radius;
            double bz = centerZ + Math.sin(b) * radius;
            line(pose, lines, camera, new Point(ax, bottom, az), new Point(bx, bottom, bz),
                    color, alpha * 0.5F);
            line(pose, lines, camera, new Point(ax, ceiling, az), new Point(bx, ceiling, bz),
                    color, alpha * 0.65F);
            if (segment % 4 == 0) {
                line(pose, lines, camera, new Point(ax, bottom, az), new Point(ax, ceiling, az),
                        color, alpha * 0.3F);
            }
        }
    }

    private static void box(PoseStack pose, VertexConsumer lines, Vec3 camera,
            AABB box, float[] color, float alpha) {
        LevelRenderer.renderLineBox(pose, lines, box.move(-camera.x, -camera.y, -camera.z),
                color[0], color[1], color[2], alpha);
    }

    private static void line(PoseStack pose, VertexConsumer lines, Vec3 camera,
            Point a, Point b, float[] color, float alpha) {
        line(pose, lines, camera, a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), color, alpha);
    }

    private static void line(PoseStack pose, VertexConsumer lines, Vec3 camera,
            double ax, double ay, double az, double bx, double by, double bz, float[] color, float alpha) {
        double dx = bx - ax;
        double dy = by - ay;
        double dz = bz - az;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 0.00001 || !Double.isFinite(length)) return;
        float nx = (float) (dx / length);
        float ny = (float) (dy / length);
        float nz = (float) (dz / length);
        lines.addVertex(pose.last(), (float) (ax - camera.x),
                (float) (ay - camera.y), (float) (az - camera.z))
                .setColor(color[0], color[1], color[2], alpha).setNormal(pose.last(), nx, ny, nz);
        lines.addVertex(pose.last(), (float) (bx - camera.x),
                (float) (by - camera.y), (float) (bz - camera.z))
                .setColor(color[0], color[1], color[2], alpha).setNormal(pose.last(), nx, ny, nz);
    }

    private static Point above(Point point, double height) {
        return new Point(point.x(), point.y() + height, point.z());
    }

    private static float[] destinationColor(String kind) {
        String lower = kind.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("home") || lower.contains("bed")) return HOME_COLOR;
        if (lower.contains("job") || lower.contains("work")) return WORK_COLOR;
        return MEETING_COLOR;
    }

    private static float[] entityColor(UUID id) {
        int hash = id.hashCode();
        return new float[] {0.45F + (hash & 255) / 510F,
                0.45F + ((hash >>> 8) & 255) / 510F,
                0.45F + ((hash >>> 16) & 255) / 510F};
    }
}
