package dev.observatory.palette;

import java.util.ArrayList;
import java.util.List;

/**
 * How much of a surface each block of a mix covers, as whole percents that always add up to
 * {@link #TOTAL}. Every block keeps at least {@link #MINIMUM}, so no block silently vanishes;
 * remove it from the mix instead. All methods return a new list.
 */
public final class Shares {
    public static final int TOTAL = 100;
    public static final int MINIMUM = 1;

    private Shares() {}

    /** Percents in proportion to {@code parts}, such as 40/20/20/20 for 2:1:1:1. */
    public static List<Integer> ofParts(List<Integer> parts) {
        if (parts.isEmpty()) return List.of();
        if (parts.size() * MINIMUM > TOTAL) throw new IllegalArgumentException("Too many blocks to give each a share");
        if (parts.stream().anyMatch(part -> part <= 0)) throw new IllegalArgumentException("Parts must be positive");
        return settle(toList(WallPattern.shares(parts, TOTAL)), -1);
    }

    /** The starting shares of a mix: the base twice as common as each other block. */
    public static List<Integer> starting(int count) {
        if (count <= 0) return List.of();
        var parts = new ArrayList<Integer>(count);
        parts.add(2);
        for (int i = 1; i < count; i++) parts.add(1);
        return ofParts(parts);
    }

    /** The largest share one block may take while every other keeps the minimum. */
    public static int maximum(int count) { return TOTAL - (count - 1) * MINIMUM; }

    /**
     * Gives the block at {@code position} exactly {@code percent} (clamped to what is possible) and
     * scales the others in proportion to what they had, so their relative amounts stay the same.
     */
    public static List<Integer> set(List<Integer> shares, int position, int percent) {
        check(shares, position);
        if (shares.size() == 1) return List.of(TOTAL);
        int wanted = Math.max(MINIMUM, Math.min(maximum(shares.size()), percent));
        var others = new ArrayList<Integer>(shares);
        others.remove(position);
        int[] scaled = WallPattern.shares(others, TOTAL - wanted);
        var next = new ArrayList<Integer>(shares.size());
        for (int i = 0, other = 0; i < shares.size(); i++) next.add(i == position ? wanted : scaled[other++]);
        return settle(next, position);
    }

    /**
     * Moves up to {@code amount} percent from one block to another, leaving every other block as it
     * is: what dragging the line between two neighbors does. Moves less when the giver would drop
     * below the minimum.
     */
    public static List<Integer> move(List<Integer> shares, int from, int to, int amount) {
        check(shares, from);
        check(shares, to);
        if (from == to || amount <= 0) return List.copyOf(shares);
        int moved = Math.min(amount, shares.get(from) - MINIMUM);
        var next = new ArrayList<Integer>(shares);
        next.set(from, shares.get(from) - moved);
        next.set(to, shares.get(to) + moved);
        return List.copyOf(next);
    }

    /** Adds a block at the end with an even share, taken from the others in proportion. */
    public static List<Integer> add(List<Integer> shares) {
        if ((shares.size() + 1) * MINIMUM > TOTAL) throw new IllegalArgumentException("Too many blocks to give each a share");
        if (shares.isEmpty()) return List.of(TOTAL);
        var next = new ArrayList<Integer>(shares);
        next.add(MINIMUM);
        return set(next, shares.size(), Math.round((float) TOTAL / (shares.size() + 1)));
    }

    /** Removes a block and hands its share to the others in proportion. */
    public static List<Integer> remove(List<Integer> shares, int position) {
        check(shares, position);
        var next = new ArrayList<Integer>(shares);
        next.remove(position);
        if (next.isEmpty()) return List.of();
        return settle(toList(WallPattern.shares(next, TOTAL)), -1);
    }

    /** Raises any share below the minimum, taking the difference from the largest share other than {@code keep}. */
    private static List<Integer> settle(List<Integer> shares, int keep) {
        var next = new ArrayList<Integer>(shares);
        for (int i = 0; i < next.size(); i++) {
            while (next.get(i) < MINIMUM) {
                int largest = -1;
                for (int j = 0; j < next.size(); j++) {
                    if (j != i && j != keep && (largest < 0 || next.get(j) > next.get(largest))) largest = j;
                }
                if (largest < 0 || next.get(largest) <= MINIMUM) largest = keep;
                next.set(largest, next.get(largest) - 1);
                next.set(i, next.get(i) + 1);
            }
        }
        return List.copyOf(next);
    }

    private static List<Integer> toList(int[] values) {
        var list = new ArrayList<Integer>(values.length);
        for (int value : values) list.add(value);
        return list;
    }

    private static void check(List<Integer> shares, int position) {
        if (position < 0 || position >= shares.size()) throw new IndexOutOfBoundsException(position);
    }
}
