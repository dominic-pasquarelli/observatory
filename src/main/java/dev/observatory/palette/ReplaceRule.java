package dev.observatory.palette;

import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * Which broken blocks instant replace refills with a pattern block. The first block broken that is
 * not part of the plan becomes the target, such as the plain stone of a wall being redone; after
 * that only blocks of that kind, and the plan's own blocks, are refilled. Anything else, such as an
 * ore or a torch broken on the way, leaves a normal gap.
 *
 * @param target the block ID being replaced, or null until the first break
 */
public record ReplaceRule(@Nullable String target) {
    public static final ReplaceRule FRESH = new ReplaceRule(null);

    /**
     * @param replace true to refill the broken block's place
     * @param next the rule for the following breaks
     */
    public record Decision(boolean replace, ReplaceRule next) {}

    public Decision decide(String broken, Set<String> planBlocks) {
        if (planBlocks.contains(broken)) return new Decision(true, this);
        if (target == null) return new Decision(true, new ReplaceRule(broken));
        return new Decision(target.equals(broken), this);
    }
}
