package dev.observatory.control.survey;

import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Area;
import dev.observatory.api.AreaSurveys.Leg;
import java.util.ArrayList;
import java.util.List;

/**
 * Plans the legs of an area survey, without any game state. Lanes run along the area's longer side, evenly spaced
 * across it, back and forth from the corner nearest the craft. Each leg carries the chunks it is meant to bring into
 * view, its swath, so the run can skip a leg whose terrain is already saved.
 */
public final class SurveyPlanner {
    private SurveyPlanner() {}

    /** A leg with the chunk rectangle, inclusive, that flying it should capture. */
    public record Planned(Leg leg, int chunkMinX, int chunkMinZ, int chunkMaxX, int chunkMaxZ) {
        boolean covers(int chunkX, int chunkZ) {
            return chunkX >= chunkMinX && chunkX <= chunkMaxX && chunkZ >= chunkMinZ && chunkZ <= chunkMaxZ;
        }
    }

    /** Which chunks already have saved terrain detail. */
    @FunctionalInterface
    public interface Coverage {
        boolean mapped(int chunkX, int chunkZ);
    }

    /** How close counts as arriving at a leg, in blocks: an eighth of the lane spacing, from 8 to 32. */
    public static double arrivalRadius(int laneSpacing) {
        return Math.clamp(laneSpacing / 8.0, 8, 32);
    }

    /**
     * Lane spacing for terrain captured {@code captureChunks} chunks around a player: twice the reach, less one chunk
     * at each edge where loading thins out, within the allowed range.
     */
    public static int laneSpacing(int captureChunks) {
        return Math.clamp(2L * Math.max(1, captureChunks - 1) * 16, AreaSurveys.MIN_LANE_SPACING, AreaSurveys.MAX_LANE_SPACING);
    }

    /** Lanes over the area, starting from the corner nearest ({@code startX}, {@code startZ}). */
    public static List<Planned> lanes(Area area, int laneSpacing, double startX, double startZ) {
        boolean alongX = area.width() >= area.depth();
        // "Along" is the lane direction; "across" is the direction lanes are spaced in. Coordinates are block edges.
        double alongMin = alongX ? area.minX() : area.minZ(), alongMax = (alongX ? area.maxX() : area.maxZ()) + 1;
        double acrossMin = alongX ? area.minZ() : area.minX(), acrossMax = (alongX ? area.maxZ() : area.maxX()) + 1;
        double startAlong = alongX ? startX : startZ, startAcross = alongX ? startZ : startX;
        double width = acrossMax - acrossMin;
        int count = (int) Math.max(1, Math.ceil(width / laneSpacing));
        double step = width / count;
        // Inset the lane ends by half a block so a target sits on a block inside the area.
        double low = alongMin + 0.5, high = alongMax - 0.5;
        boolean acrossUp = Math.abs(startAcross - acrossMin) <= Math.abs(startAcross - acrossMax);
        boolean forward = Math.abs(startAlong - low) <= Math.abs(startAlong - high);
        var legs = new ArrayList<Planned>(count * 2);
        for (int i = 0; i < count; i++) {
            int lane = acrossUp ? i : count - 1 - i;
            double centre = acrossMin + (lane + 0.5) * step;
            double swathLow = Math.max(acrossMin, centre - step / 2), swathHigh = Math.min(acrossMax, centre + step / 2);
            int[] chunks = swath(area, alongX, swathLow, swathHigh);
            double from = forward ? low : high, to = forward ? high : low;
            legs.add(planned(alongX, from, centre, chunks));
            legs.add(planned(alongX, to, centre, chunks));
            forward = !forward;
        }
        return List.copyOf(legs);
    }

    /**
     * How far around a fill leg's target the {@code pass}th revisit assumes terrain loads: half the lane spacing on the
     * first, then half as far on each later pass, down to one chunk. Terrain that loads less widely than the lanes
     * assumed is then still reached in a few passes.
     */
    public static double fillReach(int laneSpacing, int pass) {
        return Math.max(16, laneSpacing / 2.0 / (1L << Math.clamp(pass - 1, 0, 30)));
    }

