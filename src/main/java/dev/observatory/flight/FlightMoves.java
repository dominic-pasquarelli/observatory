package dev.observatory.flight;

/**
 * The 26 moves of Minecraft 1.21.1's {@code FlyNodeEvaluator.getNeighbors}, in the engine's order.
 *
 * <p>Straight moves need only their own cell. A diagonal across one axis pair also needs the two
 * straight cells beside it, and a diagonal across all three axes needs every other cell of the
 * 2x2x2 cube it crosses. The order matters to the path search: it decides which of two equally
 * good nodes enters the open set first.
 */
public final class FlightMoves {
    public static final int COUNT = 26;
    static final int[] DX = new int[COUNT], DY = new int[COUNT], DZ = new int[COUNT];
    static final int[][] REQUIRES = new int[COUNT][];

    static {
        move(0, 0, 0, 1);
        move(1, -1, 0, 0);
        move(2, 1, 0, 0);
        move(3, 0, 0, -1);
        move(4, 0, 1, 0);
        move(5, 0, -1, 0);
        move(6, 0, 1, 1, 0, 4);
        move(7, -1, 1, 0, 1, 4);
        move(8, 1, 1, 0, 2, 4);
        move(9, 0, 1, -1, 3, 4);
        move(10, 0, -1, 1, 0, 5);
        move(11, -1, -1, 0, 1, 5);
        move(12, 1, -1, 0, 2, 5);
        move(13, 0, -1, -1, 3, 5);
        move(14, 1, 0, -1, 3, 2);
        move(15, 1, 0, 1, 0, 2);
        move(16, -1, 0, -1, 3, 1);
        move(17, -1, 0, 1, 0, 1);
        move(18, 1, 1, -1, 14, 3, 2, 4, 9, 8);
        move(19, 1, 1, 1, 15, 0, 2, 4, 6, 8);
        move(20, -1, 1, -1, 16, 3, 1, 4, 9, 7);
        move(21, -1, 1, 1, 17, 0, 1, 4, 6, 7);
        move(22, 1, -1, -1, 14, 3, 2, 5, 13, 12);
        move(23, 1, -1, 1, 15, 0, 2, 5, 10, 12);
        move(24, -1, -1, -1, 16, 3, 1, 5, 13, 11);
        move(25, -1, -1, 1, 17, 0, 1, 5, 10, 11);
    }

    private static void move(int index, int dx, int dy, int dz, int... requires) {
        DX[index] = dx;
        DY[index] = dy;
        DZ[index] = dz;
        REQUIRES[index] = requires;
    }

    private FlightMoves() {}

    public static int dx(int move) { return DX[move]; }
    public static int dy(int move) { return DY[move]; }
    public static int dz(int move) { return DZ[move]; }

    /**
     * Which moves out of {@code (x, y, z)} the evaluator offers, as a bit set over move indices,
     * given only the cells' acceptance. Closed nodes are a search's concern and are not checked.
     */
    public static int allowed(Airspace airspace, int x, int y, int z) {
        int accepted = 0;
        for (int move = 0; move < COUNT; move++) {
            if (airspace.accepted(x + DX[move], y + DY[move], z + DZ[move])) accepted |= 1 << move;
        }
        int allowed = 0;
        for (int move = 0; move < COUNT; move++) {
            if ((accepted & (1 << move)) == 0) continue;
            boolean ok = true;
            for (int required : REQUIRES[move]) {
                if ((accepted & (1 << required)) == 0) {
                    ok = false;
                    break;
                }
            }
            if (ok) allowed |= 1 << move;
        }
        return allowed;
    }
}
