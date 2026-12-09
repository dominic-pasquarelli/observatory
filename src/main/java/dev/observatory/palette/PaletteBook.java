package dev.observatory.palette;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The player's named block palettes and which one is active. Immutable: every change returns a new
 * book, and a change that would exceed a limit returns the same book.
 */
public record PaletteBook(List<Palette> palettes, int active) {
    public static final int MAX_PALETTES = 32;
    public static final int MAX_ENTRIES = 64;
    public static final int MAX_NAME_LENGTH = 32;
    private static final String DEFAULT_NAME = "Palette";

    /**
     * @param block registry ID
     * @param rgb the block's color when it was added, kept for display if the block is later missing
     */
    public record Entry(String block, int rgb) {
        public Entry {
            Objects.requireNonNull(block, "block");
            rgb &= 0xFFFFFF;
        }
    }

    public record Palette(String name, List<Entry> entries) {
        public Palette {
            name = cleanName(name);
            entries = List.copyOf(entries.size() > MAX_ENTRIES ? entries.subList(0, MAX_ENTRIES) : entries);
        }

        public boolean contains(String block) {
            for (Entry entry : entries) {
                if (entry.block().equals(block)) return true;
            }
            return false;
        }

        public boolean full() { return entries.size() >= MAX_ENTRIES; }
    }

    public PaletteBook {
        var kept = new ArrayList<Palette>();
        for (Palette palette : palettes) {
            if (kept.size() < MAX_PALETTES) kept.add(palette);
        }
        if (kept.isEmpty()) kept.add(new Palette(DEFAULT_NAME + " 1", List.of()));
        palettes = List.copyOf(kept);
        active = Math.max(0, Math.min(palettes.size() - 1, active));
    }

    public static PaletteBook empty() { return new PaletteBook(List.of(), 0); }

    public Palette current() { return palettes.get(active); }

    /** Adds a block to the active palette unless it is already there or the palette is full. */
    public PaletteBook add(Entry entry) { return addAll(List.of(entry)); }

    /** Adds blocks in order, skipping ones already present, until the palette is full. */
    public PaletteBook addAll(List<Entry> added) {
        var entries = new ArrayList<>(current().entries());
        boolean changed = false;
        for (Entry entry : added) {
            if (entries.size() >= MAX_ENTRIES) break;
            if (entries.stream().anyMatch(existing -> existing.block().equals(entry.block()))) continue;
            entries.add(entry);
            changed = true;
        }
        return changed ? replaceCurrent(new Palette(current().name(), entries)) : this;
    }

    public PaletteBook remove(int index) {
        var entries = new ArrayList<>(current().entries());
        if (index < 0 || index >= entries.size()) return this;
        entries.remove(index);
        return replaceCurrent(new Palette(current().name(), entries));
    }

    /** Moves an entry by {@code offset} places, stopping at either end. */
    public PaletteBook move(int index, int offset) {
        var entries = new ArrayList<>(current().entries());
        if (index < 0 || index >= entries.size()) return this;
        int target = Math.max(0, Math.min(entries.size() - 1, index + offset));
        if (target == index) return this;
        entries.add(target, entries.remove(index));
        return replaceCurrent(new Palette(current().name(), entries));
    }

    public PaletteBook clear() {
        return current().entries().isEmpty() ? this : replaceCurrent(new Palette(current().name(), List.of()));
    }

    /** Starts a new empty palette with an unused name and makes it active. */
    public PaletteBook create() {
        if (palettes.size() >= MAX_PALETTES) return this;
        int number = palettes.size() + 1;
        while (named(DEFAULT_NAME + " " + number)) number++;
        var next = new ArrayList<>(palettes);
        next.add(new Palette(DEFAULT_NAME + " " + number, List.of()));
        return new PaletteBook(next, next.size() - 1);
    }

    /** Renames the active palette; a name another palette already uses gets a number added. */
    public PaletteBook rename(String requested) {
        String name = cleanName(requested);
        if (name.equals(current().name())) return this;
        String unique = name;
        for (int number = 2; namedOther(unique); number++) {
            String suffix = " " + number;
            unique = name.substring(0, Math.min(name.length(), MAX_NAME_LENGTH - suffix.length())) + suffix;
        }
        return replaceCurrent(new Palette(unique, current().entries()));
    }

    /** Deletes the active palette; deleting the last one leaves a single empty palette. */
    public PaletteBook delete() {
        var next = new ArrayList<>(palettes);
        next.remove(active);
        return new PaletteBook(next, Math.min(active, next.size() - 1));
    }

    public PaletteBook select(int index) {
        return index < 0 || index >= palettes.size() || index == active ? this : new PaletteBook(palettes, index);
    }

    /** Trims, removes control characters, and limits length; a blank name becomes "Palette". */
    public static String cleanName(String name) {
        if (name == null) return DEFAULT_NAME;
        var clean = new StringBuilder();
        name.strip().codePoints().filter(point -> !Character.isISOControl(point)).forEach(clean::appendCodePoint);
        String result = clean.toString().strip();
        if (result.isEmpty()) return DEFAULT_NAME;
        if (result.codePointCount(0, result.length()) > MAX_NAME_LENGTH) {
            result = result.substring(0, result.offsetByCodePoints(0, MAX_NAME_LENGTH)).strip();
        }
        return result;
    }

    private boolean named(String name) {
        return palettes.stream().anyMatch(palette -> palette.name().equals(name));
    }

    private boolean namedOther(String name) {
        for (int i = 0; i < palettes.size(); i++) {
            if (i != active && palettes.get(i).name().equals(name)) return true;
        }
        return false;
    }

    private PaletteBook replaceCurrent(Palette palette) {
        var next = new ArrayList<>(palettes);
        next.set(active, palette);
        return new PaletteBook(next, active);
    }
}
