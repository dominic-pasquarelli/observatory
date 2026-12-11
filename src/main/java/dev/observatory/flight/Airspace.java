package dev.observatory.flight;

import java.util.Arrays;

/**
 * An immutable box of cells captured from loaded terrain for flight analysis.
 *
 * <p>Each cell holds the flying mob's path cost for its body standing there (negative when the
 * mob's pathfinding refuses the cell) and a set of flags. Cells outside the box, and cells whose
 * data could not be read, are unknown: {@link #known} is false and they are never accepted.
 * This class has no Minecraft types, so analysis can run off the server thread and in plain
 * unit tests.
 *
 * <p>Bits {@code 0..7} are defined here. Bits {@link #FEATURE_SHIFT} and above are free for
 * species-specific features, such as flowers for bees.
 */
public final class Airspace {
    /** The cell was read from loaded terrain. */
    public static final int KNOWN = 1;
    /** {@code BlockState.isSolid()}: random target positions move up out of these. */
    public static final int SOLID = 1 << 1;
    /** {@code BlockState.isAir()}. */
    public static final int AIR = 1 << 2;
    /** The cell's fluid is water. */
    public static final int WATER = 1 << 3;
    /** The mob's cost for the cell's ground path type is not zero ({@code GoalUtils.hasMalus}). */
    public static final int TARGET_MALUS = 1 << 4;
    /** The flight path type is {@code WALKABLE}: next to a surface, each acceptance adds one to the cost. */
    public static final int WALKABLE = 1 << 5;
    /** The block has a collision shape, so straight-line flight that ignores pathfinding stops here. */
    public static final int COLLIDES = 1 << 6;
    /** First bit free for species features. */
    public static final int FEATURE_SHIFT = 8;
    /** The most cells one airspace may hold. */
    public static final int MAX_CELLS = 4_000_000;

    private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
    private final int minBuildHeight, maxBuildHeight;
    private final float[] malus;
    private final int[] flags;

    private Airspace(Builder builder) {
        this.minX = builder.minX;
        this.minY = builder.minY;
        this.minZ = builder.minZ;
        this.sizeX = builder.sizeX;
        this.sizeY = builder.sizeY;
        this.sizeZ = builder.sizeZ;
        this.minBuildHeight = builder.minBuildHeight;
        this.maxBuildHeight = builder.maxBuildHeight;
        this.malus = builder.malus;
        this.flags = builder.flags;
    }

    public int minX() { return minX; }
    public int minY() { return minY; }
    public int minZ() { return minZ; }
    public int maxX() { return minX + sizeX - 1; }
    public int maxY() { return minY + sizeY - 1; }
    public int maxZ() { return minZ + sizeZ - 1; }
    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }
    public int cellCount() { return malus.length; }
    /** The world's lowest block Y; random targets below it are refused. */
    public int minBuildHeight() { return minBuildHeight; }
    /** The world's height limit, as {@code Level.getMaxBuildHeight()} reports it. */
    public int maxBuildHeight() { return maxBuildHeight; }

    public boolean contains(int x, int y, int z) {
        return x >= minX && y >= minY && z >= minZ && x < minX + sizeX && y < minY + sizeY && z < minZ + sizeZ;
    }

    /** A dense index for a contained cell, or -1. */
    public int index(int x, int y, int z) {
        if (!contains(x, y, z)) return -1;
        return ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
    }

    public int xOf(int index) { return minX + index % sizeX; }
    public int zOf(int index) { return minZ + (index / sizeX) % sizeZ; }
    public int yOf(int index) { return minY + index / (sizeX * sizeZ); }

    /** All flags of a cell, or 0 for a cell outside the box. */
    public int flags(int x, int y, int z) {
        int index = index(x, y, z);
        return index < 0 ? 0 : flags[index];
    }

    public int flagsAt(int index) { return flags[index]; }

    public boolean has(int x, int y, int z, int flag) { return (flags(x, y, z) & flag) == flag; }

    public boolean known(int x, int y, int z) { return has(x, y, z, KNOWN); }

    /** The flight cost of a known cell; NaN when unknown. Negative means refused. */
    public float malus(int x, int y, int z) {
        int index = index(x, y, z);
        return index < 0 || (flags[index] & KNOWN) == 0 ? Float.NaN : malus[index];
    }

    public float malusAt(int index) { return (flags[index] & KNOWN) == 0 ? Float.NaN : malus[index]; }

    /** Whether flight pathfinding accepts a node here: known, with a cost of zero or more. */
    public boolean accepted(int x, int y, int z) {
        int index = index(x, y, z);
        return index >= 0 && (flags[index] & KNOWN) != 0 && malus[index] >= 0;
    }

    public boolean acceptedAt(int index) { return (flags[index] & KNOWN) != 0 && malus[index] >= 0; }

    public static final class Builder {
        private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
        private final int minBuildHeight, maxBuildHeight;
        private final float[] malus;
        private final int[] flags;
        private boolean built;

        public Builder(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, int minBuildHeight, int maxBuildHeight) {
            if (sizeX < 1 || sizeY < 1 || sizeZ < 1) throw new IllegalArgumentException("Empty airspace");
            long cells = (long) sizeX * sizeY * sizeZ;
            if (cells > MAX_CELLS) throw new IllegalArgumentException("Airspace too large: " + cells + " cells");
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.minBuildHeight = minBuildHeight;
            this.maxBuildHeight = maxBuildHeight;
            this.malus = new float[(int) cells];
            this.flags = new int[(int) cells];
            Arrays.fill(malus, -1);
        }

        public boolean contains(int x, int y, int z) {
            return x >= minX && y >= minY && z >= minZ && x < minX + sizeX && y < minY + sizeY && z < minZ + sizeZ;
        }

        /** Sets a known cell. {@code flags} gains {@link #KNOWN}. */
        public Builder set(int x, int y, int z, float cost, int cellFlags) {
            if (built) throw new IllegalStateException("Already built");
            if (!contains(x, y, z)) throw new IllegalArgumentException("Outside the airspace: " + x + " " + y + " " + z);
            int index = ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX);
            malus[index] = cost;
            flags[index] = cellFlags | KNOWN;
            return this;
        }

        public Airspace build() {
            built = true;
            return new Airspace(this);
        }
    }
}
