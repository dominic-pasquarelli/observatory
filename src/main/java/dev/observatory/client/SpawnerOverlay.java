package dev.observatory.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.observatory.client.SpawnerClient.Heights;
import dev.observatory.client.SpawnerClient.Part;
import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.SpawnerData.Body;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Check;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Site;
import dev.observatory.spawner.ActivationCoverage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * World marks for a spawner check: a quad on each attempt block at the shown feet heights, the attempt volume,
 * the count box with the mobs counted in it, the player range where it meets your feet, and the columns at your
 * feet height that run the most nearby spawners. Cell geometry is rebuilt only when the check, parts or heights
 * change; the rings and best-spot fill follow your feet height.
 */
final class SpawnerOverlay {
    static final int COUNT_COLOR = 0xFF7096;
    static final int BEST_SPOT_COLOR = 0x74E0FF;
    private static final float[] ATTEMPT = OverlayRenderer.rgb(OverlayRenderer.SPAWNER_ATTEMPT_COLOR);
    private static final float[] ACTIVATION = OverlayRenderer.rgb(OverlayRenderer.SPAWNER_ACTIVATION_COLOR);
    private static final float[] COUNT = OverlayRenderer.rgb(COUNT_COLOR);
    private static final float[] BEST_SPOT = OverlayRenderer.rgb(BEST_SPOT_COLOR);
    private static final double RAISE = 0.018;
    /** Past this many best columns the fill is skipped; the rings and the marked best spot still show. */
    private static final int MAX_FILL = 4096;

    private record Tile(int x, int y, int z, int rgb, int opacity) {}

    private static WorldOverlay built;
    private static int builtParts = -1;
    private static Heights builtHeights;
    private static List<Tile> tiles = List.of();
    private static Check slicedFor;
    private static int slicedY;
    private static List<long[]> fill = List.of();

    private SpawnerOverlay() {}

    /** The colour a kind of attempt block is drawn in. Shared with the legend. */
    static int color(Kind kind) {
        return switch (kind) {
            case PASSES -> 0x84E487;
            case PARTIAL -> 0xD7E37A;
            case BLOCKS -> 0xEA8077;
            case COLLIDER -> 0xBB97FC;
            case MOB_IN_WAY -> 0xF29AE0;
            case LIQUID -> 0x4ABDC0;
            case TOO_BRIGHT -> 0x6FC3EE;
            case PEACEFUL -> 0x93A3C4;
            case CUSTOM_RULE -> 0x7FA6D6;
            case PLAYER_NEAR -> 0xA9B8F0;
            case NOT_MODELLED -> 0xB9C2CF;
            case UNKNOWN -> 0xF4B14C;
        };
    }

    /** Cell and best-spot quads; call inside a quad batch. */
    static void drawQuads(PoseStack pose, VertexConsumer quads, Vec3 camera, WorldOverlay world, Vec3 feet, float alpha) {
        prepare(world);
        for (Tile tile : tiles) {
            int argb = FastColor.ARGB32.color(Math.round(alpha * tile.opacity()), tile.rgb());
            OverlayRenderer.quad(pose, quads, camera, tile.x(), tile.y() + RAISE, tile.z(), 1.0, 0.033, argb);
        }
        Check check = check(world);
        if (check == null || feet == null || !SpawnerClient.shown(Part.REACH)) return;
        int feetY = (int) Math.floor(feet.y);
        if (check != slicedFor || feetY != slicedY) slice(check, feetY);
        int argb = FastColor.ARGB32.color(Math.round(alpha * 70), BEST_SPOT_COLOR);
        for (long[] run : fill) {
            OverlayRenderer.rect(pose, quads, camera, run[0], run[2], run[1] + 1.0, run[2] + 1.0, feetY + RAISE, argb);
        }
    }

