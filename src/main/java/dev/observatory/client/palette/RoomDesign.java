package dev.observatory.client.palette;

import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.RoomPlan.Required;
import dev.observatory.palette.RoomPlan.Scheme;
import dev.observatory.palette.RoomPlan.Size;
import dev.observatory.palette.RoomPlan.Surface;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.Variation;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The Room mode's choices: the blocks the room must contain, its size, the scheme, and which
 * suggestion each surface is on. The plan itself comes from {@link RoomPlan}. Lasts for the session.
 */
public final class RoomDesign {
    public static final int DEFAULT_BLOCKS = 2;

    private record Inputs(SwatchIndex index, List<Required> required, Size size, Scheme scheme, int blocks, SwatchFilter filter,
            Map<Surface, Integer> skipped) {}

    private final Runnable changed;
    private final List<Required> required = new ArrayList<>();
    private Size size = Size.DEFAULT;
    private Scheme scheme = Scheme.MATCHING;
    private int blocks = DEFAULT_BLOCKS;
    private final Map<Surface, Integer> skipped = new EnumMap<>(Surface.class);
    private Inputs built;
    private RoomPlan.Result result = new RoomPlan.Result(RoomPlan.EMPTY_ANCHOR, List.of());

    RoomDesign(Runnable changed) { this.changed = changed; }

    public List<Required> required() { return List.copyOf(required); }
    public Size size() { return size; }
    public Scheme scheme() { return scheme; }
    public int blocksPerSurface() { return blocks; }

    public int position(String block) {
        for (int i = 0; i < required.size(); i++) if (required.get(i).swatch().block().equals(block)) return i;
        return -1;
    }

    /** Adds a required block, or one more of it when it is already listed; false when the list is full. */
    public boolean require(BlockSwatch swatch) {
        int position = position(Objects.requireNonNull(swatch, "swatch").block());
        if (position >= 0) return setCount(position, required.get(position).count() + 1);
        if (required.size() >= RoomPlan.MAX_REQUIRED) return false;
        required.add(new Required(swatch, 1));
        newPlan();
        return true;
    }

    public boolean setCount(int position, int count) {
        if (position < 0 || position >= required.size()) return false;
        int clamped = Math.max(1, Math.min(RoomPlan.MAX_COUNT, count));
        if (clamped == required.get(position).count()) return false;
        required.set(position, new Required(required.get(position).swatch(), clamped));
        changed.run();
        return true;
    }

    public boolean remove(int position) {
        if (position < 0 || position >= required.size()) return false;
        required.remove(position);
        newPlan();
        return true;
    }

    public void setSize(Size value) {
        if (size.equals(Objects.requireNonNull(value, "size"))) return;
        size = value;
        changed.run();
    }

    public void setScheme(Scheme value) {
        if (scheme == Objects.requireNonNull(value, "scheme")) return;
        scheme = value;
        newPlan();
    }

    public void setBlocksPerSurface(int value) {
        int clamped = Math.max(RoomPlan.MIN_BLOCKS, Math.min(RoomPlan.MAX_BLOCKS, value));
        if (clamped == blocks) return;
        blocks = clamped;
        changed.run();
    }

    /** Moves a surface to its next suggestion: a mix around the next closest base block. */
    public void next(Surface surface) {
        skipped.merge(surface, 1, Integer::sum);
        changed.run();
    }

    /** How many suggestions the surface has passed over. */
    public int skipped(Surface surface) { return skipped.getOrDefault(surface, 0); }

    /** A different set of required blocks or scheme starts every surface from its first suggestion. */
    private void newPlan() {
        skipped.clear();
        changed.run();
    }

    /** Plans the room again if anything changed. Does not count as a change. */
    public RoomPlan.Result refresh(SwatchIndex index, SwatchFilter filter) {
        var inputs = new Inputs(index, List.copyOf(required), size, scheme, blocks, filter, Map.copyOf(skipped));
        if (!inputs.equals(built)) {
            built = inputs;
            result = RoomPlan.plan(index, required, size, scheme, blocks, Variation.Rules.DEFAULT, filter, skipped);
        }
        return result;
    }

    public RoomPlan.Result result() { return result; }
}
