package dev.observatory.server;

import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureCell;
import dev.observatory.model.InspectionData.EnclosureCheck;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WeakSpot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.server.pathing.LoadedTerrain;
import dev.observatory.server.pathing.WalkFlood;
import dev.observatory.server.pathing.WalkRules;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The pen beside a boundary block, traced with a resident species' own walking rules, then
 * checked for every other species found inside. Without any walking resident or selected mob
 * nearby it falls back to the fence-line flood. Read-only; advances in slices on the server
 * thread. See ADR 0021.
 */
final class EnclosureScan {
    private static final int ENTITY_SAMPLE_LIMIT = 1024;
    private static final int MAX_FLOOD_NODES = 4 * InspectionLimits.MAX_ENCLOSURE_CELLS;

    private enum Stage { TRACE, EDGES, OTHERS, FENCE_LINE, DONE }

    /** One species and age group, the member whose rules stand for it, and where members stood. */
    private static final class Profile {
        final String type;
        final boolean baby;
        Mob representative;
        final List<BlockPos> members = new ArrayList<>();
        @Nullable String unsupported;
        String basis = "most common nearby";

        Profile(String type, boolean baby, Mob representative) {
            this.type = type;
            this.baby = baby;
            this.representative = representative;
        }

        String name() {
            String name = representative.getType().getDescription().getString().toLowerCase(Locale.ROOT);
            return baby ? "baby " + name : name;
        }
    }

    /** Another species inside the pen and its own check. */
    private static final class Other {
        final Profile profile;
        @Nullable WalkRules rules;
        @Nullable WalkFlood flood;
        @Nullable PenEdges edges;
        @Nullable EnclosureCheck check;

        Other(Profile profile) { this.profile = profile; }
    }

    private final BlockPos anchor;
    @Nullable private final Direction face;
    private final int radius;
    private final LoadedTerrain terrain;
    private final WalkFlood.Bounds bounds;
    private final List<Profile> profiles = new ArrayList<>();
    private final List<Other> others = new ArrayList<>();
    private Stage stage = Stage.DONE;
    @Nullable private Profile primary;
    @Nullable private PenTrace trace;
    @Nullable private PenTrace.Choice choice;
    @Nullable private PenEdges edges;
    @Nullable private FenceLineScan fenceLine;
    private boolean retraced;
    private int otherIndex;
    private boolean complete;
    private EnclosureView view;

    EnclosureScan(ServerLevel level, BlockPos anchor, int radius, @Nullable Direction face) {
        this(level, anchor, radius, face, null);
    }

    /** {@code selected} supplies walking rules only when no walking resident is near the boundary. */
    EnclosureScan(ServerLevel level, BlockPos anchor, int radius, @Nullable Direction face, @Nullable Mob selected) {
        var sample = new WorldAreaScan.LoadedTerrain(level, null, 0);
        BlockPos base = anchor.immutable();
        if (!level.isOutsideBuildHeight(base) && level.getWorldBorder().isWithinBounds(base)) {
            var clicked = sample.getBlockState(base);
            if (!sample.hasMissingData() && anchorBlock(clicked)) {
                for (int i = 0; i < 3 && anchorBlock(sample.getBlockState(base.below())); i++) base = base.below();
            }
        }
        this.anchor = base;
        this.face = face;
        this.radius = Math.clamp(radius, 1, InspectionLimits.MAX_ENCLOSURE_RADIUS);
        this.terrain = new LoadedTerrain(level);
        this.bounds = new WalkFlood.Bounds(base.getX(), base.getZ(), this.radius,
                base.getY() - this.radius, base.getY() + this.radius);

        if (level.isOutsideBuildHeight(base) || !level.getWorldBorder().isWithinBounds(base)) {
            finish(EnclosureStatus.UNKNOWN, "This boundary position is unavailable.");
            return;
        }
        sample.beginSample();
        BlockState state = sample.getBlockState(base);
        if (sample.hasMissingData() || !anchorBlock(state)) {
            finish(EnclosureStatus.UNKNOWN, "Choose a loaded fence, wall, or closed fence gate.");
            return;
        }
        view = result(EnclosureStatus.SCANNING, List.of(), List.of(), 0, "Finding the enclosure.", List.of(), List.of());
        gather(level, selected);
        primary = profiles.stream().filter(profile -> profile.unsupported == null).findFirst().orElse(null);
        if (primary == null) {
            fenceLine = new FenceLineScan(base, this.radius, face);
            stage = Stage.FENCE_LINE;
        } else {
            trace = new PenTrace(WalkRules.of(primary.representative, terrain), base, face, bounds, MAX_FLOOD_NODES);
            stage = Stage.TRACE;
        }
    }

