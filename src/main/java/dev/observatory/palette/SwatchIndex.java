package dev.observatory.palette;

import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.ColorMath.OkLab;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/** An immutable set of block colors that answers nearest-color questions. */
public final class SwatchIndex {
    public static final SwatchIndex EMPTY = new SwatchIndex(List.of());
    private final List<BlockSwatch> swatches;
    private final Map<String, BlockSwatch> byBlock;
    /** OKLab coordinates by face, three per swatch, in {@link #swatches} order. */
    private final double[][] lab = new double[Face.values().length][];

    /**
     * @param shownColor the swatch color of the chosen face
     * @param deltaE OKLab distance times 100; see {@link ColorMath#deltaE(int, int)}
     */
    public record Match(BlockSwatch swatch, int shownColor, double deltaE) {}

    public SwatchIndex(Collection<BlockSwatch> swatches) {
        var sorted = new ArrayList<>(swatches);
        sorted.sort(Comparator.comparing(BlockSwatch::block));
        this.swatches = List.copyOf(sorted);
        var map = new HashMap<String, BlockSwatch>();
        for (BlockSwatch swatch : this.swatches) map.put(swatch.block(), swatch);
        byBlock = Map.copyOf(map);
        for (Face face : Face.values()) {
            double[] values = new double[this.swatches.size() * 3];
            for (int i = 0; i < this.swatches.size(); i++) {
                OkLab color = ColorMath.toOkLab(this.swatches.get(i).color(face));
                values[i * 3] = color.l();
                values[i * 3 + 1] = color.a();
                values[i * 3 + 2] = color.b();
            }
            lab[face.ordinal()] = values;
        }
    }

    public int size() { return swatches.size(); }

    /** Every swatch, sorted by block ID. */
    public List<BlockSwatch> swatches() { return swatches; }

    public Optional<BlockSwatch> find(String block) { return Optional.ofNullable(byBlock.get(block)); }

    /**
     * The closest blocks that pass {@code filter}, nearest first; ties follow {@link BlockSwatch#TIE_ORDER}.
     * Avoided blocks rank {@link SwatchFilter#AVOID_PENALTY} further away than they are; each match
     * still reports its true ΔE.
     */
    public List<Match> nearest(int rgb, SwatchFilter filter, int limit, Set<String> excluded) {
        return nearest(ColorMath.toOkLab(rgb), filter, limit, excluded);
    }

    List<Match> nearest(OkLab target, SwatchFilter filter, int limit, Set<String> excluded) {
        if (limit <= 0) return List.of();
        Comparator<Candidate> order = Comparator.comparingDouble(Candidate::rank)
                .thenComparing(candidate -> swatches.get(candidate.index()), BlockSwatch.TIE_ORDER);
        // A max-heap of the best so far: the worst kept candidate is on top, ready to be replaced.
        var best = new PriorityQueue<>(order.reversed());
        for (int i = 0; i < swatches.size(); i++) {
            BlockSwatch swatch = swatches.get(i);
            if (!filter.accepts(swatch) || excluded.contains(swatch.block())) continue;
            double distance = distance(i, filter.face(), target);
            var candidate = new Candidate(i, distance, distance + filter.penalty(swatch));
            if (best.size() < limit) best.add(candidate);
            else if (order.compare(candidate, best.peek()) < 0) {
                best.poll();
                best.add(candidate);
            }
        }
        var kept = new ArrayList<>(best);
        kept.sort(order);
        var matches = new ArrayList<Match>(kept.size());
        for (Candidate candidate : kept) {
            BlockSwatch swatch = swatches.get(candidate.index());
            matches.add(new Match(swatch, swatch.color(filter.face()), candidate.distance() * 100));
        }
        return List.copyOf(matches);
    }

    /**
     * Every block that passes {@code filter} within {@code radius} (an OKLab distance, ΔE / 100) of
     * {@code target}, nearest first; ties follow {@link BlockSwatch#TIE_ORDER}. Unlike
     * {@link #nearest}, the count is not capped, so a radius is searched completely however many
     * near-copies mods add.
     */
    public List<Match> within(OkLab target, SwatchFilter filter, double radius, Set<String> excluded) {
        var found = new ArrayList<Candidate>();
        for (int i = 0; i < swatches.size(); i++) {
            BlockSwatch swatch = swatches.get(i);
            if (!filter.accepts(swatch) || excluded.contains(swatch.block())) continue;
            double distance = distance(i, filter.face(), target);
            if (distance <= radius) found.add(new Candidate(i, distance, distance));
        }
        found.sort(Comparator.comparingDouble(Candidate::distance)
                .thenComparing(candidate -> swatches.get(candidate.index()), BlockSwatch.TIE_ORDER));
        var matches = new ArrayList<Match>(found.size());
        for (Candidate candidate : found) {
            BlockSwatch swatch = swatches.get(candidate.index());
            matches.add(new Match(swatch, swatch.color(filter.face()), candidate.distance() * 100));
        }
        return List.copyOf(matches);
    }

    /** @param rank the distance used for ordering: {@code distance} plus any penalty */
    private record Candidate(int index, double distance, double rank) {}

    /** Raw OKLab distance from a target to swatch {@code index}'s chosen face. */
    double distance(int index, Face face, OkLab target) {
        double[] values = lab[face.ordinal()];
        double dl = values[index * 3] - target.l(), da = values[index * 3 + 1] - target.a(),
                db = values[index * 3 + 2] - target.b();
        return Math.sqrt(dl * dl + da * da + db * db);
    }
}
