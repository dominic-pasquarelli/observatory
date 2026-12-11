package dev.observatory.server;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.WanderData;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.Sampler;
import dev.observatory.model.WanderData.Status;
import dev.observatory.model.WanderData.View;
import dev.observatory.server.pathing.LoadedTerrain;
import dev.observatory.server.pathing.WalkFlood;
import dev.observatory.server.pathing.WalkRules;
import dev.observatory.server.pathing.WanderSampler;
import dev.observatory.wander.WanderGrid;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Mob;

/**
 * The wander check for one mob. See docs/WANDER_ODDS.md.
 *
 * <p>On the server thread, in slices: map the standing spots the mob can walk to in a box
 * around it ({@link WalkFlood}), then where every random draw in reach of those spots lands
 * ({@link WanderSampler}). The counting that turns those into odds runs on the model worker,
 * with only immutable copies. Nothing here moves the mob, touches its navigation or brain, or
 * draws from its random source.
 */
final class WanderScan {
    private static final int FLOOD_STEPS_PER_SLICE = 4096;

    private enum Phase { AREA, SAMPLE, MODEL }

    private final UUID mob;
    private final String type;
    private final BlockPos start;
    private final int radius;
    @Nullable private final WanderRule next, area;
    @Nullable private final ServerLevel level;
    @Nullable private final LoadedTerrain terrain;
    @Nullable private final WalkRules rules;
    @Nullable private WalkFlood flood;
    @Nullable private WanderSampler land, exact;
    private final List<String> notes = new ArrayList<>();
    private Phase phase = Phase.AREA;
    private volatile View result;
    private volatile boolean cancelled;

    private WanderScan(UUID mob, String type, BlockPos start, View result) {
        this.mob = mob;
        this.type = type;
        this.start = start;
        this.radius = 0;
        this.next = this.area = null;
        this.level = null;
        this.terrain = null;
        this.rules = null;
        this.result = result;
    }

    private WanderScan(ServerLevel level, Mob mob, int radius, WanderRule next, WanderRule area) {
        this.mob = mob.getUUID();
        this.type = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString();
        this.start = mob.blockPosition();
        this.radius = Math.clamp(radius, Math.max(area.horizontal(), next.horizontal()) + 2, InspectionLimits.MAX_WANDER_RADIUS);
        this.next = next;
        this.area = area;
        this.level = level;
        this.terrain = new LoadedTerrain(level);
        this.rules = WalkRules.of(mob, terrain);
        if (rules == null) throw new IllegalStateException("wander rules accepted a mob the walking rules refuse");
        var bounds = new WalkFlood.Bounds(start.getX(), start.getZ(), this.radius,
                start.getY() - InspectionLimits.WANDER_BELOW, start.getY() + InspectionLimits.WANDER_ABOVE);
        flood = WalkFlood.mapping(rules, rules.start(start.getX(), start.getY(), start.getZ()), bounds,
                InspectionLimits.MAX_WANDER_AREA);
        if (next.note() != null) notes.add(next.note());
        if (!next.supported()) notes.add("Next pick not drawn: " + next.unsupported());
    }

    static WanderScan unavailable(UUID mob, String type, BlockPos at, Status status, String note) {
        return new WanderScan(mob, type, at, View.unavailable(status, mob, type, point(at), note));
    }

    static WanderScan of(ServerLevel level, Mob mob, int radius) {
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString();
        WanderRule area = WanderRule.area(level, mob);
        if (!area.supported()) return unavailable(mob.getUUID(), type, mob.blockPosition(), Status.UNSUPPORTED, area.unsupported());
        return new WanderScan(level, mob, radius, WanderRule.next(level, mob), area);
    }

    BlockPos anchor() { return start; }

    UUID mob() { return mob; }

    boolean running() { return result == null; }

    void cancel() {
        cancelled = true;
        if (terrain != null) terrain.release();
    }

    /** Server thread: maps the area, then samples draws, until the deadline. */
    void advance(long deadline) {
        if (result != null || cancelled || phase == Phase.MODEL) return;
        if (phase == Phase.AREA) {
            while (!flood.complete() && System.nanoTime() < deadline) flood.advance(deadline, FLOOD_STEPS_PER_SLICE);
            if (!flood.complete()) return;
            startSampling();
        }
        if (phase == Phase.SAMPLE) {
            if (land != null) land.advance(deadline);
            if (exact != null && (land == null || land.complete())) exact.advance(deadline);
            if ((land == null || land.complete()) && (exact == null || exact.complete())) startModel();
        }
    }