    /** Boxes and rings; call inside the line batch. */
    static void drawLines(PoseStack pose, VertexConsumer lines, Vec3 camera, WorldOverlay world, Vec3 feet, float alpha) {
        SpawnerView view = world.spawner();
        if (view == null) return;
        Point center = view.center();
        OverlayRenderer.box(pose, lines, camera, AABB.ofSize(new Vec3(center.x(), center.y(), center.z()), 1.05, 1.05, 1.05),
                ATTEMPT, alpha);
        Check check = view.check();
        if (SpawnerClient.shown(Part.SPACE) && world.attemptBounds() != null) {
            OverlayRenderer.box(pose, lines, camera, bounds(world.attemptBounds()), ATTEMPT, alpha * 0.8F);
        }
        if (check != null && SpawnerClient.shown(Part.COUNT) && check.countBox() != null) {
            // The engine's count volume is the spawner block grown by the spawn range, so its faces sit on block edges.
            OverlayRenderer.box(pose, lines, camera, bounds(check.countBox()).deflate(0.02), COUNT, alpha * 0.85F);
            for (Body body : check.counted()) {
                OverlayRenderer.box(pose, lines, camera, new AABB(body.minX(), body.minY(), body.minZ(),
                        body.maxX(), body.maxY(), body.maxZ()).inflate(0.04), COUNT, alpha);
            }
        }
        if (!SpawnerClient.shown(Part.REACH)) return;
        int range = check != null ? check.range() : view.activationRange();
        OverlayRenderer.drawRange(pose, lines, camera, center, range, ACTIVATION, alpha * 0.55F);
        if (check == null || feet == null) return;
        for (Site site : check.sites()) {
            boolean own = site.x() == check.block().x() && site.y() == check.block().y() && site.z() == check.block().z();
            ring(pose, lines, camera, SpawnerText.sphere(site), feet.y, own ? alpha : alpha * 0.55F);
            if (!own) {
                OverlayRenderer.box(pose, lines, camera, new AABB(site.x() - 0.03, site.y() - 0.03, site.z() - 0.03,
                        site.x() + 1.03, site.y() + 1.03, site.z() + 1.03), ACTIVATION, alpha * 0.7F);
            }
        }
        var plan = SpawnerClient.plan(check);
        if (plan != null && plan.nearest() != null) {
            var spot = plan.nearest();
            double x = spot.x() + 0.5, z = spot.z() + 0.5;
            OverlayRenderer.box(pose, lines, camera, new AABB(spot.x() + 0.2, spot.y(), spot.z() + 0.2,
                    spot.x() + 0.8, spot.y() + 0.1, spot.z() + 0.8), BEST_SPOT, alpha);
            OverlayRenderer.line(pose, lines, camera, new Point(x, spot.y(), z), new Point(x, spot.y() + 2.2, z), BEST_SPOT, alpha);
        }
    }

    /** Forget built geometry on disconnect. */
    static void reset() {
        built = null;
        builtParts = -1;
        builtHeights = null;
        tiles = List.of();
        slicedFor = null;
        fill = List.of();
    }

    private static Check check(WorldOverlay world) {
        return world.spawner() == null ? null : world.spawner().check();
    }

    /** The circle where an activation sphere meets a horizontal plane at the player's feet. */
    private static void ring(PoseStack pose, VertexConsumer lines, Vec3 camera, ActivationCoverage.Sphere sphere,
            double feetY, float alpha) {
        if (sphere.anyDistance()) return;
        double dy = feetY - sphere.y();
        double flat = (double) sphere.range() * sphere.range() - dy * dy;
        if (flat <= 0) return;
        double radius = Math.sqrt(flat);
        double y = feetY + 0.05;
        double previousX = sphere.x() + radius, previousZ = sphere.z();
        for (int segment = 1; segment <= 72; segment++) {
            double angle = segment * Math.PI * 2 / 72;
            double x = sphere.x() + radius * Math.cos(angle), z = sphere.z() + radius * Math.sin(angle);
            OverlayRenderer.line(pose, lines, camera, new Point(previousX, y, previousZ), new Point(x, y, z), ACTIVATION, alpha);
            previousX = x;
            previousZ = z;
        }
    }

    private static void slice(Check check, int feetY) {
        slicedFor = check;
        slicedY = feetY;
        fill = List.of();
        if (check.sites().size() < 2) return;
        var spheres = check.sites().stream().map(SpawnerText::sphere).toList();
        var slice = ActivationCoverage.slice(spheres, feetY, check.block().x(), check.block().z());
        if (slice.best() < 2 || slice.width() == 0) return;
        var runs = new ArrayList<long[]>();
        int columns = 0;
        for (int row = 0; row < slice.depth(); row++) {
            int start = -1;
            for (int column = 0; column <= slice.width(); column++) {
                boolean best = column < slice.width() && slice.counts()[row * slice.width() + column] == slice.best();
                if (best && start < 0) start = column;
                if (!best && start >= 0) {
                    runs.add(new long[] {slice.minX() + start, slice.minX() + column - 1, slice.minZ() + row});
                    columns += column - start;
                    start = -1;
                }
            }
        }
        if (columns <= MAX_FILL) fill = List.copyOf(runs);
    }

    private static void prepare(WorldOverlay world) {
        int parts = 0;
        for (Part part : Part.values()) if (SpawnerClient.shown(part)) parts |= 1 << part.ordinal();
        Heights heights = SpawnerClient.heights();
        if (world == built && parts == builtParts && heights == builtHeights) return;
        built = world;
        builtParts = parts;
        builtHeights = heights;
        Check check = check(world);
        if (check == null || !SpawnerClient.shown(Part.SPACE)) {
            tiles = List.of();
            return;
        }
        var made = new ArrayList<Tile>(check.cells().size());
        for (Cell cell : check.cells()) {
            if (!heights.includes(cell.y() - check.block().y())) continue;
            int opacity = switch (cell.kind()) {
                case PASSES -> 150;
                case PARTIAL -> 80 + (int) Math.round(70 * cell.passShare());
                case BLOCKS -> 70;
                default -> 125;
            };
            made.add(new Tile(cell.x(), cell.y(), cell.z(), color(cell.kind()), opacity));
        }
        tiles = List.copyOf(made);
    }

    private static AABB bounds(BlockBounds bounds) {
        return new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1.0, bounds.maxY() + 1.0,
                bounds.maxZ() + 1.0);
    }
}
