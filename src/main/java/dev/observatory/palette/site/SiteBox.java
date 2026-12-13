package dev.observatory.palette.site;

/**
 * The block box a site plan covers, from one marked corner to the other, both included. Positions
 * are whatever the player clicked: world blocks, or on an assembled Sable ship the ship's own
 * fixed plot coordinates, so a plan stays on the ship as it moves.
 */
public record SiteBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    /** The longest side a site may have, in blocks. */
    public static final int MAX_SIDE = 128;
    /** The most blocks a site may hold: a 128 by 8 by 128 deck. */
    public static final int MAX_VOLUME = 131_072;

    /** An axis of the box. */
    public enum Axis { X, Y, Z }

    public SiteBox {
        if (maxX < minX || maxY < minY || maxZ < minZ) throw new IllegalArgumentException("A site's corners are out of order");
        long sx = (long) maxX - minX + 1, sy = (long) maxY - minY + 1, sz = (long) maxZ - minZ + 1;
        if (sx > MAX_SIDE || sy > MAX_SIDE || sz > MAX_SIDE) {
            throw new IllegalArgumentException("A site can be at most " + MAX_SIDE + " blocks on a side");
        }
        if (sx * sy * sz > MAX_VOLUME) throw new IllegalArgumentException("A site can hold at most " + MAX_VOLUME + " blocks");
    }

    /** The box between two corners given in any order. */
    public static SiteBox between(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new SiteBox(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2), Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    /** Why two corners can't make a site, or null when they can. */
    public static String problem(int x1, int y1, int z1, int x2, int y2, int z2) {
        long sx = Math.abs((long) x2 - x1) + 1, sy = Math.abs((long) y2 - y1) + 1, sz = Math.abs((long) z2 - z1) + 1;
        if (sx > MAX_SIDE || sy > MAX_SIDE || sz > MAX_SIDE) {
            return "The corners are " + sx + " × " + sy + " × " + sz + " apart; a site is at most " + MAX_SIDE + " on a side";
        }
        if (sx * sy * sz > MAX_VOLUME) return "The box holds " + sx * sy * sz + " blocks; a site holds at most " + MAX_VOLUME;
        return null;
    }

    public int sizeX() { return maxX - minX + 1; }
    public int sizeY() { return maxY - minY + 1; }
    public int sizeZ() { return maxZ - minZ + 1; }

    public int size(Axis axis) {
        return switch (axis) {
            case X -> sizeX();
            case Y -> sizeY();
            case Z -> sizeZ();
        };
    }

    public int volume() { return sizeX() * sizeY() * sizeZ(); }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** A block's index in the box, X fastest then Z then Y, or -1 outside. */
    public int index(int x, int y, int z) {
        if (!contains(x, y, z)) return -1;
        return ((y - minY) * sizeZ() + (z - minZ)) * sizeX() + (x - minX);
    }

    public int x(int index) { return minX + index % sizeX(); }
    public int z(int index) { return minZ + index / sizeX() % sizeZ(); }
    public int y(int index) { return minY + index / (sizeX() * sizeZ()); }

    /** The axis with the fewest blocks, Y first among equals: a floor's or a wall's thickness. */
    public Axis thinnest() {
        if (sizeY() <= sizeX() && sizeY() <= sizeZ()) return Axis.Y;
        return sizeX() <= sizeZ() ? Axis.X : Axis.Z;
    }

    /** One block position packed into a long, the way the plan's painted blocks are keyed. */
    public static long pack(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | (long) y & 0xFFFL;
    }

    public static int unpackX(long packed) { return (int) (packed >> 38); }
    public static int unpackY(long packed) { return (int) (packed << 52 >> 52); }
    public static int unpackZ(long packed) { return (int) (packed << 26 >> 38); }
}