    /**
     * Fill legs to the missing chunks, nearest first from ({@code fromX}, {@code fromZ}). A leg to one chunk also
     * counts every missing chunk within {@code reach} blocks of it, which loads around the craft on the way.
     */
    public static List<Planned> fill(Area area, Coverage coverage, double reach, double fromX, double fromZ) {
        var missing = new ArrayList<int[]>();
        for (int z = area.chunkMinZ(); z <= area.chunkMaxZ(); z++) {
            for (int x = area.chunkMinX(); x <= area.chunkMaxX(); x++) {
                if (!coverage.mapped(x, z)) missing.add(new int[] {x, z});
            }
        }
        var legs = new ArrayList<Planned>();
        double x = fromX, z = fromZ;
        while (!missing.isEmpty() && legs.size() < AreaSurveys.MAX_FILL_LEGS) {
            int nearest = 0;
            double best = Double.MAX_VALUE;
            for (int i = 0; i < missing.size(); i++) {
                double distance = distanceSquared(x, z, centre(area, missing.get(i)));
                if (distance < best) {
                    best = distance;
                    nearest = i;
                }
            }
            double[] target = centre(area, missing.get(nearest));
            int[] chunk = missing.get(nearest);
            missing.removeIf(other -> {
                double[] centre = centre(area, other);
                return Math.abs(centre[0] - target[0]) <= reach && Math.abs(centre[1] - target[1]) <= reach;
            });
            legs.add(new Planned(new Leg(target[0], target[1], AreaSurveys.FILL), chunk[0], chunk[1], chunk[0], chunk[1]));
            x = target[0];
            z = target[1];
        }
        return List.copyOf(legs);
    }

    /** Counts the area's chunks with saved detail. */
    public static int mapped(Area area, Coverage coverage) {
        int count = 0;
        for (int z = area.chunkMinZ(); z <= area.chunkMaxZ(); z++) {
            for (int x = area.chunkMinX(); x <= area.chunkMaxX(); x++) {
                if (coverage.mapped(x, z)) count++;
            }
        }
        return count;
    }

    /** Whether every chunk of a leg's swath that lies in the area has saved detail. */
    public static boolean covered(Planned leg, Area area, Coverage coverage) {
        for (int z = Math.max(leg.chunkMinZ(), area.chunkMinZ()); z <= Math.min(leg.chunkMaxZ(), area.chunkMaxZ()); z++) {
            for (int x = Math.max(leg.chunkMinX(), area.chunkMinX()); x <= Math.min(leg.chunkMaxX(), area.chunkMaxX()); x++) {
                if (!coverage.mapped(x, z)) return false;
            }
        }
        return true;
    }

    private static Planned planned(boolean alongX, double along, double across, int[] chunks) {
        var leg = new Leg(alongX ? along : across, alongX ? across : along, AreaSurveys.LANE);
        return new Planned(leg, chunks[0], chunks[1], chunks[2], chunks[3]);
    }

    /** The chunks of a lane's strip across the whole length of the area: minX, minZ, maxX, maxZ. */
    private static int[] swath(Area area, boolean alongX, double low, double high) {
        int first = (int) Math.floor(low) >> 4, last = ((int) Math.ceil(high) - 1) >> 4;
        return alongX ? new int[] {area.chunkMinX(), first, area.chunkMaxX(), last}
                : new int[] {first, area.chunkMinZ(), last, area.chunkMaxZ()};
    }

    /** A chunk's centre, clamped into the area so a target never lies outside it. */
    private static double[] centre(Area area, int[] chunk) {
        double x = Math.clamp(chunk[0] * 16 + 8.0, area.minX() + 0.5, area.maxX() + 0.5);
        double z = Math.clamp(chunk[1] * 16 + 8.0, area.minZ() + 0.5, area.maxZ() + 0.5);
        return new double[] {x, z};
    }

    private static double distanceSquared(double x, double z, double[] point) {
        double dx = point[0] - x, dz = point[1] - z;
        return dx * dx + dz * dz;
    }
}
