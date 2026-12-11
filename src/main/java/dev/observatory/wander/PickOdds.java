package dev.observatory.wander;

import java.util.Arrays;

/**
 * Exact chances for Minecraft's best-of-ten wander pick. Pure: no Minecraft classes.
 *
 * <p>{@code RandomPos.generateRandomPos} draws {@link #TRIES} candidates one after another. A
 * candidate is either nothing or a target with the mob's score for it. It keeps a candidate
 * only when its score is strictly higher than the best so far, so among equal scores the first
 * drawn wins, and nothing is picked when every candidate is nothing.
 *
 * <p>With candidates drawn independently, a target with chance {@code p} and score {@code s} is
 * kept when it is drawn at try {@code k}, every earlier try is nothing or scores less, and every
 * later try is nothing or scores at most {@code s}. With {@code A} the chance of a candidate that
 * is nothing or scores less than {@code s}, and {@code B} the same with "at most", its chance of
 * being picked is {@code p * sum over k of A^(k-1) * B^(10-k)}.
 */
public final class PickOdds {
    public static final int TRIES = 10;

    private PickOdds() {}

    /**
     * The chance each target is picked.
     *
     * @param chance each target's chance of being one candidate
     * @param score the mob's score for each target
     * @param nothing the chance one candidate is nothing
     * @return each target's chance of being the pick; the remainder, {@code nothing^10}, is no pick
     */
    public static double[] picked(double[] chance, float[] score, double nothing) {
        int count = chance.length;
        if (score.length != count) throw new IllegalArgumentException("one score per target");
        var result = new double[count];
        if (count == 0) return result;
        Integer[] order = new Integer[count];
        for (int i = 0; i < count; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Float.compare(score[a], score[b]));
        double below = nothing;
        for (int start = 0; start < count; ) {
            int end = start;
            double level = 0;
            while (end < count && Float.compare(score[order[end]], score[order[start]]) == 0) level += chance[order[end++]];
            double weight = weight(below, below + level);
            for (int i = start; i < end; i++) result[order[i]] = chance[order[i]] * weight;
            below += level;
            start = end;
        }
        return result;
    }

    /** The chance that no candidate of {@link #TRIES} is anything. */
    public static double none(double nothing) { return Math.pow(nothing, TRIES); }

    /**
     * {@code sum over k = 1..10 of below^(k-1) * atMost^(10-k)}: how much one candidate's chance
     * is multiplied by to give its chance of being picked, for a target where {@code below} is
     * the chance of a candidate that is nothing or scores less and {@code atMost} the chance of
     * one that is nothing or scores at most the same.
     */
    public static double weight(double below, double atMost) {
        double sum = 0, lower = 1;
        double[] upper = new double[TRIES];
        upper[0] = 1;
        for (int k = 1; k < TRIES; k++) upper[k] = upper[k - 1] * atMost;
        for (int k = 0; k < TRIES; k++) {
            sum += lower * upper[TRIES - 1 - k];
            lower *= below;
        }
        return sum;
    }
}
