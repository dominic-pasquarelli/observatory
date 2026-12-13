package dev.observatory.client;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.BellView;
import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.Tile;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import dev.observatory.model.RouteHistory;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.FastColor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** Renders observation snapshots without probing navigation or changing entity state. */
public final class OverlayRenderer {
    static final int ROUTE_COLOR = 0xF2F6FF;
    static final int VISITS_LOW_COLOR = 0x7976D9;
    static final int VISITS_HIGH_COLOR = 0xFFD278;
    static final int GOLEM_BOUNDS_COLOR = 0xFCE2A0;
    static final int STRUCTURE_COLOR = 0x69E5DD;
    static final int PIECE_COLOR = 0xF1A16A;
    static final int ALLAY_SOURCE_COLOR = 0xF0A4F8;
    static final int SPAWNER_ATTEMPT_COLOR = 0xF1BC72;
    static final int SPAWNER_ACTIVATION_COLOR = 0xCEA4F3;
    static final int ENCLOSURE_BORDER_COLOR = 0x85F3C8;
    static final int PAIR_HIGHLIGHT_COLOR = 0xFFB6F2;
    static final int ENCLOSURE_LOCATE_COLOR = 0xFFE178;
    static final int MOVE_TARGET_COLOR = 0xFF66D9;
    static final int ATTACK_TARGET_COLOR = 0xFF7554;
    static final int SELECTED_PATH_COLOR = 0xFFD940;
    static final int HOME_COLOR_RGB = 0x4D99FF;
    static final int WORK_COLOR_RGB = 0xFFA633;
    static final int MEETING_COLOR_RGB = 0xE659FF;
    static final int FREE_POI_COLOR_RGB = 0x40E6F2;
    /** Slate rather than purple, so a claimed POI is not confused with a meeting assignment. */
    static final int CLAIMED_POI_COLOR_RGB = 0xB7C3D0;
    /** Bell gold, distinct from the violet meeting assignment that often marks the same block. */
    static final int BELL_COLOR = 0xF5C542;
    /** Unselected mobs' paths draw at this share of the opacity while a mob is selected. */
    private static final float UNSELECTED_PATH_ALPHA = 0.45F;
    private static final float[] RECORDED_COLOR = {0.95F, 0.96F, 1.0F};
    private static final float[] GOLEM_BOUNDS_EDGE = rgb(GOLEM_BOUNDS_COLOR);
    private static final float[] STRUCTURE_EDGE = rgb(STRUCTURE_COLOR);
    private static final float[] PIECE_EDGE = rgb(PIECE_COLOR);
    private static final float[] ALLAY_SOURCE_EDGE = rgb(ALLAY_SOURCE_COLOR);
    private static final float[] PAIR_HIGHLIGHT = rgb(PAIR_HIGHLIGHT_COLOR);
    private static final float[] ENCLOSURE_LOCATE = rgb(ENCLOSURE_LOCATE_COLOR);
    private static final float[] BELL_EDGE = rgb(BELL_COLOR);
    private static final double ROUTE_HEIGHT = 0.24;
    private static final float[] SELECTED_COLOR = rgb(SELECTED_PATH_COLOR);
    private static final float[] REACHABLE_COLOR = {0.15F, 0.95F, 0.6F};
    private static final float[] GATE_ACCESS_COLOR = {0.1F, 0.85F, 1F};
    private static final float[] MOVE_TARGET = rgb(MOVE_TARGET_COLOR);
    private static final float[] ATTACK_TARGET = rgb(ATTACK_TARGET_COLOR);
    private static final float[] BLOCKED_COLOR = {1F, 0.3F, 0.25F};
    private static final float[] UNKNOWN_COLOR = {1F, 0.75F, 0.2F};
    private static final float[] HOME_COLOR = rgb(HOME_COLOR_RGB);
    private static final float[] WORK_COLOR = rgb(WORK_COLOR_RGB);
    private static final float[] MEETING_COLOR = rgb(MEETING_COLOR_RGB);
    private static final float[] FREE_POI_COLOR = rgb(FREE_POI_COLOR_RGB);
    private static final float[] RESERVED_POI_COLOR = rgb(CLAIMED_POI_COLOR_RGB);
    static final int CURTAIN_COLOR_RGB = 0x59A6FF;
    private static final float[] CURTAIN_COLOR = rgb(CURTAIN_COLOR_RGB);
    private static final int UNKNOWN_WORLD = 0xF4B14C;
    private static final int BLOCK_LIGHT_DARK = 0x6244AF;
    private static final int BLOCK_LIGHT_BRIGHT = 0xFFE47B;
    private static final int SKY_LIGHT_DARK = 0x335386;
    private static final int SKY_LIGHT_BRIGHT = 0xADEAFB;
    /** The selected mob's markers are drawn again this faint, without a depth test, so they show through blocks. */
    private static final float SEE_THROUGH_ALPHA = 0.3F;
    private static final double LABEL_GAP = 0.3;
    private static ByteBufferBuilder allocation;
    private static final List<ByteBufferBuilder> lineAllocations = new ArrayList<>();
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
            // The three line styles fill side by side, so each keeps its own buffer; quads and text share one.
            var fixed = new Object2ObjectLinkedOpenHashMap<RenderType, ByteBufferBuilder>();
            for (RenderType type : List.of(OverlayRenderTypes.seeThrough(), RenderType.lines(), OverlayRenderTypes.emphasis())) {
                var lineAllocation = new ByteBufferBuilder(type.bufferSize());
                lineAllocations.add(lineAllocation);
                fixed.put(type, lineAllocation);
            }
            buffers = MultiBufferSource.immediateWithBuffers(fixed, allocation);
        }
        PoseStack pose = event.getPoseStack();
        Vec3 camera = event.getCamera().getPosition();
        float alpha = Math.clamp(ClientState.opacity, 0.1F, 1.0F);

        // Coordinates are made camera-relative in double precision before conversion
        // to vertices, so overlays also remain usable far from the world origin.
        pose.pushPose();
        try {
            boolean enclosureFocused = ClientState.enclosureFocused();
            WorldOverlay world = live && !enclosureFocused && !ClientState.worldScanPending() ? snapshot.world() : null;
            if (world != null && world.layer() != ClientState.worldLayer) world = null;
            Vec3 feet = minecraft.player == null ? null
                    : minecraft.player.getPosition(event.getPartialTick().getGameTimeDeltaPartialTick(false));
            if (world != null && world.layer() == WorldLayer.SPAWNER) drawSpawner(pose, camera, world, feet, alpha);
            else if (world != null) drawWorld(pose, camera, world, alpha);
            ApiaryData.View apiary = live && ApiaryClient.hasAnchor() ? snapshot.apiary() : null;
            if (!ApiaryOverlay.drawable(apiary)) apiary = null;
            if (apiary != null) drawApiaryMap(pose, camera, apiary, alpha);
            VillageData.View village = live && VillageClient.hasTarget() ? snapshot.village() : null;
            if (!VillageOverlay.drawable(village)) village = null;
            if (village != null) drawVillageMap(pose, camera, village, alpha);
            WanderData.View wander = live && WanderClient.mob() != null ? snapshot.wander() : null;
            if (!WanderOverlay.drawable(wander)) wander = null;
            if (wander != null) drawWanderTiles(pose, camera, wander, alpha);
            TeleportData.View teleport = live && TeleportClient.mob() != null ? snapshot.teleport() : null;
            if (!TeleportOverlay.drawable(teleport)) teleport = null;
            if (teleport != null) drawTeleportTiles(pose, camera, teleport, alpha);
            boolean showVisits = recorded && ClientState.routeHeatmap;
            if (showVisits) drawRouteHeatmap(pose, camera, route.visitHeatmap(ClientState.routePlaybackIndex), alpha);

            VertexConsumer lines = buffers.getBuffer(RenderType.lines());
            if (recorded) drawRecordedRoute(pose, lines, camera, route.samples(), !showVisits, alpha);
            if (!live) return;
            if (world != null && world.layer() == WorldLayer.SPAWNER) SpawnerOverlay.drawLines(pose, lines, camera, world, feet, alpha);
            else if (world != null) drawWorldBounds(pose, lines, camera, world, alpha);
            if (apiary != null) ApiaryOverlay.draw(pose, lines, camera, apiary, alpha);
            if (village != null) VillageOverlay.draw(pose, lines, camera, village, alpha);
            if (wander != null) WanderOverlay.draw(pose, lines, camera, wander, alpha);
            if (teleport != null) TeleportOverlay.draw(pose, lines, camera, teleport, alpha);
            float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            EnclosureView enclosure = snapshot.enclosure();
            if (enclosure != null && !ClientState.enclosurePending()) {
                if (enclosureFocused) EnclosureOverlay.draw(pose, lines, camera, enclosure, alpha);
                if (enclosure.status().enclosed()) {
                    drawEnclosureHighlights(pose, lines, camera, minecraft.level, enclosure, partialTick, alpha);
                }
            }
            boolean serverTools = ClientState.serverToolsAvailable();
            VertexConsumer emphasis = buffers.getBuffer(OverlayRenderTypes.emphasis());
            VertexConsumer seeThrough = buffers.getBuffer(OverlayRenderTypes.seeThrough());
            for (MobView mob : snapshot.mobs()) {
                if (!ClientState.visible(mob.id())) continue;
                boolean selected = mob.id().equals(ClientState.selected());
                // Snapshots arrive about once a second. Start lines where the client draws the mob now,
                // so they follow it instead of trailing behind and snapping on the next snapshot.
                Entity entity = trackedEntity(minecraft.level, mob);
                Vec3 rendered = entity == null ? null : entity.getPosition(partialTick);
                var marks = new MobMarks(mob, rendered == null ? mob.position() : new Point(rendered.x, rendered.y, rendered.z),
                        rendered == null ? null : entity.getBoundingBox().move(rendered.subtract(entity.position())),
                        selected, selected ? SELECTED_COLOR : entityColor(mob.id()), snapshot.dimension(), serverTools);
                if (selected) {
                    // The mob in focus: wider lines, a faint copy that shows through blocks, and names.
                    drawMob(pose, seeThrough, camera, marks, alpha * SEE_THROUGH_ALPHA);
                    drawMob(pose, emphasis, camera, marks, alpha);
                    if (ClientState.labels) labelMob(marks, entity);
                    if (ClientState.bellRange && mob.bell() != null) drawBellRange(pose, lines, camera, mob.bell(), alpha);
                } else {
                    drawMob(pose, lines, camera, marks, alpha);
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
            if (ClientState.labels) {
                WorldLabels.flush(pose, camera, event.getCamera().rotation(), buffers, minecraft.font, alpha);
            }
        } finally {
            WorldLabels.clear();
            pose.popPose();
            // RenderType owns its shader/depth/blend state and restores it after
            // drawing. No raw GL state is changed by this renderer. The see-through
            // copy goes first so the depth-tested lines draw over it.
            buffers.endBatch(OverlayRenderTypes.seeThrough());
            buffers.endBatch(RenderType.lines());
            buffers.endBatch(OverlayRenderTypes.emphasis());
            buffers.endBatch();
        }
    }

    /** What one observed mob's markers are drawn from; {@code bounds} is null when the client does not render the mob. */
    private record MobMarks(MobView mob, Point anchor, AABB bounds, boolean selected, float[] color, String dimension,
            boolean serverTools) {}

    /** One mob's path, targets, assignments and selection box, into whichever line style {@code lines} is. */
    private static void drawMob(PoseStack pose, VertexConsumer lines, Vec3 camera, MobMarks marks, float alpha) {
        MobView mob = marks.mob();
        boolean selected = marks.selected();
        if (ClientState.paths) {
            boolean dim = !selected && ClientState.selected() != null;
            drawPath(pose, lines, camera, mob, marks.anchor(), marks.color(), dim ? alpha * UNSELECTED_PATH_ALPHA : alpha);
        }
        float targetAlpha = selected ? alpha : alpha * 0.65F;
        if (marks.serverTools() && ClientState.intents && mob.target() != null) {
            drawMoveTarget(pose, lines, camera, marks.anchor(), mob.target(), mob.targetBlock(), targetAlpha);
        }
        if (marks.serverTools() && ClientState.attackTargets && mob.attackTarget() != null) {
            drawAttackTarget(pose, lines, camera, marks.anchor(), mob.attackTarget().position(), targetAlpha);
        }
        if (ClientState.destinations) {
            for (Destination destination : mob.destinations()) {
                if (!marks.dimension().equals(destination.dimension())) continue;
                float[] destinationColor = destinationColor(destination.kind());
                Point end = new Point(destination.x() + 0.5, destination.y() + 0.6, destination.z() + 0.5);
                line(pose, lines, camera, above(marks.anchor(), 1), end, destinationColor, alpha * (selected ? 1F : 0.55F));
                box(pose, lines, camera, new AABB(destination.x() + 0.08, destination.y() + 0.08, destination.z() + 0.08,
                        destination.x() + 0.92, destination.y() + 0.92, destination.z() + 0.92), destinationColor, alpha);
            }
        }
        if (selected && marks.bounds() != null) box(pose, lines, camera, marks.bounds().inflate(0.06), marks.color(), alpha);
    }

    /** Names the selected mob and each of its markers that is switched on. */
    private static void labelMob(MobMarks marks, Entity entity) {
        MobView mob = marks.mob();
        if (marks.bounds() != null) {
            // Clear of the vanilla name tag when the mob shows one.
            double lift = entity != null && entity.hasCustomName() ? 0.85 : 0.45;
            var center = marks.bounds().getCenter();
            WorldLabels.add(center.x, marks.bounds().maxY + lift, center.z, mob.name(), SELECTED_PATH_COLOR, true);
        }
        if (marks.serverTools() && ClientState.intents && mob.target() != null) {
            BlockPoint block = mob.targetBlock();
            if (block != null) WorldLabels.add(block.x() + 0.5, block.y() + 1 + LABEL_GAP, block.z() + 0.5, "Move target", MOVE_TARGET_COLOR, true);
            else WorldLabels.add(mob.target().x(), mob.target().y() + 0.6 + LABEL_GAP, mob.target().z(), "Move target", MOVE_TARGET_COLOR, true);
        }
        if (marks.serverTools() && ClientState.attackTargets && mob.attackTarget() != null) {
            Point target = mob.attackTarget().position();
            WorldLabels.add(target.x(), target.y() + 1.65 + LABEL_GAP, target.z(),
                    "Attack target: " + PanelText.targetName(mob.attackTarget()), ATTACK_TARGET_COLOR, true);
        }
        if (ClientState.destinations) {
            for (Destination destination : mob.destinations()) {
                if (!marks.dimension().equals(destination.dimension())) continue;
                WorldLabels.add(destination.x() + 0.5, destination.y() + 0.92 + LABEL_GAP, destination.z() + 0.5,
                        destinationName(destination.kind()), destinationRgb(destination.kind()), true);
            }
        }
        if (ClientState.paths && !mob.path().isEmpty()) {
            Point end = mob.path().getLast();
            WorldLabels.add(end.x(), end.y() + 0.34 + LABEL_GAP, end.z(), "Path end", SELECTED_PATH_COLOR, true);
        }
    }

    private static void drawMoveTarget(PoseStack pose, VertexConsumer lines, Vec3 camera,
            Point position, Point target, BlockPoint block, float alpha) {
        Vec3 start = new Vec3(position.x(), position.y() + 0.45, position.z());
        Vec3 end = new Vec3(target.x(), target.y() + 0.35, target.z());
        int dashes = Math.clamp((int) Math.ceil(start.distanceTo(end)), 1, 48);
        for (int i = 0; i < dashes; i++) {
            Vec3 a = start.lerp(end, (double) i / dashes);
            Vec3 b = start.lerp(end, (i + 0.55) / dashes);
            line(pose, lines, camera, a.x, a.y, a.z, b.x, b.y, b.z, MOVE_TARGET, alpha * 0.8F);
        }
        AABB bounds = block == null ? AABB.ofSize(end, 0.5, 0.5, 0.5)
                : new AABB(block.x() + 0.03, block.y() + 0.03, block.z() + 0.03,
                        block.x() + 0.97, block.y() + 0.97, block.z() + 0.97);
        box(pose, lines, camera, bounds, MOVE_TARGET, alpha);
    }

    private static void drawAttackTarget(PoseStack pose, VertexConsumer lines, Vec3 camera,
            Point position, Point target, float alpha) {
        Point end = above(target, 0.85);
        line(pose, lines, camera, above(position, 0.85), end, ATTACK_TARGET, alpha);
        box(pose, lines, camera, AABB.ofSize(new Vec3(end.x(), end.y(), end.z()), 0.70, 1.60, 0.70),
                ATTACK_TARGET, alpha);
    }

    /** Release the native vertex allocation on client disconnect or shutdown. */
    public static void reset() {
        buffers = null;
        EnclosureOverlay.reset();
        ApiaryOverlay.reset();
        VillageOverlay.reset();
        WanderOverlay.reset();
        TeleportOverlay.reset();
        WorldLabels.clear();
        SpawnerOverlay.reset();
        SpawnerClient.resetPlan();
        if (allocation != null) {
            allocation.close();
            allocation = null;
        }
        for (ByteBufferBuilder lineAllocation : lineAllocations) lineAllocation.close();
        lineAllocations.clear();
    }

    private static void drawEnclosureHighlights(PoseStack pose, VertexConsumer lines, Vec3 camera, ClientLevel level,
            EnclosureView enclosure, float partialTick, float alpha) {
        UUID locatedAnimal = ClientState.locatedEnclosureAnimal();
        for (var animal : enclosure.animals()) {
            boolean pair = ClientState.isPairHighlighted(animal.id());
            boolean located = animal.id().equals(locatedAnimal);
            if (!pair && !located) continue;
            Entity entity = level.getEntity(animal.entityId());
            if (entity == null || !entity.isAlive() || !entity.getUUID().equals(animal.id())) continue;
            var bounds = entity.getBoundingBox().move(entity.getPosition(partialTick).subtract(entity.position()));
            box(pose, lines, camera, bounds.inflate(0.10), located ? ENCLOSURE_LOCATE : PAIR_HIGHLIGHT, alpha);
            if (ClientState.labels) {
                WorldLabels.add(bounds.getCenter().x, bounds.maxY + (pair && located ? 1.45 : 0.95), bounds.getCenter().z,
                        animal.name(), located ? ENCLOSURE_LOCATE_COLOR : PAIR_HIGHLIGHT_COLOR, false);
            }

            // Camera-facing diamonds mark a pair. A downward triangle points out one located animal.
            Vec3 center = bounds.getCenter();
            double dx = camera.x - center.x, dz = camera.z - center.z;
            double distance = Math.hypot(dx, dz);
            double wingX = distance < 0.001 ? 0.24 : 0.24 * dz / distance;
            double wingZ = distance < 0.001 ? 0 : -0.24 * dx / distance;
            double y = bounds.maxY + 0.40;
            if (pair) {
                Point top = new Point(center.x, y + 0.24, center.z);
                Point right = new Point(center.x + wingX, y, center.z + wingZ);
                Point bottom = new Point(center.x, y - 0.24, center.z);
                Point left = new Point(center.x - wingX, y, center.z - wingZ);
                line(pose, lines, camera, top, right, PAIR_HIGHLIGHT, alpha);
                line(pose, lines, camera, right, bottom, PAIR_HIGHLIGHT, alpha);
                line(pose, lines, camera, bottom, left, PAIR_HIGHLIGHT, alpha);
                line(pose, lines, camera, left, top, PAIR_HIGHLIGHT, alpha);
                y += 0.48;
            }
            if (located) {
                Point left = new Point(center.x - wingX, y + 0.15, center.z - wingZ);
                Point right = new Point(center.x + wingX, y + 0.15, center.z + wingZ);
                Point bottom = new Point(center.x, y - 0.15, center.z);
                line(pose, lines, camera, left, right, ENCLOSURE_LOCATE, alpha);
                line(pose, lines, camera, right, bottom, ENCLOSURE_LOCATE, alpha);
                line(pose, lines, camera, bottom, left, ENCLOSURE_LOCATE, alpha);
            }
        }
    }

    /** The client's copy of an observed mob, only when the network ID still names the same entity. */
    private static Entity trackedEntity(ClientLevel level, MobView mob) {
        Entity entity = level.getEntity(mob.entityId());
        return entity != null && !entity.isRemoved() && entity.getUUID().equals(mob.id()) ? entity : null;
    }

    private static void drawPath(PoseStack pose, VertexConsumer lines, Vec3 camera,
            MobView mob, Point anchor, float[] color, float alpha) {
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
            line(pose, lines, camera, above(anchor, 0.15), above(path.get(next), 0.12),
                    color, alpha);
            Point end = path.getLast();
            box(pose, lines, camera,
                    new AABB(end.x() - 0.16, end.y() + 0.02, end.z() - 0.16,
                            end.x() + 0.16, end.y() + 0.34, end.z() + 0.16), color, alpha);
        }
    }

    private static void drawRecordedRoute(PoseStack pose, VertexConsumer lines, Vec3 camera,
            List<RouteHistory.Sample> samples, boolean trail, float alpha) {
        int last = samples.size() - 1;
        int playback = ClientState.routePlaybackIndex < 0 ? last : Math.min(ClientState.routePlaybackIndex, last);
        if (trail) {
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
        }
        box(pose, lines, camera, sampleMarker(samples.get(playback).position(), 0.34), RECORDED_COLOR, alpha);
    }

    private static void drawRouteHeatmap(PoseStack pose, Vec3 camera, RouteHistory.VisitHeatmap heatmap, float alpha) {
        if (heatmap.cells().isEmpty()) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            for (var cell : heatmap.cells()) {
                float intensity = (float) Math.sqrt((cell.samples() - 1F) / Math.max(1, heatmap.peakSamples() - 1));
                int rgb = FastColor.ARGB32.lerp(intensity, VISITS_LOW_COLOR, VISITS_HIGH_COLOR);
                int argb = FastColor.ARGB32.color(Math.round(alpha * (124 + 67 * intensity)), rgb);
                quad(pose, quads, camera, cell.x(), cell.highestY() + 0.048, cell.z(), 1.0, 0.09, argb);
            }
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawVillageMap(PoseStack pose, Vec3 camera, VillageData.View view, float alpha) {
        if (!VillageOverlay.hasMap(view)) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            VillageOverlay.drawMap(pose, quads, camera, view, alpha);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawWanderTiles(PoseStack pose, Vec3 camera, WanderData.View view, float alpha) {
        if (!WanderOverlay.hasTiles(view)) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            WanderOverlay.drawTiles(pose, quads, camera, view, alpha);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawTeleportTiles(PoseStack pose, Vec3 camera, TeleportData.View view, float alpha) {
        if (!TeleportOverlay.hasTiles(view)) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            TeleportOverlay.drawTiles(pose, quads, camera, view, alpha);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawApiaryMap(PoseStack pose, Vec3 camera, ApiaryData.View view, float alpha) {
        if (!ApiaryOverlay.hasMap(view)) return;
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            ApiaryOverlay.drawMap(pose, quads, camera, view, alpha);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawBellRange(PoseStack pose, VertexConsumer lines, Vec3 camera, BellView bell, float alpha) {
        drawRange(pose, lines, camera, bell.center(), bell.hearingRadius(), BELL_EDGE, alpha);
    }

    /** A sphere of {@code radius} drawn as one horizontal and two vertical circles. */
    static void drawRange(PoseStack pose, VertexConsumer lines, Vec3 camera, Point center, double radius,
            float[] color, float alpha) {
        if (radius <= 0) return;
        double previousX = radius;
        double previousY = 0;
        for (int segment = 1; segment <= 64; segment++) {
            double angle = segment * Math.PI * 2 / 64;
            double x = radius * Math.cos(angle);
            double y = radius * Math.sin(angle);
            line(pose, lines, camera, center.x() + previousX, center.y(), center.z() + previousY,
                    center.x() + x, center.y(), center.z() + y, color, alpha * 0.8F);
            line(pose, lines, camera, center.x() + previousX, center.y() + previousY, center.z(),
                    center.x() + x, center.y() + y, center.z(), color, alpha * 0.5F);
            line(pose, lines, camera, center.x(), center.y() + previousY, center.z() + previousX,
                    center.x(), center.y() + y, center.z() + x, color, alpha * 0.5F);
            previousX = x;
            previousY = y;
        }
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
                boolean subdued = chunks || (world.layer() == WorldLayer.HOSTILE_SPAWN && tile.value() == 1)
                        || (world.layer() == WorldLayer.GOLEM_SPAWN && tile.value() == 1)
                        || switch (world.layer()) {
                            case GUARDIAN_SPAWN, PILLAGER_SPAWN -> tile.value() == 5;
                            default -> false;
                        };
                int argb = FastColor.ARGB32.color(Math.round(alpha * (subdued ? 90 : 158)), rgb);
                quad(pose, quads, camera, tile.x(), tile.y() + 0.018, tile.z(), size, padding, argb);
            }
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void drawSpawner(PoseStack pose, Vec3 camera, WorldOverlay world, Vec3 feet, float alpha) {
        RenderType renderType = RenderType.debugQuads();
        VertexConsumer quads = buffers.getBuffer(renderType);
        try {
            SpawnerOverlay.drawQuads(pose, quads, camera, world, feet, alpha);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    static void quad(PoseStack pose, VertexConsumer quads, Vec3 camera,
            double x, double y, double z, double size, double padding, int argb) {
        rect(pose, quads, camera, x + padding, z + padding, x + size - padding, z + size - padding, y, argb);
    }

    /** A flat horizontal rectangle from (fromX, fromZ) to (toX, toZ) at height y; call inside a quad batch. */
    static void rect(PoseStack pose, VertexConsumer quads, Vec3 camera,
            double fromX, double fromZ, double toX, double toZ, double y, int argb) {
        float x0 = (float) (fromX - camera.x);
        float z0 = (float) (fromZ - camera.z);
        float x1 = (float) (toX - camera.x);
        float z1 = (float) (toZ - camera.z);
        float relativeY = (float) (y - camera.y);
        quads.addVertex(pose.last(), x0, relativeY, z0).setColor(argb);
        quads.addVertex(pose.last(), x0, relativeY, z1).setColor(argb);
        quads.addVertex(pose.last(), x1, relativeY, z1).setColor(argb);
        quads.addVertex(pose.last(), x1, relativeY, z0).setColor(argb);
    }

    private static void drawWorldBounds(PoseStack pose, VertexConsumer lines, Vec3 camera, WorldOverlay world, float alpha) {
        if (world.attemptBounds() != null) {
            box(pose, lines, camera, bounds(world.attemptBounds()), GOLEM_BOUNDS_EDGE, alpha * 0.8F);
        }
        for (StructureBox structure : world.structures()) {
            AABB shape = bounds(structure.bounds());
            if (structure.allaySource()) {
                box(pose, lines, camera, shape.deflate(0.035), ALLAY_SOURCE_EDGE, alpha * 0.88F);
            } else if (structure.piece()) {
                box(pose, lines, camera, shape.deflate(0.035), PIECE_EDGE, alpha * 0.46F);
            } else {
                box(pose, lines, camera, shape, STRUCTURE_EDGE, alpha * 0.9F);
            }
        }
    }

    private static AABB bounds(BlockBounds bounds) {
        return new AABB(bounds.minX(), bounds.minY(), bounds.minZ(),
                bounds.maxX() + 1.0, bounds.maxY() + 1.0, bounds.maxZ() + 1.0);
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
            case GOLEM_SPAWN -> switch (value) {
                case 1 -> 0x79869A;
                case 2 -> 0x60BFE4;
                case 3 -> 0xEA8077;
                case 4 -> 0x84E487;
                default -> UNKNOWN_WORLD;
            };
            case GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN -> switch (value) {
                case 1 -> 0xEA8077;
                case 2 -> 0x6FC3EE;
                case 3 -> 0x84E487;
                case 4 -> 0xBB97FC;
                case 5 -> 0x79869A;
                case 6 -> 0xA5DFC1;
                default -> UNKNOWN_WORLD;
            };
            case SPAWNER -> switch (value) {
                case 1 -> 0xEA8077;
                case 2 -> 0x6FC3EE;
                case 3 -> 0x84E487;
                case 4 -> 0x79869A;
                case 5 -> 0xBB97FC;
                case 6 -> 0x4ABDC0;
                default -> UNKNOWN_WORLD;
            };
            case NONE, STRUCTURES -> UNKNOWN_WORLD;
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

    static void box(PoseStack pose, VertexConsumer lines, Vec3 camera,
            AABB box, float[] color, float alpha) {
        LevelRenderer.renderLineBox(pose, lines, box.move(-camera.x, -camera.y, -camera.z),
                color[0], color[1], color[2], alpha);
    }

    static void line(PoseStack pose, VertexConsumer lines, Vec3 camera,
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
        return switch (destinationRgb(kind)) {
            case HOME_COLOR_RGB -> HOME_COLOR;
            case WORK_COLOR_RGB -> WORK_COLOR;
            default -> MEETING_COLOR;
        };
    }

    private static int destinationRgb(String kind) {
        String lower = kind.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("home") || lower.contains("bed")) return HOME_COLOR_RGB;
        if (lower.contains("job") || lower.contains("work")) return WORK_COLOR_RGB;
        return MEETING_COLOR_RGB;
    }

    private static String destinationName(String kind) {
        return switch (destinationRgb(kind)) {
            case HOME_COLOR_RGB -> "Home";
            case WORK_COLOR_RGB -> "Work";
            default -> "Meeting point";
        };
    }

    private static float[] entityColor(UUID id) {
        int hash = id.hashCode();
        return new float[] {0.45F + (hash & 255) / 510F,
                0.45F + ((hash >>> 8) & 255) / 510F,
                0.45F + ((hash >>> 16) & 255) / 510F};
    }

    static float[] rgb(int color) {
        return new float[] {((color >>> 16) & 255) / 255F, ((color >>> 8) & 255) / 255F, (color & 255) / 255F};
    }
}
