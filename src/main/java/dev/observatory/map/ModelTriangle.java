package dev.observatory.map;

/** Textured geometry in block-local coordinates, with UV origin at the upper left of the sprite. */
record ModelTriangle(Vertex a, Vertex b, Vertex c, BlockTextureResolver.Sprite sprite, double shade) {
    record Vertex(double x, double y, double z, double u, double v) {
        Vertex rotate(int xTurns, int yTurns) {
            double x = this.x, y = this.y, z = this.z;
            for (int turn = 0; turn < xTurns; turn++) {
                double previousY = y;
                y = z;
                z = 1 - previousY;
            }
            for (int turn = 0; turn < yTurns; turn++) {
                double previousX = x;
                x = 1 - z;
                z = previousX;
            }
            return new Vertex(x, y, z, u, v);
        }
    }

    static double shade(Vertex a, Vertex b, Vertex c) {
        double abx = b.x - a.x, aby = b.y - a.y, abz = b.z - a.z;
        double acx = c.x - a.x, acy = c.y - a.y, acz = c.z - a.z;
        double x = aby * acz - abz * acy;
        double y = abz * acx - abx * acz;
        double z = abx * acy - aby * acx;
        double weight = Math.abs(x) + Math.abs(y) + Math.abs(z);
        if (weight < 1e-10) return 1;
        return (Math.abs(x) * (x < 0 ? .72 : .56) + Math.abs(y) * (y < 0 ? .46 : 1.05)
                + Math.abs(z) * (z < 0 ? .66 : .82)) / weight;
    }
}