    private int reachH() { return Math.max(next.supported() ? next.horizontal() : 0, area.horizontal()); }
    private int reachV() { return Math.max(next.supported() ? next.vertical() : 0, area.vertical()); }

    private void startSampling() {
        // Every start's draw box, with room for a wide body's centre past its footprint corner.
        int h = reachH() + 2, v = reachV();
        int minX = start.getX() - radius - h, minZ = start.getZ() - radius - h;
        int minY = start.getY() - InspectionLimits.WANDER_BELOW - v;
        int size = 2 * (radius + h) + 1, height = InspectionLimits.WANDER_BELOW + InspectionLimits.WANDER_ABOVE + 2 * v + 1;
        boolean needLand = uses(Sampler.LAND), needExact = uses(Sampler.EXACT);
        if (needLand) land = new WanderSampler(rules, true, minX, minY, minZ, size, height, size);
        if (needExact) exact = new WanderSampler(rules, false, minX, minY, minZ, size, height, size);
        phase = Phase.SAMPLE;
    }

    private boolean uses(Sampler sampler) {
        for (WanderRule rule : new WanderRule[] {next, area}) {
            if (!rule.supported()) continue;
            if (rule.sampler() == sampler || sampler == Sampler.EXACT && (rule.exactShare() > 0 || rule.fallback())) return true;
        }
        return false;
    }

    /** Freezes what the model needs, still on the server thread, then hands it off. */
    private void startModel() {
        phase = Phase.MODEL;
        int width = rules.width();
        int[] starts = areaStarts(width);
        // Targets from either sampler, keyed by block, with what the flood says of reaching them.
        var reach = new Long2IntOpenHashMap();
        for (WanderSampler sampler : new WanderSampler[] {land, exact}) {
            if (sampler == null) continue;
            for (int i = 0; i < sampler.targetCount(); i++) reach.putIfAbsent(sampler.target(i), reachFlags(sampler.target(i)));
        }
        var costs = new Long2IntOpenHashMap();
        int capped = 0;
        for (long node : flood.nodes()) {
            int x = BlockPos.getX(node), y = BlockPos.getY(node), z = BlockPos.getZ(node);
            float malus = rules.malus(rules.bodyType(x, y, z));
            if (malus > 0) costs.put(node, (int) Math.min(255, Math.ceil(malus)));
            if (malus > 255) capped++;
        }
        if (land != null && land.unknownColumns() > 0 || exact != null && exact.unknownColumns() > 0) {
            notes.add("Some draws land in chunks that aren't loaded; they count as no pick.");
        }
        if (flood.outcome() == WalkFlood.Outcome.TOO_LARGE) {
            notes.add("The walkable area is larger than " + InspectionLimits.MAX_WANDER_AREA + " spots; the area pull covers only part of it.");
        }
        if (capped > 0) notes.add(capped + " spots cost more than 255, drawn as 255.");
        var job = new Model(mob, type, radius, land == null ? null : land.grid(), targets(land), exact == null ? null : exact.grid(), targets(exact),
                next, area, start, starts, reach, costs, List.copyOf(notes));
        terrain.release();
        boolean queued = ModelWorker.submit(() -> {
            try {
                View view = job.run(() -> cancelled);
                if (view != null && !cancelled) result = view;
            } catch (RuntimeException failure) {
                ScanFailures.report("wander model", start.toShortString(), failure);
                if (!cancelled) result = View.unavailable(Status.UNKNOWN, mob, type, point(start),
                        "The wander model stopped on an error; the server log has details.");
            }
        });
        if (!queued) result = View.unavailable(Status.UNKNOWN, mob, type, point(start),
                "The server is busy with other models. Try again in a moment.");
    }

