package dev.observatory.palette.site;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * What stood in a site's box when it was read from the client's world: one block ID per position.
 * Immutable, so working out a layout never touches the world.
 */
public final class SiteCapture {
    /** The block is a plain full cube a surface is made of, such as planks, stone or wool. */
    public static final int SURFACE = 1;
    /** The client had the block loaded; without this flag nothing is known about it. */
    public static final int LOADED = 1 << 1;

    private final SiteBox box;
    private final List<String> ids;
    private final int[] cells;
    private final byte[] flags;

    /**
     * @param ids the different block IDs found, which {@code cells} point into
     * @param cells for each position in {@link SiteBox#index} order, its entry in {@code ids}
     * @param flags for each position, {@link #SURFACE} and {@link #LOADED}
     */
    public SiteCapture(SiteBox box, List<String> ids, int[] cells, byte[] flags) {
        this.box = Objects.requireNonNull(box, "box");
        this.ids = List.copyOf(ids);
        if (cells.length != box.volume() || flags.length != box.volume()) throw new IllegalArgumentException("One cell per block");
        for (int cell : cells) if (cell < 0 || cell >= this.ids.size()) throw new IllegalArgumentException("Unknown block entry " + cell);
        this.cells = cells.clone();
        this.flags = flags.clone();
    }

    /** Builds a capture by asking for each position's block; for tests and the client's reader. */
    public static SiteCapture read(SiteBox box, Reader reader) {
        var ids = new java.util.ArrayList<String>();
        var known = new java.util.HashMap<String, Integer>();
        int[] cells = new int[box.volume()];
        byte[] flags = new byte[box.volume()];
        for (int i = 0; i < cells.length; i++) {
            Reader.Block block = reader.at(box.x(i), box.y(i), box.z(i));
            String id = block == null ? "minecraft:air" : block.id();
            cells[i] = known.computeIfAbsent(id, key -> {
                ids.add(key);
                return ids.size() - 1;
            });
            flags[i] = (byte) (block == null ? 0 : LOADED | (block.surface() ? SURFACE : 0));
        }
        return new SiteCapture(box, ids, cells, flags);
    }

    /** Reads one block. */
    @FunctionalInterface
    public interface Reader {
        /** @param surface true for a plain full cube */
        record Block(String id, boolean surface) {}

        /** The block at a position, or null when it isn't loaded. */
        Block at(int x, int y, int z);
    }

    public SiteBox box() { return box; }

    /** The block ID at an index of the box. */
    public String block(int index) { return ids.get(cells[index]); }

    /** The position's entry in {@link #ids()}. */
    public int entry(int index) { return cells[index]; }

    /** The position's {@link #SURFACE} and {@link #LOADED} flags. */
    public int flags(int index) { return flags[index]; }

    public boolean surface(int index) { return (flags[index] & SURFACE) != 0; }

    public boolean loaded(int index) { return (flags[index] & LOADED) != 0; }

    public boolean air(int index) {
        String id = block(index);
        return id.equals("minecraft:air") || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air");
    }

    /** The different block IDs in the box. */
    public List<String> ids() { return ids; }

    @Override public boolean equals(Object other) {
        return other instanceof SiteCapture capture && box.equals(capture.box) && ids.equals(capture.ids)
                && Arrays.equals(cells, capture.cells) && Arrays.equals(flags, capture.flags);
    }

    @Override public int hashCode() { return Objects.hash(box, ids, Arrays.hashCode(cells), Arrays.hashCode(flags)); }
}