    static boolean anchorBlock(BlockState state) {
        if (state.getBlock() instanceof FenceGateBlock) return !state.getValue(FenceGateBlock.OPEN);
        return state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS);
    }

    /** Animals and villagers: the residents a pen is built for. */
    static boolean resident(Mob mob) {
        return mob.isAlive() && (mob instanceof Animal || mob instanceof AbstractVillager);
    }

    boolean complete() { return complete; }
    EnclosureView snapshot() { return view; }

    void advance(ServerLevel level, long deadline, int maxSteps) {
        while (!complete && System.nanoTime() < deadline) {
            switch (stage) {
                case FENCE_LINE -> {
                    fenceLine.advance(level, deadline, maxSteps);
                    var line = fenceLine.result();
                    if (line == null) return;
                    finishFenceLine(level, line);
                }
                case TRACE -> {
                    trace.advance(deadline, maxSteps);
                    if (!trace.complete()) return;
                    afterTrace();
                }
                case EDGES -> {
                    edges.advance(deadline, maxSteps);
                    if (!edges.complete()) return;
                    afterEdges();
                }
                case OTHERS -> {
                    if (!advanceOthers(deadline, maxSteps)) return;
                    finishEnclosed(level);
                }
                case DONE -> complete = true;
            }
        }
    }

    private void gather(ServerLevel level, @Nullable Mob selected) {
        AABB box = new AABB(anchor).inflate(radius, radius, radius);
        var sample = new ArrayList<Mob>();
        level.getEntities(EntityTypeTest.forClass(Mob.class), box, EnclosureScan::resident, sample, ENTITY_SAMPLE_LIMIT);
        Vec3 center = Vec3.atCenterOf(anchor);
        var groups = new LinkedHashMap<String, Profile>();
        for (Mob mob : sample) {
            String type = typeId(mob);
            boolean baby = mob.isBaby();
            Profile profile = groups.computeIfAbsent(type + (baby ? "#baby" : ""), key -> new Profile(type, baby, mob));
            profile.members.add(mob.blockPosition().immutable());
            if (mob.distanceToSqr(center) < profile.representative.distanceToSqr(center)) profile.representative = mob;
        }
        for (Profile profile : groups.values()) profile.unsupported = unsupported(profile.representative);
        profiles.addAll(groups.values());
        profiles.sort(Comparator.<Profile>comparingInt(profile -> profile.unsupported == null ? 0 : 1)
                .thenComparing(Comparator.<Profile>comparingInt(profile -> profile.members.size()).reversed())
                .thenComparing(profile -> profile.baby)
                .thenComparing(profile -> profile.type));
        boolean anySupported = profiles.stream().anyMatch(profile -> profile.unsupported == null);
        if (!anySupported && selected != null && unsupported(selected) == null) {
            var chosen = new Profile(typeId(selected), selected.isBaby(), selected);
            chosen.basis = "the mob you selected";
            profiles.addFirst(chosen);
        }
    }

    @Nullable
    private static String unsupported(Mob mob) {
        try {
            return WalkRules.unsupported(mob);
        } catch (RuntimeException failure) {
            ScanFailures.report("enclosure walking rules", ScanFailures.describe(mob), failure);
            return "its movement couldn't be read safely";
        }
    }

    private void afterTrace() {
        choice = trace.choose();
        var flood = choice.flood();
        if (flood != null && flood.failure() != null) {
            ScanFailures.report("enclosure walking rules", anchor.toShortString(), flood.failure());
        }
        if (choice.kind() == PenTrace.Kind.CLOSED && !retraced) {
            // The pen's own residents decide its rules. Retrace once if another species is the majority inside.
            Profile majority = majorityInside(footprint(flood, trace.rules().width()));
            if (majority != null && majority != primary) {
                retraced = true;
                majority.basis = "most common inside";
                primary = majority;
                trace = new PenTrace(WalkRules.of(majority.representative, terrain), anchor, face, bounds, MAX_FLOOD_NODES);
                return;
            }
        }
        switch (choice.kind()) {
            case CLOSED -> {
                edges = new PenEdges(trace.rules(), flood, true, InspectionLimits.MAX_ENCLOSURE_EDGES);
                stage = Stage.EDGES;
            }
            case OPEN -> finishOpen();
            case AMBIGUOUS -> finishPrimary(EnclosureStatus.AMBIGUOUS,
                    "This boundary touches multiple pens. Click a face towards one pen or choose an outer fence.");
            case UNKNOWN -> finishPrimary(EnclosureStatus.UNKNOWN, flood != null
                    && flood.outcome() == WalkFlood.Outcome.TOO_LARGE
                    ? "The walkable area is too large to check within the scan's limits."
                    : "Some boundary terrain is unavailable or couldn't be read. A closed area could not be verified.");
            case NO_GROUND -> finishPrimary(EnclosureStatus.UNKNOWN,
                    "No ground beside this boundary where " + article(primary.name()) + " could stand.");
        }
    }

    @Nullable
    private Profile majorityInside(LongSet cells) {
        Profile best = null;
        int bestCount = 0, primaryCount = 0;
        for (Profile profile : profiles) {
            if (profile.unsupported != null) continue;
            int count = (int) profile.members.stream().filter(member -> inPen(cells, member)).count();
            if (profile == primary) primaryCount = count;
            if (count > bestCount) {
                best = profile;
                bestCount = count;
            }
        }
        return best != null && bestCount > primaryCount ? best : null;
    }

    private void afterEdges() {
        var cells = edges.cells();
        if (cells.size() > InspectionLimits.MAX_ENCLOSURE_CELLS) {
            finishPrimary(EnclosureStatus.UNKNOWN, "The pen is too large to show within the scan's limits.");
            return;
        }
        for (Profile profile : profiles) {
            if (profile == primary || others.size() >= InspectionLimits.MAX_ENCLOSURE_CHECKS - 1) continue;
            if (profile.members.stream().anyMatch(member -> inPen(cells, member))) others.add(new Other(profile));
        }
        stage = Stage.OTHERS;
    }

    /** Runs each other species' own flood from where one of its members stands. */
    private boolean advanceOthers(long deadline, int maxSteps) {
        while (otherIndex < others.size()) {
            if (System.nanoTime() >= deadline) return false;
            Other other = others.get(otherIndex);
            Profile profile = other.profile;
            if (profile.unsupported != null) {
                other.check = check(profile, EnclosureStatus.UNKNOWN, "Not checked: " + profile.unsupported + ".", null);
            } else if (other.flood == null) {
                other.rules = WalkRules.of(profile.representative, terrain);
                var start = profile.members.stream().filter(member -> inPen(edges.cells(), member))
                        .map(member -> PenTrace.startAt(other.rules, member)).filter(java.util.Objects::nonNull)
                        .findFirst().orElse(null);
                if (start == null) {
                    other.check = check(profile, EnclosureStatus.UNKNOWN, "No standable position found for its rules.", null);
                } else {
                    other.flood = new WalkFlood(other.rules, start, bounds, MAX_FLOOD_NODES);
                    continue;
                }
            } else if (!other.flood.complete()) {
                other.flood.advance(deadline, maxSteps);
                if (!other.flood.complete()) return false;
                if (other.flood.failure() != null) {
                    ScanFailures.report("enclosure walking rules", ScanFailures.describe(profile.representative),
                            other.flood.failure());
                }
                if (other.flood.outcome() == WalkFlood.Outcome.CLOSED) {
                    other.edges = new PenEdges(other.rules, other.flood, false, 0);
                }
                continue;
            } else if (other.edges != null && !other.edges.complete()) {
                other.edges.advance(deadline, maxSteps);
                if (!other.edges.complete()) return false;
                continue;
            } else {
                other.check = otherCheck(other);
            }
            otherIndex++;
        }
        return true;
    }

    private EnclosureCheck otherCheck(Other other) {
        Profile profile = other.profile;
        return switch (other.flood.outcome()) {
            case CLOSED -> {
                EnclosureStatus status = status(other.edges.counts());
                yield check(profile, status, switch (status) {
                    case CLOSED -> "Closed.";
                    case CLOSED_TO_WANDERING -> "Won't walk out, but relies on " + reliance(other.edges.counts()) + ".";
                    default -> "Unknown: some boundary terrain is unavailable.";
                }, null);
            }
            case ESCAPED -> escapeCheck(profile, other.rules, other.flood, "Can walk out");
            case TOO_LARGE -> check(profile, EnclosureStatus.UNKNOWN, "Unknown: its walkable area is too large to check.", null);
            default -> check(profile, EnclosureStatus.UNKNOWN, "Unknown: some terrain is unavailable or couldn't be read.", null);
        };
    }

    private void finishOpen() {
        String who = capitalize(article(primary.name()));
        var check = escapeCheck(primary, trace.rules(), choice.flood(), who + " can walk out");
        String note = check.note() + " The red line shows the shortest way out. Checked with "
                + primary.name() + " walking rules (" + primary.basis + ").";
        done(result(EnclosureStatus.OPEN, List.of(), List.of(), 0, note, List.of(), List.of(check)));
    }

    private EnclosureCheck escapeCheck(Profile profile, WalkRules rules, WalkFlood flood, String lead) {
        var escape = EscapeRoute.of(rules, flood.escapeRoute());
        return check(profile, EnclosureStatus.OPEN, lead + ": " + escape.how() + ".", escape.points(), escape.spots());
    }

    private void finishPrimary(EnclosureStatus status, String note) {
        String full = note + " Checked with " + primary.name() + " walking rules (" + primary.basis + ").";
        done(result(status, List.of(), List.of(), 0, full, List.of(), List.of(check(primary, status, note, null))));
    }

    private void finishEnclosed(ServerLevel level) {
        EnclosureStatus status = status(edges.counts());
        var cells = edges.cells();
        var roster = roster(level, cells);
        String name = primary.name();
        String note = switch (status) {
            case CLOSED -> "Every edge stops movement: fences, walls, closed gates or climbs too high.";
            case CLOSED_TO_WANDERING -> capitalize(article(name)) + " won't walk out, but some edges only stop its path choice: "
                    + reliance(edges.counts()) + ". A pushed or led animal can still cross them.";
            default -> "Some boundary terrain is unavailable. A closed area could not be verified.";
        };
        note += " Checked with " + name + " walking rules (" + primary.basis + ")."
                + (edges.truncated() ? " Some edges are omitted." : "");
        var checks = new ArrayList<EnclosureCheck>();
        String summary = switch (status) {
            case CLOSED -> "Closed.";
            case CLOSED_TO_WANDERING -> "Won't walk out, but relies on " + reliance(edges.counts()) + ".";
            default -> "Unknown: some boundary terrain is unavailable.";
        };
        checks.add(withInside(check(primary, status, summary, null), roster.counts()));
        for (Other other : others) checks.add(withInside(other.check, roster.counts()));
        var animals = status.enclosed() ? roster.animals() : List.<EnclosureAnimal>of();
        int total = status.enclosed() ? roster.total() : 0;
        String rosterNote = roster.capped() ? " The resident list is incomplete." : "";
        done(result(status, cellList(cells), animals, total, note + rosterNote, sorted(edges.edges()), checks));
    }

    private void finishFenceLine(ServerLevel level, FenceLineScan.Result line) {
        if (line.status() != EnclosureStatus.CLOSED) {
            done(result(line.status(), List.of(), List.of(), 0, line.note(), List.of(), List.of()));
            return;
        }
        var cells = new LongOpenHashSet();
        for (BlockPos cell : line.interior()) cells.add(cell.asLong());
        var roster = roster(level, cells);
        String note = line.note() + (roster.capped() ? " The resident list is incomplete." : "");
        done(result(EnclosureStatus.CLOSED, cellList(cells), roster.animals(), roster.total(), note,
                sorted(line.edges()), List.of()));
    }

    private record Roster(List<EnclosureAnimal> animals, int total, boolean capped, Map<String, Integer> counts) {}

    private Roster roster(ServerLevel level, LongSet cells) {
        int minX = anchor.getX(), minY = anchor.getY(), minZ = anchor.getZ();
        int maxX = minX, maxY = minY, maxZ = minZ;
        for (long cell : cells) {
            minX = Math.min(minX, BlockPos.getX(cell));
            minY = Math.min(minY, BlockPos.getY(cell));
            minZ = Math.min(minZ, BlockPos.getZ(cell));
            maxX = Math.max(maxX, BlockPos.getX(cell));
            maxY = Math.max(maxY, BlockPos.getY(cell));
            maxZ = Math.max(maxZ, BlockPos.getZ(cell));
        }
        AABB box = new AABB(minX, minY - 1, minZ, maxX + 1.0, maxY + 2.0, maxZ + 1.0);
        var sample = new ArrayList<Mob>();
        level.getEntities(EntityTypeTest.forClass(Mob.class), box, EnclosureScan::resident, sample, ENTITY_SAMPLE_LIMIT);
        boolean sampleCapped = sample.size() == ENTITY_SAMPLE_LIMIT;
        sample.removeIf(mob -> !inPen(cells, mob.blockPosition()));
        int total = sample.size();
        Map<String, Integer> counts = sample.stream()
                .collect(Collectors.toMap(EnclosureScan::groupKey, mob -> 1, Integer::sum));
        if (total > InspectionLimits.MAX_ENCLOSURE_ANIMALS) {
            // Retain available breeding candidates when a mixed pen exceeds the list size.
            sample.sort(Comparator.comparing(mob -> mob.getClass() != Horse.class));
        }
        int limit = Math.min(total, InspectionLimits.MAX_ENCLOSURE_ANIMALS);
        var animals = new ArrayList<EnclosureAnimal>(limit);
        for (Mob mob : sample.subList(0, limit)) {
            var pos = mob.position();
            BlockPos target = MobInspector.movementTarget(mob);
            animals.add(new EnclosureAnimal(mob.getUUID(), mob.getId(), InspectionLimits.text(mob.getName().getString()),
                    InspectionLimits.text(typeId(mob)), new Point(pos.x, pos.y, pos.z),
                    mob instanceof AgeableMob ageable ? ageable.getAge() : 0, HorseInspector.sample(mob),
                    mob instanceof Animal animal ? Math.max(0, animal.getInLoveTime()) : 0,
                    InspectionLimits.text(MobInspector.movementSummary(mob)),
                    target != null && !inPen(cells, target)));
        }
        animals.sort(Comparator.comparing(EnclosureAnimal::type).thenComparing(EnclosureAnimal::name)
                .thenComparing(EnclosureAnimal::id));
        boolean capped = total > limit || sampleCapped;
        return new Roster(animals, Math.min(total, InspectionLimits.MAX_ENCLOSURE_ANIMALS + 1), capped, counts);
    }

    private static String groupKey(Mob mob) { return typeId(mob) + (mob.isBaby() ? "#baby" : ""); }

    private static EnclosureCheck withInside(EnclosureCheck check, Map<String, Integer> counts) {
        int inside = counts.getOrDefault(check.type() + (check.baby() ? "#baby" : ""), 0);
        return new EnclosureCheck(check.type(), check.baby(), inside, check.status(), check.note(), check.route(), check.spots());
    }

    private EnclosureCheck check(Profile profile, EnclosureStatus status, String note, @Nullable List<BlockPoint> route) {
        return check(profile, status, note, route == null ? List.of() : route, List.of());
    }

    private EnclosureCheck check(Profile profile, EnclosureStatus status, String note, List<BlockPoint> route,
            List<WeakSpot> spots) {
        String text = status == EnclosureStatus.UNKNOWN && profile.unsupported != null ? note : longJump(profile, note);
        return new EnclosureCheck(InspectionLimits.text(profile.type), profile.baby, 0, status,
                InspectionLimits.text(text), route, spots);
    }

    /** Goats and frogs also leap to spots their walking rules never consider. */
    private static String longJump(Profile profile, String note) {
        var memories = profile.representative.getBrain().getMemories();
        return memories.containsKey(MemoryModuleType.LONG_JUMP_COOLDOWN_TICKS)
                ? note + " It can also long-jump, which this walking check doesn't cover." : note;
    }

    private static EnclosureStatus status(Map<BarrierKind, Integer> counts) {
        if (counts.containsKey(BarrierKind.UNKNOWN)) return EnclosureStatus.UNKNOWN;
        return counts.keySet().stream().allMatch(BarrierKind::physical)
                ? EnclosureStatus.CLOSED : EnclosureStatus.CLOSED_TO_WANDERING;
    }

    /** The AI-only edge kinds, most frequent first. */
    private static String reliance(Map<BarrierKind, Integer> counts) {
        return counts.entrySet().stream().filter(entry -> !entry.getKey().physical())
                .sorted(Map.Entry.<BarrierKind, Integer>comparingByValue().reversed())
                .map(entry -> switch (entry.getKey()) {
                    case DROP -> "a drop deeper than it will fall";
                    case RAIL -> "rails";
                    case HAZARD -> "harmful blocks such as berry bushes, cactus or fire";
                    default -> "blocks its rules avoid";
                })
                .collect(Collectors.joining(", "));
    }

    private static LongOpenHashSet footprint(WalkFlood flood, int width) {
        var cells = new LongOpenHashSet();
        for (long node : flood.nodes()) {
            int x = BlockPos.getX(node), y = BlockPos.getY(node), z = BlockPos.getZ(node);
            for (int dx = 0; dx < width; dx++) {
                for (int dz = 0; dz < width; dz++) cells.add(BlockPos.asLong(x + dx, y, z + dz));
            }
        }
        return cells;
    }

    /** Whether a block position lies in the area, allowing one block for slabs, paths and step-ups. */
    private static boolean inPen(LongSet cells, BlockPos pos) {
        for (int dy = -1; dy <= 1; dy++) {
            if (cells.contains(BlockPos.asLong(pos.getX(), pos.getY() + dy, pos.getZ()))) return true;
        }
        return false;
    }

    private static List<EnclosureCell> cellList(LongSet cells) {
        return cells.longStream().mapToObj(cell -> new EnclosureCell(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)))
                .sorted(Comparator.comparingInt(EnclosureCell::x).thenComparingInt(EnclosureCell::z)
                        .thenComparingInt(EnclosureCell::y))
                .toList();
    }

    private static List<EnclosureEdge> sorted(List<EnclosureEdge> edges) {
        return edges.stream().sorted(Comparator.comparingInt(EnclosureEdge::x).thenComparingInt(EnclosureEdge::z)
                .thenComparingInt(EnclosureEdge::y).thenComparingInt(EnclosureEdge::side)).toList();
    }

    private static String typeId(Mob mob) { return BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString(); }

    private static String article(String noun) {
        return (noun.isEmpty() || "aeiou".indexOf(noun.charAt(0)) < 0 ? "a " : "an ") + noun;
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private void finish(EnclosureStatus status, String note) {
        done(result(status, List.of(), List.of(), 0, note, List.of(), List.of()));
    }

    private void done(EnclosureView result) {
        view = result;
        complete = true;
        stage = Stage.DONE;
        // A finished result can stay visible for minutes; keep only the view.
        terrain.release();
        trace = null;
        edges = null;
        fenceLine = null;
        others.clear();
        profiles.clear();
    }

    private EnclosureView result(EnclosureStatus status, List<EnclosureCell> cells, List<EnclosureAnimal> animals,
            int total, String note, List<EnclosureEdge> edgeList, List<EnclosureCheck> checks) {
        return new EnclosureView(status, new Point(anchor.getX(), anchor.getY(), anchor.getZ()), cells, animals, total,
                InspectionLimits.text(note), 0, 0, edgeList, checks);
    }

}
