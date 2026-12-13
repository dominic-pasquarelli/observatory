package dev.observatory.client;

import com.mojang.math.Axis;
import dev.observatory.api.AirshipTelemetry.Vector;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.LegGeometry;
import dev.observatory.network.NavigationSnapshotPayload;
import dev.observatory.network.NavigationSnapshotPayload.Obstruction;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** North-up, player-centered radar plus a planned gate readout. */
final class NavigationHud {
    static final int GATE = 0xFFFFCE74;
    static final int ZONE = 0xD969DDC8;
    static final int HAZARD = 0xE5FF8772;
    private static final int HAZARD_BUFFER = 0x80FF8772;
    private static final int LEG = 0x99FFCE74;
    private static final int ACTIVE_LEG = 0xE5FFCE74;
    private static final int BACKGROUND = 0xDF131B22;
    private static final int BORDER = 0xFF364951;
    private static final int GRID = 0xFF263942;
    private static final int PLAYER = 0xFF81EEE1;
    private static final int LIGHT = 0xFFEBF5F3;
    private static final int MUTED = 0xFFAFBEC1;
    private static final int MAP_SIZE = 112;
    private static final double RADAR_RANGE = 128;

    private NavigationHud() {}

    /** The y below which the left edge of the screen is free: under the radar when a minimap mod pushes it there. */
    static int leftColumnTop(Minecraft game) {
        if (game.player == null || NavigationClient.display() != NavigationClient.Display.OBSERVATORY
                || !NavigationClient.hasMinimap()) return 0;
        var chart = NavigationClient.current();
        return chart != null && chart.status() == Status.READY ? 32 + MAP_SIZE : 0;
    }

    static void render(GuiGraphics graphics, Minecraft game) {
        if (game.screen != null || game.options.hideGui || game.player == null
                || NavigationClient.display() == NavigationClient.Display.OFF) return;
        var chart = NavigationClient.current();
        if (chart == null || chart.status() != Status.READY) return;
        var route = NavigationClient.currentRoute();
        if (NavigationClient.display() == NavigationClient.Display.OBSERVATORY) drawRadar(graphics, game, chart, route);
        var gate = NavigationClient.activeGate();
        if (gate == null) return;
        int width = Math.min(165, graphics.guiWidth() - 16);
        int left = 8, top = graphics.guiHeight() - 55;
        double distance = Math.hypot(gate.point().x() - game.player.getX(), gate.point().z() - game.player.getZ());
        String title = (NavigationClient.gateIndex() + 1) + "/" + route.gates().size() + "  " + gate.name();
        String target = String.format(Locale.ROOT, "Y %.1f    Nose %03d°    %.0f m", gate.point().y(),
                displayHeading(gate.headingDegrees()), distance);
        graphics.fill(left, top, left + width, top + 29, BACKGROUND);
        graphics.hLine(left, left + width - 1, top, GATE);
        var font = game.font;
        graphics.drawString(font, font.plainSubstrByWidth(title, width - 12), left + 6, top + 5, GATE);
        graphics.drawString(font, font.plainSubstrByWidth(target, width - 12), left + 6, top + 17, LIGHT);
    }

    private static void drawRadar(GuiGraphics graphics, Minecraft game, NavigationSnapshotPayload chart, Route route) {
        boolean hasMinimap = NavigationClient.hasMinimap();
        int left = hasMinimap ? 8 : graphics.guiWidth() - MAP_SIZE - 8;
        int top = hasMinimap ? 32 : 8;
        int size = MAP_SIZE;
        int cx = left + size / 2, cy = top + size / 2;
        int radius = size / 2 - 9;
        var font = game.font;
        graphics.fill(left, top, left + size, top + size, BACKGROUND);
        graphics.renderOutline(left, top, size, size, BORDER);
        graphics.hLine(cx - radius, cx + radius, cy, GRID);
        graphics.vLine(cx, cy - radius, cy + radius, GRID);
        graphics.renderOutline(cx - radius / 2, cy - radius / 2, radius, radius, GRID);
        graphics.drawCenteredString(font, "N", cx, top + 3, LIGHT);
        graphics.drawCenteredString(font, "128 blocks", cx, top + size - 11, MUTED);

        double px = game.player.getX(), pz = game.player.getZ();
        double scale = radius / RADAR_RANGE;
        var view = new RadarView(graphics, cx, cy, radius, scale, px, pz);
        for (var zone : chart.zones()) {
            int color = route != null && zone.id().equals(route.landingZoneId()) ? GATE : ZONE;
            view.circle(zone.center().x(), zone.center().z(), zone.radius(), color);
        }
        for (var obstruction : chart.obstructions()) drawObstruction(view, obstruction);
        if (route != null) {
            // The active gate's incoming leg is brighter than the rest of the route.
            for (LegGeometry leg : NavigationClient.currentLegs()) {
                if (!ChartShapes.mayReach(leg, px, pz, RADAR_RANGE * Math.sqrt(2))) continue;
                view.polyline(ChartShapes.trace(leg, 0), leg.gate() == NavigationClient.gateIndex() ? ACTIVE_LEG : LEG);
            }
        }
        for (var pin : chart.pins().reversed()) {
            double x = (pin.point().x() - px) * scale, z = (pin.point().z() - pz) * scale;
            if (Math.max(Math.abs(x), Math.abs(z)) <= radius) {
                diamond(graphics, cx + (int) Math.round(x), cy + (int) Math.round(z), pinColor(pin.category()));
            }
        }
        if (route != null) drawGate(graphics, cx, cy, radius, scale, px, pz, NavigationClient.activeGate().point());
        double yaw = Math.toRadians(game.player.getYRot());
        double aheadX = -Math.sin(yaw), aheadZ = Math.cos(yaw);
        line(graphics, cx, cy, cx + 7 * aheadX, cy + 7 * aheadZ, PLAYER);
        diamond(graphics, cx, cy, PLAYER);
    }

