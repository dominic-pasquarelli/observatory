package dev.observatory.server;

import dev.observatory.bees.ApiarySeed;
import dev.observatory.bees.BeeRules;
import dev.observatory.bees.BeeSimulation;
import dev.observatory.bees.BeeSimulation.Activity;
import dev.observatory.bees.BeeSimulation.EventKind;
import dev.observatory.flight.Airspace;
import dev.observatory.flight.FlightFlood.Reach;
import dev.observatory.flight.RandomTargets.Cell;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.ApiaryData.Column;
import dev.observatory.model.ApiaryData.Finding;
import dev.observatory.model.ApiaryData.Harm;
import dev.observatory.model.ApiaryData.Marker;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Stats;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Turns a finished bee check into a {@link View}: map columns, markers, trails, totals and
 * plain-language findings. Pure data; runs on the background thread.
 */
final class ApiaryReport {
    private static final int MAX_MODELLED_MARKERS = 256;
    private static final int MAX_HAZARD_MARKERS = 256;
    private static final int[][] SIDES = {{0, 0, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** What the server thread read, for the report. {@code modelled} maps model hives to {@code hives}. */
    record Context(Point anchor, int radius, List<ApiaryData.Hive> hives, List<ApiaryData.Bee> bees, int[] modelled,
            List<String> notes, boolean fillHives, int unknownChunks) {
        Context {
            hives = List.copyOf(hives);
            bees = List.copyOf(bees);
            modelled = modelled.clone();
            notes = List.copyOf(notes);
        }
    }

    private ApiaryReport() {}

    static View build(Context context, Airspace airspace, ApiarySeed seed, Reach reach, @Nullable BeeSimulation.Result result) {
        int unknownCells = 0;
        for (int index = 0; index < airspace.cellCount(); index++) {
            if ((airspace.flagsAt(index) & Airspace.KNOWN) == 0) unknownCells++;
        }
        var columns = columns(airspace, reach, result);
        var markers = new ArrayList<Marker>();
        int hiddenFlowers = markers(airspace, reach, result, context.anchor(), markers);
        var trails = new ArrayList<List<BlockPoint>>();
        if (result != null) {
            for (List<Cell> trail : result.trails()) {
                if (trails.size() == InspectionLimits.MAX_APIARY_TRAILS || trail.size() < 2) continue;
                trails.add(trail.stream().limit(InspectionLimits.MAX_ROUTE_POINTS)
                        .map(cell -> new BlockPoint(cell.x(), cell.y(), cell.z())).toList());
            }
        }
        Stats stats = stats(result);
        var findings = findings(context, airspace, seed, reach, result, unknownCells);
        String note = result == null
                ? "No bees to model. Use Full hives to model a full apiary."
                : "Model: " + stats.runs() + (stats.runs() == 1 ? " run" : " runs") + " of " + stats.days() + " days, "
                        + stats.bees() + (stats.bees() == 1 ? " bee" : " bees") + " each"
                        + (result.cancelled() ? ", stopped early at the time limit." : ".");
        for (String extra : context.notes()) note = InspectionNotices.join(note, extra);
        if (hiddenFlowers > 0) note = InspectionNotices.join(note, hiddenFlowers + " more flowers aren't marked.");
        return new View(Status.READY, context.anchor(), context.radius(), 100, InspectionLimits.text(note), 0, 0,
                context.hives(), context.bees(), columns, markers, trails, stats, findings, reach.reached(), unknownCells);
    }

    // ---- Map columns ------------------------------------------------------------------------------

    private static List<Column> columns(Airspace airspace, Reach reach, @Nullable BeeSimulation.Result result) {
        int sizeX = airspace.sizeX(), sizeZ = airspace.sizeZ();
        long[] dwell = new long[sizeX * sizeZ];
        int[] lowest = new int[sizeX * sizeZ];
        boolean[] unknown = new boolean[sizeX * sizeZ];
        long hottest = 0;
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                int column = z * sizeX + x;
                lowest[column] = Integer.MIN_VALUE;
                for (int y = airspace.minY(); y <= airspace.maxY(); y++) {
                    int index = airspace.index(airspace.minX() + x, y, airspace.minZ() + z);
                    if ((airspace.flagsAt(index) & Airspace.KNOWN) == 0) unknown[column] = true;
                    if (lowest[column] == Integer.MIN_VALUE && reach.cells().get(index)) lowest[column] = y;
                    if (result != null) dwell[column] += result.dwell()[index];
                }
                hottest = Math.max(hottest, dwell[column]);
            }
        }
        int anchorY = (airspace.minY() + airspace.maxY()) / 2;
        var columns = new ArrayList<Column>();
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                int column = z * sizeX + x;
                boolean reachable = lowest[column] != Integer.MIN_VALUE;
                int heat = heat(dwell[column], hottest);
                if (!reachable && !unknown[column] && heat == 0) continue;
                int value = heat | (reachable ? ApiaryData.COLUMN_REACHABLE : 0) | (unknown[column] ? ApiaryData.COLUMN_UNKNOWN : 0);
                columns.add(new Column(airspace.minX() + x, reachable ? lowest[column] : anchorY, airspace.minZ() + z, value));
            }
        }
        return columns;
    }

    /** 15 for the busiest column, one less for each halving, and 0 for none at all. */
    static int heat(long dwell, long hottest) {
        if (dwell <= 0 || hottest <= 0) return 0;
        double halvings = Math.log((double) hottest / dwell) / Math.log(2);
        return (int) Math.clamp(15 - Math.floor(halvings), 1, 15);
    }

    // ---- Markers -----------------------------------------------------------------------------------

    private record EventKey(int x, int y, int z, MarkerKind kind, int detail) {}

    /** Adds markers by importance, within the protocol limit. Returns how many flowers didn't fit. */
    private static int markers(Airspace airspace, Reach reach, @Nullable BeeSimulation.Result result, Point anchor,
            List<Marker> out) {
        if (result != null) {
            var counts = new HashMap<EventKey, Integer>();
            for (BeeSimulation.Event event : result.events()) {
                MarkerKind kind = switch (event.kind()) {
                    case FORGOT_HIVE -> MarkerKind.LOST;
                    case HOMING_FAILED, HOMING_STUCK -> MarkerKind.ROUTE_FAILED;
                    case LEFT_AREA -> MarkerKind.LEFT_AREA;
                    case DIED -> MarkerKind.DEATH;
                    case HIVE_FULL, FOUND_HIVE -> null;
                };
                if (kind == null) continue;
                int detail = kind == MarkerKind.DEATH && event.harm() != null ? harm(event.harm()).ordinal() : 0;
                counts.merge(new EventKey(event.x(), event.y(), event.z(), kind, detail), 1, Integer::sum);
            }
            counts.entrySet().stream()
                    .sorted(Map.Entry.<EventKey, Integer>comparingByValue().reversed()
                            .thenComparing(entry -> entry.getKey().kind())
                            .thenComparingInt(entry -> entry.getKey().x())
                            .thenComparingInt(entry -> entry.getKey().y())
                            .thenComparingInt(entry -> entry.getKey().z()))
                    .limit(MAX_MODELLED_MARKERS)
                    .forEach(entry -> out.add(new Marker(entry.getKey().x(), entry.getKey().y(), entry.getKey().z(),
                            entry.getKey().kind(), entry.getKey().detail(), entry.getValue())));
        }
        var hazards = new ArrayList<Marker>();
        var flowers = new ArrayList<Marker>();
        for (int index = 0; index < airspace.cellCount(); index++) {
            int flags = airspace.flagsAt(index);
            if ((flags & Airspace.KNOWN) == 0 || flags >>> Airspace.FEATURE_SHIFT == 0) continue;
            int x = airspace.xOf(index), y = airspace.yOf(index), z = airspace.zOf(index);
            MarkerKind hazard = (flags & BeeRules.WITHER) != 0 ? MarkerKind.WITHER_ROSE
                    : (flags & BeeRules.CACTUS) != 0 ? MarkerKind.CACTUS
                    : (flags & BeeRules.FIRE) != 0 ? MarkerKind.FIRE
                    : (flags & BeeRules.LAVA) != 0 ? MarkerKind.LAVA
                    : (flags & BeeRules.POWDER_SNOW) != 0 ? MarkerKind.POWDER_SNOW : null;
            if (hazard != null) {
                if (touchesReach(airspace, reach, x, y, z)) hazards.add(new Marker(x, y, z, hazard, 0, 0));
            } else if ((flags & BeeRules.FLOWER) != 0 && touchesReach(airspace, reach, x, y, z)) {
                // Like hazards, only flowers bees can reach are marked; the panel counts them as such.
                int count = result == null ? 0 : result.pollinations().getOrDefault(index, 0);
                flowers.add(new Marker(x, y, z, MarkerKind.FLOWER, 0, count));
            }
        }
        Comparator<Marker> nearest = Comparator.comparingDouble(marker -> distanceSquared(marker, anchor));
        hazards.sort(nearest);
        hazards.stream().limit(MAX_HAZARD_MARKERS).forEach(out::add);
        flowers.sort(Comparator.comparingInt(Marker::count).reversed().thenComparing(nearest));
        int room = Math.max(0, InspectionLimits.MAX_APIARY_MARKERS - out.size());
        flowers.stream().limit(room).forEach(out::add);
        return Math.max(0, flowers.size() - room);
    }

    private static boolean touchesReach(Airspace airspace, Reach reach, int x, int y, int z) {
        for (int[] side : SIDES) {
            int index = airspace.index(x + side[0], y + side[1], z + side[2]);
            if (index >= 0 && reach.cells().get(index)) return true;
        }
        return false;
    }

    private static double distanceSquared(Marker marker, Point anchor) {
        double dx = marker.x() + 0.5 - anchor.x(), dy = marker.y() + 0.5 - anchor.y(), dz = marker.z() + 0.5 - anchor.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static Harm harm(BeeSimulation.Harm harm) {
        return switch (harm) {
            case WITHER -> Harm.WITHER;
            case DROWNING -> Harm.DROWNING;
            case FIRE -> Harm.FIRE;
            case LAVA -> Harm.LAVA;
            case CACTUS -> Harm.CACTUS;
            case STING -> Harm.STING;
        };
    }

    // ---- Totals ------------------------------------------------------------------------------------

    private static Stats stats(@Nullable BeeSimulation.Result result) {
        if (result == null) return Stats.NONE;
        var totals = result.totals();
        long outside = Math.max(1, totals.outsideTicks());
        return new Stats(result.runs(), result.days(), result.beesPerRun(), totals.endHome(), totals.endHomeless(),
                totals.endLeft(), totals.endDied(), totals.honeyDeliveries(), totals.pollinations(),
                result.count(EventKind.FORGOT_HIVE), result.count(EventKind.HOMING_FAILED) + result.count(EventKind.HOMING_STUCK),
                result.count(EventKind.HIVE_FULL), permille(totals.nightOutsideTicks(), outside),
                permille(totals.beyondForgetTicks(), outside));
    }

    private static int permille(long part, long whole) { return (int) Math.clamp(part * 1000 / whole, 0, 1000); }

    // ---- Findings ----------------------------------------------------------------------------------

    private static List<Finding> findings(Context context, Airspace airspace, ApiarySeed seed, Reach reach,
            @Nullable BeeSimulation.Result result, int unknownCells) {
        var observed = new ArrayList<Finding>();
        var modelled = new ArrayList<Finding>();
        var blocked = new ArrayList<String>();
        var fire = new ArrayList<String>();
        int spaces = 0, residents = 0;
        for (int index : context.modelled()) {
            var hive = context.hives().get(index);
            spaces += BeeRules.HIVE_CAPACITY;
            residents += hive.inside() + hive.outside();
            if (hive.has(ApiaryData.HIVE_FRONT_BLOCKED)) blocked.add(position(hive));
            if (hive.has(ApiaryData.HIVE_FIRE_NEARBY)) fire.add(position(hive));
        }
        if (!blocked.isEmpty()) {
            observed.add(observed("The front of the hive at " + list(blocked) + " is blocked, so no bee can come out. "
                    + "Clear the block in front of the hive's face."));
        }
        if (!fire.isEmpty()) {
            observed.add(observed("Fire touches the hive at " + list(fire) + ": its bees won't go in while it burns."));
        }
        long homeless = context.bees().stream().filter(bee -> bee.hive() < 0 && !bee.has(ApiaryData.BEE_UNSUPPORTED)).count();
        if (!context.fillHives() && spaces > 0 && residents + homeless > spaces) {
            observed.add(observed((residents + homeless) + " bees for " + spaces + " hive spaces: "
                    + (residents + homeless - spaces) + " can't all fit at night. Add a hive for every three bees."));
        } else if (homeless > 0) {
            observed.add(observed(homeless + (homeless == 1 ? " bee here has" : " bees here have") + " no hive. "
                    + "A bee without one finds a hive with space within 20 blocks."));
        }
        int reachableFlowers = 0, reachableRoses = 0;
        for (int index = 0; index < airspace.cellCount(); index++) {
            int flags = airspace.flagsAt(index);
            if ((flags & (BeeRules.FLOWER | BeeRules.WITHER)) == 0) continue;
            int x = airspace.xOf(index), y = airspace.yOf(index), z = airspace.zOf(index);
            if (!touchesReach(airspace, reach, x, y, z)) continue;
            if ((flags & BeeRules.WITHER) != 0) reachableRoses++;
            else if ((flags & BeeRules.FLOWER) != 0) reachableFlowers++;
        }
        if (reachableRoses > 0) {
            observed.add(observed(reachableRoses + (reachableRoses == 1 ? " wither rose" : " wither roses")
                    + " can be reached. Bees try to pollinate them and are hurt on every visit, except on Peaceful."));
        }
        if (reachableFlowers == 0 && !seed.hives().isEmpty()) {
            observed.add(observed("No flowers can be reached from the hives, so bees will wander and make no honey."));
        }
        if (result != null) {
            int died = result.totals().endDied();
            if (died > 0) modelled.add(modelled(deaths(result)));
            int forgot = result.count(EventKind.FORGOT_HIVE);
            if (forgot > 0) {
                int chasing = result.count(EventKind.FORGOT_HIVE, Activity.POLLINATE)
                        + result.count(EventKind.FORGOT_HIVE, Activity.GO_TO_FLOWER);
                modelled.add(modelled("Bees forgot their hive " + times(forgot) + " by flying 32 blocks or more from it"
                        + (chasing * 2 >= forgot ? ", mostly while visiting flowers. Keep flowers within about 22 blocks; "
                                + "flowers just past 32 blocks lure bees away." : ". Shelter the area or move flowers closer.")));
            }
            int full = result.count(EventKind.HIVE_FULL);
            if (full > 0) {
                modelled.add(modelled("A full hive turned bees away " + times(full) + ". Each hive holds three bees."));
            }
            int failed = result.count(EventKind.HOMING_FAILED) + result.count(EventKind.HOMING_STUCK);
            if (failed > 0) {
                modelled.add(modelled("Bees couldn't find a way home " + times(failed)
                        + ". Open up the space around the hive; long detours defeat their route search."));
            }
            int left = result.count(EventKind.LEFT_AREA);
            if (left > 0) {
                modelled.add(modelled("Bees flew out of the surveyed area " + times(left)
                        + "; what happens to them there isn't modelled."));
            }
            if (died == 0 && forgot == 0 && full == 0 && failed == 0 && left == 0) {
                modelled.add(modelled("No bee was lost or died in " + result.runs() + " runs of " + result.days()
                        + " days. Honey deliveries: " + result.totals().honeyDeliveries() + "."));
            } else {
                modelled.add(modelled("Honey deliveries: " + result.totals().honeyDeliveries() + " over " + result.runs()
                        + " runs of " + result.days() + " days."));
            }
        }
        if (unknownCells > 0 && context.unknownChunks() > 0) {
            observed.add(observed(context.unknownChunks() + (context.unknownChunks() == 1 ? " chunk" : " chunks")
                    + " in the survey " + (context.unknownChunks() == 1 ? "is" : "are")
                    + " unloaded or not ticking; bees going there count as leaving."));
        }
        var findings = new ArrayList<Finding>(observed);
        findings.addAll(modelled);
        return findings.size() > InspectionLimits.MAX_NOTES ? List.copyOf(findings.subList(0, InspectionLimits.MAX_NOTES)) : findings;
    }

    private static String deaths(BeeSimulation.Result result) {
        var parts = new ArrayList<String>();
        String[] names = {"wither roses", "drowning", "fire", "lava", "cactus", "stinging"};
        int[] deaths = result.deaths();
        for (int index = 0; index < deaths.length; index++) {
            if (deaths[index] > 0) parts.add(names[index] + " " + deaths[index]);
        }
        String advice = deaths[BeeSimulation.Harm.WITHER.ordinal()] > 0 ? " Remove wither roses bees can reach."
                : deaths[BeeSimulation.Harm.DROWNING.ordinal()] > 0 ? " Bees fly straight at flowers, even through water."
                : " Keep hazards away from flowers and the hive.";
        return result.totals().endDied() + (result.totals().endDied() == 1 ? " bee died" : " bees died")
                + " (" + String.join(", ", parts) + ")." + advice;
    }

    private static String position(ApiaryData.Hive hive) { return hive.x() + " " + hive.y() + " " + hive.z(); }

    private static String list(List<String> positions) {
        return positions.size() <= 2 ? String.join(" and ", positions)
                : positions.get(0) + ", " + positions.get(1) + " and " + (positions.size() - 2) + " more";
    }

    private static String times(int count) { return count == 1 ? "once" : count + " times"; }

    private static Finding observed(String text) { return new Finding(false, InspectionLimits.text(text)); }

    private static Finding modelled(String text) { return new Finding(true, InspectionLimits.text(text)); }
}
