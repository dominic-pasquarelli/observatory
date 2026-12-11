package dev.observatory.client;

import dev.observatory.client.WanderClient.Layer;
import dev.observatory.model.WanderData.Cell;
import dev.observatory.model.WanderData.View;

/**
 * How a spot's odds compare with an even share: the chance each spot would have if every
 * pickable spot were equally likely. Heat tiles and panel text both use it, so a spot that is 7
 * times as likely as its neighbours reads that way whatever the size of the area. Pure: it reads
 * only the view.
 */
final class WanderHeat {
    /** Ratios this many doublings above or below even get the full color. */
    static final double FULL_DOUBLINGS = 3;

    private WanderHeat() {}

    /** Each pickable spot's chance if the picks were spread evenly; 0 when there are none. */
    static double even(View view, Layer layer) {
        int spots = 0;
        for (Cell cell : view.cells()) if (odds(cell, layer) > 0) spots++;
        if (spots == 0) return 0;
        double picked = 1 - (layer == Layer.NEXT ? view.nextNone() : view.pullNone());
        return Math.max(0, picked) / spots;
    }

    /** The spot's chance on this layer: next-pick or area-pull odds. */
    static double chance(View view, Cell cell, Layer layer) {
        return layer == Layer.NEXT ? view.next(cell) : layer == Layer.AREA ? view.pull(cell) : 0;
    }

    /** How many times an even share the spot's chance is; 0 for spots that can't be picked. */
    static double ratio(View view, Cell cell, Layer layer, double even) {
        return even > 0 ? chance(view, cell, layer) / even : 0;
    }

    /** Where a ratio sits on the heat scale: -1 at an eighth of even or less, 0 at even, 1 at 8 times or more. */
    static double position(double ratio) {
        if (!(ratio > 0)) return -1;
        return Math.clamp(Math.log(ratio) / Math.log(2) / FULL_DOUBLINGS, -1, 1);
    }

    private static int odds(Cell cell, Layer layer) {
        return layer == Layer.NEXT ? cell.next() : layer == Layer.AREA ? cell.pull() : 0;
    }
}