    /** The footprint, and a fainter outline at the warning buffer. */
    private static void drawObstruction(RadarView view, Obstruction obstruction) {
        double buffer = obstruction.buffer();
        switch (obstruction.shape()) {
            case Cylinder cylinder -> {
                if (buffer > 0) view.circle(cylinder.x(), cylinder.z(), cylinder.radius() + buffer, HAZARD_BUFFER);
                view.circle(cylinder.x(), cylinder.z(), cylinder.radius(), HAZARD);
            }
            case Box box -> {
                if (buffer > 0) view.rectangle(box.minX() - buffer, box.minZ() - buffer, box.maxX() + buffer,
                        box.maxZ() + buffer, HAZARD_BUFFER);
                view.rectangle(box.minX(), box.minZ(), box.maxX(), box.maxZ(), HAZARD);
            }
        }
    }

    /** World X and Z mapped onto the north-up radar, with lines clipped to its square. */
    private record RadarView(GuiGraphics graphics, int cx, int cy, int radius, double scale, double px, double pz) {
        void segment(double ax, double az, double bx, double bz, int color) {
            lineOnRadar(graphics, cx, cy, radius, (ax - px) * scale, (az - pz) * scale, (bx - px) * scale,
                    (bz - pz) * scale, color);
        }

        void polyline(List<Vector> points, int color) {
            for (int index = 1; index < points.size(); index++) {
                segment(points.get(index - 1).x(), points.get(index - 1).z(), points.get(index).x(),
                        points.get(index).z(), color);
            }
        }

        void circle(double x, double z, double circleRadius, int color) {
            // Skip rings that pass entirely outside the radar or around it.
            double reach = Math.hypot(x - px, z - pz);
            if (reach - circleRadius > RADAR_RANGE * Math.sqrt(2) || circleRadius - reach > RADAR_RANGE * Math.sqrt(2)) {
                return;
            }
            double[][] points = ChartShapes.circle(x, z, circleRadius);
            for (int index = 1; index < points.length; index++) {
                segment(points[index - 1][0], points[index - 1][1], points[index][0], points[index][1], color);
            }
        }

        void rectangle(double minX, double minZ, double maxX, double maxZ, int color) {
            segment(minX, minZ, maxX, minZ, color);
            segment(maxX, minZ, maxX, maxZ, color);
            segment(maxX, maxZ, minX, maxZ, color);
            segment(minX, maxZ, minX, minZ, color);
        }
    }

    private static void drawGate(GuiGraphics graphics, int cx, int cy, int radius, double scale,
            double px, double pz, Point point) {
        double x = (point.x() - px) * scale, z = (point.z() - pz) * scale;
        double largest = Math.max(Math.abs(x), Math.abs(z));
        if (largest > radius) {
            x *= radius / largest;
            z *= radius / largest;
        }
        graphics.renderOutline(cx + (int) Math.round(x) - 3, cy + (int) Math.round(z) - 3, 7, 7, GATE);
    }

    private static void lineOnRadar(GuiGraphics graphics, int cx, int cy, int radius,
            double ax, double az, double bx, double bz, int color) {
        double dx = bx - ax, dz = bz - az;
        if (dx == 0 && Math.abs(ax) > radius || dz == 0 && Math.abs(az) > radius) return;
        double x1 = dx == 0 ? 0 : (-radius - ax) / dx;
        double x2 = dx == 0 ? 1 : (radius - ax) / dx;
        double z1 = dz == 0 ? 0 : (-radius - az) / dz;
        double z2 = dz == 0 ? 1 : (radius - az) / dz;
        double first = Math.max(0, Math.max(Math.min(x1, x2), Math.min(z1, z2)));
        double last = Math.min(1, Math.min(Math.max(x1, x2), Math.max(z1, z2)));
        if (first > last) return;
        line(graphics, cx + ax + dx * first, cy + az + dz * first,
                cx + ax + dx * last, cy + az + dz * last, color);
    }

    private static void line(GuiGraphics graphics, double ax, double az, double bx, double bz, int color) {
        double dx = bx - ax, dz = bz - az;
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(ax, az, 0);
        pose.mulPose(Axis.ZP.rotation((float) Math.atan2(dz, dx)));
        graphics.fill(0, -1, (int) Math.ceil(Math.hypot(dx, dz)), 1, color);
        pose.popPose();
    }

    static void diamond(GuiGraphics graphics, int x, int y, int color) {
        graphics.fill(x - 2, y - 1, x + 3, y + 2, color);
        graphics.fill(x - 1, y - 2, x + 2, y + 3, color);
    }

    static int pinColor(String category) {
        return switch (category) {
            case "dock", "landing_pad", "landing-pad" -> 0xFFFFCE74;
            case "entrance" -> 0xFF91B9FF;
            case "base" -> 0xFF80D9BC;
            case "contact", "event" -> 0xFFD2AFFF;
            case "hazard", "alert" -> 0xFFFF8772;
            default -> 0xFFCBD7DC;
        };
    }

    static int displayHeading(double heading) { return (int) Math.round(heading) % 360; }
}
