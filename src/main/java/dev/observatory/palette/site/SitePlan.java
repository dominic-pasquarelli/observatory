package dev.observatory.palette.site;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * A plan to restyle one part of a build: the box it covers, the kinds of block that must stay,
 * the blocks painted by hand, and the style guide and blend that decide the rest. Immutable.
 *
 * @param frame where the box's coordinates belong: {@code world:<dimension>} for world blocks, or
 *     {@code sable:<uuid>} for an assembled ship's own coordinates
 * @param keep block IDs kept wherever they stand in the box, such as a shaft through a floor
 * @param paint painted positions, keyed by {@link SiteBox#pack}
 * @param blend the percent of the styled blocks the plan changes; the rest keep what stands there
 * @param ramp how the blend grows across the box
 * @param seed varies which blocks a partial blend changes
 */
public record SitePlan(String name, String frame, SiteBox box, Set<String> keep, Map<Long, Paint> paint, StyleGuide guide,
        Plane plane, int blend, Ramp ramp, long seed) {
    public static final int MAX_KEEP = 32;
    public static final int MAX_PAINT = 65_536;
    public static final int MAX_NAME = 48;

    public SitePlan {
        name = name == null || name.isBlank() ? "Site" : name.strip();
        if (name.length() > MAX_NAME) name = name.substring(0, MAX_NAME);
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(box, "box");
        var kept = new LinkedHashSet<String>();
        for (String id : keep) if (kept.size() < MAX_KEEP) kept.add(Objects.requireNonNull(id, "keep"));
        keep = Collections.unmodifiableSet(kept);
        var painted = new HashMap<Long, Paint>();
        for (var entry : paint.entrySet()) {
            long key = entry.getKey();
            if (painted.size() < MAX_PAINT && box.contains(SiteBox.unpackX(key), SiteBox.unpackY(key), SiteBox.unpackZ(key))) {
                painted.put(key, Objects.requireNonNull(entry.getValue(), "paint"));
            }
        }
        paint = Collections.unmodifiableMap(painted);
        Objects.requireNonNull(guide, "guide");
        Objects.requireNonNull(plane, "plane");
        blend = Math.clamp(blend, 0, 100);
        Objects.requireNonNull(ramp, "ramp");
    }

    /** A new plan over {@code box} with nothing kept or painted and the whole site styled. */
    public static SitePlan of(String name, String frame, SiteBox box, StyleGuide guide) {
        return new SitePlan(name, frame, box, Set.of(), Map.of(), guide, Plane.AUTO, 100, Ramp.EVEN, 0);
    }

    public @Nullable Paint paintAt(int x, int y, int z) { return paint.get(SiteBox.pack(x, y, z)); }

    /** The plan with one position painted, or its paint cleared when {@code value} is null. */
    public SitePlan painted(int x, int y, int z, @Nullable Paint value) {
        if (!box.contains(x, y, z)) return this;
        var copy = new HashMap<>(paint);
        long key = SiteBox.pack(x, y, z);
        if (value == null) copy.remove(key);
        else if (copy.size() < MAX_PAINT || copy.containsKey(key)) copy.put(key, value);
        return new SitePlan(name, frame, box, keep, copy, guide, plane, blend, ramp, seed);
    }

    /** The plan over another box; painted positions outside it are dropped. */
    public SitePlan withBox(String newFrame, SiteBox value) {
        return new SitePlan(name, newFrame, value, keep, paint, guide, plane, blend, ramp, seed);
    }

    public SitePlan withKept(String id, boolean kept) {
        var copy = new LinkedHashSet<>(keep);
        if (kept) copy.add(id);
        else copy.remove(id);
        return new SitePlan(name, frame, box, copy, paint, guide, plane, blend, ramp, seed);
    }

    public SitePlan withName(String value) { return new SitePlan(value, frame, box, keep, paint, guide, plane, blend, ramp, seed); }
    public SitePlan withGuide(StyleGuide value) { return new SitePlan(name, frame, box, keep, paint, value, plane, blend, ramp, seed); }
    public SitePlan withPlane(Plane value) { return new SitePlan(name, frame, box, keep, paint, guide, value, blend, ramp, seed); }
    public SitePlan withBlend(int value) { return new SitePlan(name, frame, box, keep, paint, guide, plane, value, ramp, seed); }
    public SitePlan withRamp(Ramp value) { return new SitePlan(name, frame, box, keep, paint, guide, plane, blend, value, seed); }
    public SitePlan withSeed(long value) { return new SitePlan(name, frame, box, keep, paint, guide, plane, blend, ramp, value); }
    public SitePlan withoutPaint() { return new SitePlan(name, frame, box, keep, Map.of(), guide, plane, blend, ramp, seed); }
}
