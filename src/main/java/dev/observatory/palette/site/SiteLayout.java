package dev.observatory.palette.site;

import dev.observatory.palette.BlockPattern;
import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.PatternNoise;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A site plan worked out for what stands in its box: for each position, whether it is kept, left
 * alone or gets a block, which role it plays and which block. Pure and immutable.
 *
 * <p>Which positions are styled, in order:
 * <ol>
 *   <li>Painted positions do what the paint says.</li>
 *   <li>Positions the client hasn't loaded are unknown and left alone.</li>
 *   <li>Blocks of a kept kind are kept.</li>
 *   <li>Plain full cubes are styled. Air and other blocks, such as torches, slabs or machines, are
 *       left alone unless painted.</li>
 * </ol>
 * A styled position takes its painted role, or else {@link Role#ACCENT} within the guide's ring of
 * a kept block, {@link Role#TRIM} within its trim width of a surface's edge, {@link Role#PATTERN}
 * where the preset says, and {@link Role#BASE} elsewhere. A partial blend then leaves some
 * unpainted positions as they are.
 */
public final class SiteLayout {
    public enum Action {
        /** Nothing is planned here: air, a block that isn't a surface, painted to leave, or blended out. */
        LEAVE,
        /** A kept block. */
        KEEP,
        /** A block is planned here. */
        PLACE,
        /** The client hasn't loaded this position. */
        UNKNOWN,
        /** Styled, but the style guide has no material for its role, not even a base. */
        NO_MATERIAL
    }

    /** Counts for one block of the layout. */
    public record Need(Entry block, int wanted, int toPlace) {}

    private final SitePlan plan;
    private final SiteCapture capture;
    private final Action[] actions;
    private final byte[] roles;
    private final int[] cells;
    private final List<Entry> entries;
    private final List<Need> needs;
    private final Map<Role, Integer> roleCounts;
    private final int kept, left, unknown, blended, unmaterialed, matched, toPlace;

    private SiteLayout(SitePlan plan, SiteCapture capture, Action[] actions, byte[] roles, int[] cells, List<Entry> entries,
            int blended) {
        this.plan = plan;
        this.capture = capture;
        this.actions = actions;
        this.roles = roles;
        this.cells = cells;
        this.entries = List.copyOf(entries);
        this.blended = blended;
        int[] wanted = new int[entries.size()], place = new int[entries.size()];
        int k = 0, l = 0, u = 0, n = 0, m = 0, p = 0;
        var counts = new EnumMap<Role, Integer>(Role.class);
        for (int i = 0; i < actions.length; i++) {
            switch (actions[i]) {
                case KEEP -> k++;
                case LEAVE -> l++;
                case UNKNOWN -> u++;
                case NO_MATERIAL -> n++;
                case PLACE -> {
                    wanted[cells[i]]++;
                    counts.merge(Role.values()[roles[i]], 1, Integer::sum);
                    if (capture.block(i).equals(entries.get(cells[i]).block())) m++;
                    else {
                        place[cells[i]]++;
                        p++;
                    }
                }
            }
        }
        var list = new ArrayList<Need>();
        for (int e = 0; e < entries.size(); e++) list.add(new Need(entries.get(e), wanted[e], place[e]));
        this.needs = List.copyOf(list);
        this.roleCounts = Map.copyOf(counts);
        this.kept = k;
        this.left = l;
        this.unknown = u;
        this.unmaterialed = n;
        this.matched = m;
        this.toPlace = p;
    }

    /** Works out {@code plan} over {@code capture}, which must cover the plan's box. */
    public static SiteLayout of(SitePlan plan, SiteCapture capture) {
        SiteBox box = plan.box();
        if (!capture.box().equals(box)) throw new IllegalArgumentException("The capture covers another box");
        int volume = box.volume();
        var actions = new Action[volume];
        byte[] roles = new byte[volume];
        Arrays.fill(roles, (byte) -1);
        Paint[] paints = new Paint[volume];
        for (var entry : plan.paint().entrySet()) {
            long key = entry.getKey();
            paints[box.index(SiteBox.unpackX(key), SiteBox.unpackY(key), SiteBox.unpackZ(key))] = entry.getValue();
        }

        // Which positions are kept, left alone, unknown or styled.
        boolean[] styled = new boolean[volume];
        boolean[] keptCell = new boolean[volume];
        for (int i = 0; i < volume; i++) {
            Paint paint = paints[i];
            if (paint != null) {
                switch (paint.kind()) {
                    case KEEP -> keptCell[i] = true;
                    case LEAVE -> actions[i] = Action.LEAVE;
                    case STYLE, BLOCK -> styled[i] = true;
                }
            } else if (!capture.loaded(i)) {
                actions[i] = Action.UNKNOWN;
            } else if (plan.keep().contains(capture.block(i))) {
                keptCell[i] = true;
            } else if (capture.surface(i)) {
                styled[i] = true;
            } else {
                actions[i] = Action.LEAVE;
            }
            if (keptCell[i]) actions[i] = Action.KEEP;
        }

        StyleGuide guide = plan.guide();
        SiteBox.Axis normal = plan.plane().normal(box);
        int[] ring = guide.ring() > 0 ? ringDistance(box, keptCell, guide.ring()) : null;
        int[] edge = guide.trim() > 0 ? edgeDistance(box, normal, styled, keptCell, guide.trim()) : null;

        // Each material laid out over the box once, and each block given one entry.
        var entries = new ArrayList<Entry>();
        var entryOf = new HashMap<String, Integer>();
        var plans = new EnumMap<Role, BuildPlan>(Role.class);
        int blended = 0;
        int[] cells = new int[volume];
        Arrays.fill(cells, -1);
        for (int i = 0; i < volume; i++) {
            if (!styled[i]) continue;
            int x = box.x(i), y = box.y(i), z = box.z(i);
            Paint paint = paints[i];
            Entry block;
            Role role;
            if (paint != null && paint.kind() == Paint.Kind.BLOCK) {
                block = paint.block();
                role = Role.DETAIL;
            } else {
                role = paint != null && paint.role() != null ? paint.role() : ruleRole(plan, normal, ring, edge, i, x, y, z);
                if (paint == null && !capture.air(i) && (plan.blend() < 100 || plan.ramp() != Ramp.EVEN)
                        && PatternNoise.hash(x, y, z, plan.seed() ^ 0x632BE59BD9B4E019L) >= plan.blend() / 100.0 * plan.ramp().at(box, x, y, z)) {
                    actions[i] = Action.LEAVE;
                    blended++;
                    continue;
                }
                Material material = guide.material(role);
                if (material == null) {
                    actions[i] = Action.NO_MATERIAL;
                    continue;
                }
                BuildPlan laid = plans.computeIfAbsent(materialRole(guide, role), r -> material.plan(box));
                int wanted = laid.wanted(x, y, z);
                if (wanted < 0) {
                    actions[i] = Action.NO_MATERIAL;
                    continue;
                }
                block = laid.entries().get(wanted);
            }
            Integer entry = entryOf.get(block.block());
            if (entry == null) {
                entry = entries.size();
                entries.add(block);
                entryOf.put(block.block(), entry);
            }
            actions[i] = Action.PLACE;
            roles[i] = (byte) role.ordinal();
            cells[i] = entry;
        }
        return new SiteLayout(plan, capture, actions, roles, cells, entries, blended);
    }

    /** The role whose material a role ends up using, so roles sharing a material share one layout. */
    private static Role materialRole(StyleGuide guide, Role role) {
        for (Role r = role; r != null; r = r.fallback()) if (guide.materials().containsKey(r)) return r;
        return Role.BASE;
    }

    private static Role ruleRole(SitePlan plan, SiteBox.Axis normal, int[] ring, int[] edge, int i, int x, int y, int z) {
        StyleGuide guide = plan.guide();
        if (ring != null && ring[i] > 0) return Role.ACCENT;
        if (edge != null && edge[i] > 0) return Role.TRIM;
        int u = Plane.u(normal, plan.box(), x, y, z), v = Plane.v(normal, plan.box(), x, y, z);
        boolean alternate = guide.swap() ? guide.preset().alternate(v, u, guide.scale()) : guide.preset().alternate(u, v, guide.scale());
        return alternate ? Role.PATTERN : Role.BASE;
    }

    /**
     * For each position, its distance in steps (1 to {@code reach}) to the nearest kept block,
     * counting diagonal steps as one; 0 for kept blocks and anything farther.
     */
    private static int[] ringDistance(SiteBox box, boolean[] kept, int reach) {
        int[] distance = new int[kept.length];
        var queue = new ArrayDeque<Integer>();
        for (int i = 0; i < kept.length; i++) if (kept[i]) queue.add(i);
        int[] steps = new int[kept.length];
        Arrays.fill(steps, -1);
        for (int i : queue) steps[i] = 0;
        while (!queue.isEmpty()) {
            int i = queue.poll();
            if (steps[i] >= reach) continue;
            int x = box.x(i), y = box.y(i), z = box.z(i);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int j = box.index(x + dx, y + dy, z + dz);
                        if (j < 0 || steps[j] >= 0) continue;
                        steps[j] = steps[i] + 1;
                        distance[j] = steps[j];
                        queue.add(j);
                    }
                }
            }
        }
        return distance;
    }

    /**
     * For each styled position, its distance in steps across its surface (1 to {@code reach}) to the
     * surface's edge: a position beside the box's side or beside something neither styled nor kept,
     * in the four directions along the surface. 0 for everything farther or not styled.
     */
    private static int[] edgeDistance(SiteBox box, SiteBox.Axis normal, boolean[] styled, boolean[] kept, int reach) {
        int[] distance = new int[styled.length];
        var queue = new ArrayDeque<Integer>();
        int[][] across = switch (normal) {
            case Y -> new int[][] {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};
            case X -> new int[][] {{0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            case Z -> new int[][] {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};
        };
        for (int i = 0; i < styled.length; i++) {
            if (!styled[i]) continue;
            int x = box.x(i), y = box.y(i), z = box.z(i);
            for (int[] d : across) {
                int j = box.index(x + d[0], y + d[1], z + d[2]);
                if (j < 0 || !styled[j] && !kept[j]) {
                    distance[i] = 1;
                    queue.add(i);
                    break;
                }
            }
        }
        while (!queue.isEmpty()) {
            int i = queue.poll();
            if (distance[i] >= reach) continue;
            int x = box.x(i), y = box.y(i), z = box.z(i);
            for (int[] d : across) {
                int j = box.index(x + d[0], y + d[1], z + d[2]);
                if (j < 0 || !styled[j] || distance[j] > 0) continue;
                distance[j] = distance[i] + 1;
                queue.add(j);
            }
        }
        return distance;
    }

    public SitePlan plan() { return plan; }

    public SiteCapture capture() { return capture; }

    public SiteBox box() { return plan.box(); }

    public Action action(int index) { return actions[index]; }

    /** The role at an index, or null where nothing is placed. */
    public Role role(int index) { return roles[index] < 0 ? null : Role.values()[roles[index]]; }

    /** The block planned at an index, or null where nothing is placed. */
    public Entry block(int index) { return cells[index] < 0 ? null : entries.get(cells[index]); }

    /** True where a block is planned and something else stands there now. */
    public boolean differs(int index) {
        return cells[index] >= 0 && !capture.block(index).equals(entries.get(cells[index]).block());
    }

    /** Every block the layout uses, in the order first met. */
    public List<Entry> entries() { return entries; }

    /** Each block's count in the layout and how many of those still need placing, most needed first. */
    public List<Need> needs() {
        var sorted = new ArrayList<>(needs);
        sorted.sort((a, b) -> b.toPlace() != a.toPlace() ? Integer.compare(b.toPlace(), a.toPlace())
                : Integer.compare(b.wanted(), a.wanted()));
        return sorted;
    }

    public int count(Role role) { return roleCounts.getOrDefault(role, 0); }

    public int kept() { return kept; }
    public int left() { return left; }
    public int unknown() { return unknown; }
    /** Styled positions a partial blend leaves as they are. */
    public int blended() { return blended; }
    /** Styled positions whose role has no material. */
    public int unmaterialed() { return unmaterialed; }
    /** Planned positions that already hold the planned block. */
    public int matched() { return matched; }
    /** Planned positions that hold something else now. */
    public int toPlace() { return toPlace; }

    /**
     * The layout as a plan build mode can follow: each position's planned block, nothing elsewhere.
     * Each block's weight is how many of it still need placing, so low stock warns by the build's
     * real needs. Null when nothing is planned.
     */
    public BuildPlan buildPlan() {
        if (entries.isEmpty()) return null;
        var weights = new ArrayList<Integer>();
        for (Need need : needs) weights.add(Math.max(1, need.toPlace()));
        return new BuildPlan(plan.name(), entries, weights, new SitePattern(box(), cells, entries.size()));
    }

    /** The planned block at each position of a box; nothing outside it. */
    static final class SitePattern implements BlockPattern {
        private final SiteBox box;
        private final int[] cells;
        private final int entries;

        SitePattern(SiteBox box, int[] cells, int entries) {
            this.box = box;
            this.cells = cells.clone();
            this.entries = entries;
        }

        @Override public int entries() { return entries; }

        @Override public int at(int x, int y, int z) {
            int index = box.index(x, y, z);
            return index < 0 ? -1 : cells[index];
        }

        @Override public boolean ready() { return true; }

        @Override public boolean bounded() { return true; }
    }
}
