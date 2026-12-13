package dev.observatory.client.palette.buildmode;

import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildStock;
import dev.observatory.palette.GradientSpan;
import dev.observatory.palette.GradientSpan.Direction;
import dev.observatory.palette.GradientSpan.Point;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;
import org.jetbrains.annotations.Nullable;

/**
 * Build mode's state: the mix or gradient being built with, where a gradient lies, and the stock
 * last counted in the player's inventory. Client thread only. Build mode never places a block
 * itself: {@link HandSwap} only puts the right block in the player's hand before their own click.
 */
public final class BuildMode {
    /** How a gradient's steps are laid out: between two marked blocks, or from one with a step thickness. */
    public enum SpanKind { ENDS, THICKNESS }

    /** The block of a gradient that the next click in the world marks. */
    public enum Anchor { START, END }

    private static BuildPlan armed;
    private static BuildPlan effective;
    private static boolean active;
    private static SpanKind spanKind = SpanKind.ENDS;
    private static Point start, end;
    private static Direction direction = Direction.UP;
    private static int thickness = 2;
    private static Anchor marking;
    private static boolean creative;
    private static List<BuildStock.Level> levels = List.of();
    private static int revision;

    private BuildMode() {}

    /** Increases whenever the plan, span, or on/off state changes. */
    public static int revision() { return revision; }

    private static void changed() {
        effective = armed == null ? null : armed.withSpan(span());
        revision++;
    }

    /** Starts building with {@code plan}, replacing any earlier plan. */
    public static void arm(BuildPlan plan) {
        armed = Objects.requireNonNull(plan, "plan");
        active = true;
        HandSwap.forget();
        changed();
    }

    public static void stop() {
        if (!active) return;
        active = false;
        changed();
    }

    /** Turns building back on with the last plan; false when there is none yet. */
    public static boolean resume() {
        if (armed == null) return false;
        active = true;
        changed();
        return true;
    }

    public static boolean active() { return active && effective != null; }

    /** The plan in use, with the gradient's current span, or null when none was armed. */
    public static @Nullable BuildPlan plan() { return effective; }

    public static boolean gradient() { return armed != null && armed.pattern().gradient(); }

    // Where a gradient lies; these last for the session

    public static SpanKind spanKind() { return spanKind; }

    public static void setSpanKind(SpanKind value) {
        if (spanKind == Objects.requireNonNull(value, "value")) return;
        spanKind = value;
        changed();
    }

    public static @Nullable Point start() { return start; }

    public static @Nullable Point end() { return end; }

    public static void setAnchor(Anchor anchor, Point point) {
        if (anchor == Anchor.START) start = point;
        else end = point;
        changed();
    }

    public static Direction direction() { return direction; }

    public static void setDirection(Direction value) {
        if (direction == Objects.requireNonNull(value, "value")) return;
        direction = value;
        changed();
    }

    public static int thickness() { return thickness; }

    public static void setThickness(int value) {
        int clamped = Math.max(1, Math.min(GradientSpan.MAX_THICKNESS, value));
        if (clamped == thickness) return;
        thickness = clamped;
        changed();
    }

    /** The span the settings describe, or null while a block it needs is not marked yet. */
    public static @Nullable GradientSpan span() {
        if (start == null) return null;
        if (spanKind == SpanKind.THICKNESS) return new GradientSpan.Thickness(start, direction, thickness);
        return end == null || end.equals(start) ? null : new GradientSpan.Ends(start, end);
    }

    /** What a gradient still needs before it can be built, or null when it is ready. */
    public static @Nullable String missing() {
        if (!gradient() || span() != null) return null;
        if (start == null) return "a start block";
        return end == null ? "an end block" : "an end block apart from the start";
    }

    // Marking a gradient's blocks in the world

    public static @Nullable Anchor marking() { return marking; }

    public static void mark(Anchor anchor) { marking = anchor; }

    public static void cancelMark() { marking = null; }

    // Stock

    /** Counts the plan's blocks; called every few ticks with the player's inventory. */
    public static void restock(ToIntFunction<String> count, boolean free) {
        creative = free;
        levels = effective == null || free ? List.of() : BuildStock.levels(effective, count);
    }

    public static boolean creative() { return creative; }

    /** Every block of the plan with how long it lasts, the first to run out first; empty in Creative. */
    public static List<BuildStock.Level> levels() { return levels; }

    /** Clears the session on logout. */
    public static void reset() {
        armed = null;
        effective = null;
        active = false;
        start = end = null;
        marking = null;
        levels = List.of();
        HandSwap.forget();
        InstantReplace.reset();
        revision++;
    }
}