    /** Standing spots the area pull averages over: walkable, dry, and for villagers in the village. */
    private int[] areaStarts(int width) {
        var starts = new IntArrayList();
        var village = new Long2IntOpenHashMap();
        village.defaultReturnValue(-1);
        int skippedWater = 0, skippedOutside = 0;
        var pos = new BlockPos.MutableBlockPos();
        for (long node : flood.nodes()) {
            int x = BlockPos.getX(node) + width / 2, y = BlockPos.getY(node), z = BlockPos.getZ(node) + width / 2;
            if (terrain.getFluidState(pos.set(x, y, z)).is(FluidTags.WATER)) {
                skippedWater++;
                continue;
            }
            if (area.source() == WanderData.Source.VILLAGER_IDLE) {
                long section = SectionPos.asLong(pos);
                int inside = village.get(section);
                if (inside < 0) village.put(section, inside = WanderRule.inVillage(level, pos) ? 1 : 0);
                if (inside == 0) {
                    skippedOutside++;
                    continue;
                }
            }
            starts.add(x);
            starts.add(y);
            starts.add(z);
        }
        if (skippedWater > 0) notes.add(skippedWater + " spots in water are left out of the area pull.");
        if (skippedOutside > 0) notes.add(skippedOutside + " spots outside the village are left out of the area pull; there"
                + " villagers head back toward the village.");
        return starts.toIntArray();
    }

    private int reachFlags(long target) {
        int x = BlockPos.getX(target), y = BlockPos.getY(target), z = BlockPos.getZ(target);
        boolean inside = Math.abs(x - start.getX()) <= radius && Math.abs(z - start.getZ()) <= radius
                && y >= start.getY() - InspectionLimits.WANDER_BELOW && y <= start.getY() + InspectionLimits.WANDER_ABOVE;
        if (flood.contains(target)) return WanderData.CELL_WALKABLE;
        if ((next.supported() ? next.accuracy() : area.accuracy()) > 0) {
            for (var side : net.minecraft.core.Direction.values()) {
                if (flood.contains(BlockPos.offset(target, side))) return 0;
            }
        }
        boolean unknown = WanderRule.climbs(rules.mob()) || !inside || flood.outcome() == WalkFlood.Outcome.UNKNOWN || flood.outcome() == WalkFlood.Outcome.TOO_LARGE
                || terrain.nearAbsent(x, z, rules.width() + 2);
        return unknown ? WanderData.CELL_REACH_UNKNOWN : WanderData.CELL_UNREACHABLE;
    }

    private static long[] targets(@Nullable WanderSampler sampler) {
        if (sampler == null) return new long[0];
        var keys = new long[sampler.targetCount()];
        for (int i = 0; i < keys.length; i++) keys[i] = sampler.target(i);
        return keys;
    }

    View snapshot() {
        View done = result;
        if (done != null) return done;
        int progress = switch (phase) {
            case AREA -> Math.min(39, flood.size() * 40 / Math.max(1, (2 * radius + 1) * (2 * radius + 1)));
            case SAMPLE -> 40 + (int) (40 * ((land == null ? 1 : land.progress()) + (exact == null ? 1 : exact.progress())) / 2);
            case MODEL -> 85;
        };
        return new View(Status.SCANNING, 0, 0, mob, type, area.data(), next.data(), point(start), radius, progress, 0, 0, 0, 0,
                0, 0, 0, List.of(), 0, List.of());
    }

    private static Point point(BlockPos pos) { return new Point(pos.getX(), pos.getY(), pos.getZ()); }

