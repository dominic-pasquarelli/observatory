package dev.observatory.palette.site;

import dev.observatory.palette.BuildPlan.Entry;
import java.util.Objects;
import org.jetbrains.annotations.Nullable;

/**
 * What the player painted on one position of a site, overriding the plan's rules there.
 *
 * @param role for {@link Kind#STYLE}: the role to use, or null to let the rules choose
 * @param block for {@link Kind#BLOCK}: the exact block
 */
public record Paint(Kind kind, @Nullable Role role, @Nullable Entry block) {
    public enum Kind {
        /** Keep whatever stands here, and count it as kept for accent rings. */
        KEEP,
        /** Leave this position alone without treating it as kept, such as a torch or a lamp. */
        LEAVE,
        /** Style this position, even if it is air or a kept kind of block. */
        STYLE,
        /** Put exactly this block here. */
        BLOCK
    }

    public static final Paint KEEP = new Paint(Kind.KEEP, null, null);
    public static final Paint LEAVE = new Paint(Kind.LEAVE, null, null);
    public static final Paint AUTO = new Paint(Kind.STYLE, null, null);

    public Paint {
        Objects.requireNonNull(kind, "kind");
        if (kind == Kind.BLOCK && block == null) throw new IllegalArgumentException("A block paint needs a block");
        if (kind != Kind.BLOCK) block = null;
        if (kind != Kind.STYLE) role = null;
    }

    public static Paint role(Role role) { return new Paint(Kind.STYLE, Objects.requireNonNull(role, "role"), null); }

    public static Paint block(Entry block) { return new Paint(Kind.BLOCK, null, block); }

    /** True when the paint asks for a block here. */
    public boolean places() { return kind == Kind.STYLE || kind == Kind.BLOCK; }
}
