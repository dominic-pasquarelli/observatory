package dev.observatory.palette;

import java.util.Arrays;

/** Minimum-cost assignment of every row to a different column (the Hungarian method). */
final class Assignment {
    private Assignment() {}

    /**
     * @param cost a rectangular matrix with no more rows than columns
     * @return the column chosen for each row; no column is used twice
     */
    static int[] solve(double[][] cost) {
        int n = cost.length;
        if (n == 0) return new int[0];
        int m = cost[0].length;
        if (m < n) throw new IllegalArgumentException("Need at least as many columns as rows");
        double[] u = new double[n + 1], v = new double[m + 1];
        int[] owner = new int[m + 1], way = new int[m + 1];
        double[] slack = new double[m + 1];
        boolean[] used = new boolean[m + 1];
        for (int row = 1; row <= n; row++) {
            owner[0] = row;
            int column = 0;
            Arrays.fill(slack, Double.POSITIVE_INFINITY);
            Arrays.fill(used, false);
            do {
                used[column] = true;
                int current = owner[column], next = 0;
                double delta = Double.POSITIVE_INFINITY;
                for (int j = 1; j <= m; j++) {
                    if (used[j]) continue;
                    double reduced = cost[current - 1][j - 1] - u[current] - v[j];
                    if (reduced < slack[j]) {
                        slack[j] = reduced;
                        way[j] = column;
                    }
                    if (slack[j] < delta) {
                        delta = slack[j];
                        next = j;
                    }
                }
                for (int j = 0; j <= m; j++) {
                    if (used[j]) {
                        u[owner[j]] += delta;
                        v[j] -= delta;
                    } else {
                        slack[j] -= delta;
                    }
                }
                column = next;
            } while (owner[column] != 0);
            do {
                int previous = way[column];
                owner[column] = owner[previous];
                column = previous;
            } while (column != 0);
        }
        int[] result = new int[n];
        for (int j = 1; j <= m; j++) {
            if (owner[j] != 0) result[owner[j] - 1] = j - 1;
        }
        return result;
    }
}