    /** Immutable inputs for the model worker. */
    private record Model(UUID mob, String type, int radius, @Nullable WanderGrid land, long[] landTargets, @Nullable WanderGrid exact, long[] exactTargets,
            WanderRule next, WanderRule area, BlockPos start, int[] starts, Long2IntOpenHashMap reach,
            Long2IntOpenHashMap costs, List<String> notes) {

        @Nullable
        View run(java.util.function.BooleanSupplier cancelled) {
            var nextOdds = new Long2DoubleOpenHashMap();
            var pullOdds = new Long2DoubleOpenHashMap();
            double nextNone = 0, nextUnknown = 0, pullNone = 0;
            int startCount = starts.length / 3;
            if (next.supported()) {
                for (var part : parts(next)) {
                    var pick = part.grid.next(start.getX(), start.getY(), start.getZ(), next.horizontal(), next.vertical());
                    for (int t = 0; t < pick.odds().length; t++) nextOdds.addTo(part.targets[t], part.weight * pick.odds()[t]);
                    nextNone += part.weight * pick.none();
                    nextUnknown += part.weight * pick.unknown();
                }
                if (next.fallback()) {
                    // WaterAvoidingRandomStrollGoal in water: when no land draw works, the plain stroll's pick.
                    var pick = exact.next(start.getX(), start.getY(), start.getZ(), WanderRule.FALLBACK_HORIZONTAL, WanderRule.FALLBACK_VERTICAL);
                    double failed = nextNone;
                    for (int t = 0; t < pick.odds().length; t++) nextOdds.addTo(exactTargets[t], failed * pick.odds()[t]);
                    nextNone = failed * pick.none();
                    nextUnknown = Math.max(nextUnknown, pick.unknown());
                }
            }
            if (cancelled.getAsBoolean()) return null;
            for (var part : parts(area)) {
                var pull = part.grid.area(starts, area.horizontal(), area.vertical());
                for (int t = 0; t < pull.pull().length; t++) pullOdds.addTo(part.targets[t], part.weight * pull.pull()[t]);
                pullNone += part.weight * pull.none();
                if (cancelled.getAsBoolean()) return null;
            }
            double nextScale = max(nextOdds), pullScale = max(pullOdds);
            double unreachable = 0;
            var keys = new LongOpenHashSet();
            for (var entry : nextOdds.long2DoubleEntrySet()) {
                if (entry.getDoubleValue() > 0) keys.add(entry.getLongKey());
                if ((reach.get(entry.getLongKey()) & WanderData.CELL_UNREACHABLE) != 0) unreachable += entry.getDoubleValue();
            }
            for (var entry : pullOdds.long2DoubleEntrySet()) if (entry.getDoubleValue() > 0) keys.add(entry.getLongKey());
            keys.addAll(costs.keySet());
            var ranked = new ArrayList<Cell>(keys.size());
            for (long key : keys) {
                int flags = reach.containsKey(key) ? reach.get(key) : WanderData.CELL_WALKABLE;
                ranked.add(new Cell(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key),
                        WanderData.scaled(nextOdds.get(key), nextScale), WanderData.scaled(pullOdds.get(key), pullScale),
                        costs.get(key), flags));
            }
            int all = ranked.size();
            if (all > InspectionLimits.MAX_WANDER_CELLS) {
                ranked.sort(Comparator.comparingInt((Cell cell) -> Math.max(cell.next(), cell.pull())).reversed()
                        .thenComparing(Comparator.comparingInt(Cell::cost).reversed()));
                ranked.subList(InspectionLimits.MAX_WANDER_CELLS, all).clear();
            }
            var allNotes = new ArrayList<>(notes);
            if (all > InspectionLimits.MAX_WANDER_CELLS) allNotes.add(0, "Only the " + InspectionLimits.MAX_WANDER_CELLS
                    + " spots with the highest odds are drawn.");
            if (startCount == 0) allNotes.add(0, "No standing spot here counts toward the area pull.");
            if (allNotes.size() > InspectionLimits.MAX_WANDER_NOTES) allNotes.subList(InspectionLimits.MAX_WANDER_NOTES, allNotes.size()).clear();
            allNotes.replaceAll(InspectionLimits::text);
            return new View(Status.READY, 0, 0, mob, type, area.data(), next.data(),
                    new Point(start.getX(), start.getY(), start.getZ()), radius, 100,
                    (float) nextScale, fraction(next.supported() ? nextNone : 0), fraction(unreachable), fraction(nextUnknown),
                    (float) pullScale, fraction(pullNone), startCount, ranked, all, allNotes);
        }

        private record Part(WanderGrid grid, long[] targets, double weight) {}

        private List<Part> parts(WanderRule rule) {
            if (rule.sampler() == Sampler.EXACT) return List.of(new Part(exact, exactTargets, 1));
            if (rule.exactShare() <= 0) return List.of(new Part(land, landTargets, 1));
            return List.of(new Part(land, landTargets, 1 - rule.exactShare()), new Part(exact, exactTargets, rule.exactShare()));
        }

        private static double max(Long2DoubleOpenHashMap odds) {
            double largest = 0;
            for (double value : odds.values()) largest = Math.max(largest, value);
            return Math.min(1, largest);
        }

        private static float fraction(double value) { return (float) Math.clamp(value, 0, 1); }
    }
}
