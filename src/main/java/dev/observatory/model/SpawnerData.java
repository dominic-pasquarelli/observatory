package dev.observatory.model;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.WorldTile;
import java.util.ArrayList;
import java.util.List;

/**
 * A placed spawner's check, carried in {@link InspectionData.SpawnerView#check()}: what each block of its attempt
 * volume meets at all three feet heights, the box where mobs of its kind count against its nearby limit, the
 * attempt odds, and the spawners found nearby for planning where to stand. Every value describes the moment of
 * the check; mobs move and players come and go.
 */
public final class SpawnerData {
    private SpawnerData() {}

    /** What attempts landing in one block meet. The order is the wire value. */
    public enum Kind {
        /** Unloaded, outside inspection range, or unreadable. */
        UNKNOWN,
        /** Every attempt position in the block fits and passes the modelled spawn rules. */
        PASSES,
        /** Some positions fit, or the light rolls pass only sometimes. */
        PARTIAL,
        /** The spawn body would hit blocks. */
        BLOCKS,
        /** A solid entity such as a boat, minecart or shulker is in the way. */
        COLLIDER,
        /** A mob, player or other entity that blocks spawning overlaps the new mob's body. */
        MOB_IN_WAY,
        /** Fluid inside the new mob's body. */
        LIQUID,
        /** The light rules never pass here. */
        TOO_BRIGHT,
        /** Hostile mobs do not spawn on Peaceful. */
        PEACEFUL,
        /** The spawner's stored light ranges reject this block. */
        CUSTOM_RULE,
        /** A silverfish spawner skips blocks within 5 blocks of a player. */
        PLAYER_NEAR,
        /** The body fits, but this mob's own spawn rules are not modelled. */
        NOT_MODELLED;

        /** Whether some attempts landing here can spawn a mob. */
        public boolean spawns() { return this == PASSES || this == PARTIAL; }
    }

    /** Which spawn rules the check applied. The order is the wire value. */
    public enum Rules {
        /** Zombie, skeleton, spider and cave spider: the two light rolls, then the walking light limit. */
        DARK_MONSTER,
        /** Blaze: any light for placement, then the walking light limit. */
        ANY_LIGHT_MONSTER,
        /** Silverfish: no player within 5 blocks, and the walking light limit unless on stone it can infest. */
        SILVERFISH,
        /** Magma cube: only the difficulty. */
        MAGMA_CUBE,
        /** The spawner's stored light ranges replace the mob's own rules. */
        CUSTOM,
        /** Another mob, or extra entity data: the body is checked but its spawn rules are not. */
        NOT_MODELLED,
        /** The spawner has no next mob. */
        NO_ENTITY
    }

    /** How the nearby count was made. The order is the wire value. */
    public enum CountBasis {
        /** A vanilla mob counted by type, which matches the engine's exact-class count for vanilla mobs. */
        VANILLA,
        /** A modded mob counted by type and by the class of any of its kind found in the box. */
        MODDED,
        /** The box was not fully loaded or within inspection range. */
        UNAVAILABLE
    }

    /**
     * One block of the attempt volume, at the feet height {@code y}. {@code fit} is the share of this block's
     * attempts whose body fits, and {@code rule} the chance its spawn rules pass, both in 0..255. {@code limit}
     * names what keeps a {@link Kind#PARTIAL} block below a full pass; for other kinds it repeats {@code kind}.
     */
    public record Cell(int x, int y, int z, Kind kind, Kind limit, int fit, int rule) {
        public Cell {
            if (fit < 0 || fit > 255 || rule < 0 || rule > 255) throw new IllegalArgumentException("Share out of range");
        }

        /** The chance an attempt landing in this block spawns a mob, from the rounded shares. */
        public double passShare() { return kind.spawns() ? fit / 255.0 * (rule / 255.0) : 0; }
    }

    /** A mob counted toward the nearby limit, as its bounding box. */
    public record Body(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {}

    /**
     * A placed spawner found near the viewer. {@code range} is its required player range, or -1 when any player
     * in the dimension keeps it running. {@code active} is whether a player kept it running at the check.
     */
    public record Site(int x, int y, int z, String entityId, int range, boolean active) {}

    /**
     * The new parts of a spawner check.
     *
     * <ul>
     * <li>{@code clicked}: the player picked this spawner rather than taking the nearest.</li>
     * <li>{@code range}: the required player range, or -1 for any distance.</li>
     * <li>{@code countBox}: where mobs of the spawner's kind count, null when the spawn range isn't modelled;
     *     {@code counted} holds up to {@link InspectionLimits#MAX_SPAWNER_BODIES} of them.</li>
     * <li>{@code cells}: attempt blocks in raster order, feet height {@code y - 1} first, then rows by Z and
     *     columns by X across {@code 2 * cellRadius + 1}; {@code plannedCells} is how many a finished check has.</li>
     * <li>{@code passOdds}: the share of all attempts that would spawn a mob, or -1 when the rules aren't
     *     modelled or the check is unfinished. {@code fitOdds} is the share whose body fits, -1 while unfinished.
     *     {@code unknownOdds} is the share landing on unknown blocks or beyond the checked radius.
     *     {@code lightSampled}: the dimension's light rule was estimated from samples.</li>
     * <li>{@code sites}: up to {@link InspectionLimits#MAX_SPAWNER_SITES} spawners found near the viewer, nearest
     *     this one first, including it; {@code sitesFound} counts all that were found.</li>
     * </ul>
     */
    public record Check(BlockPoint block, boolean clicked, Rules rules, boolean extraData, int range,
            CountBasis countBasis, BlockBounds countBox, List<Body> counted,
            int cellRadius, List<Cell> cells, int plannedCells,
            float passOdds, float fitOdds, float unknownOdds, boolean lightSampled,
            List<Site> sites, int sitesFound) {
        public Check {
            counted = List.copyOf(counted);
            cells = List.copyOf(cells);
            sites = List.copyOf(sites);
        }

        public boolean cellsComplete() { return cells.size() == plannedCells; }

        /** The planned cell count for a radius: three feet heights of a square. */
        public static int planned(int cellRadius) {
            int width = 2 * cellRadius + 1;
            return 3 * width * width;
        }
    }

    /**
     * The check's blocks as World tiles in the codes the World layer has used since the spawner layer began:
     * 0 unknown, 1 blocks, 2 rules, 3 spawns, 5 entity, 6 liquid. Observation schema 1 keeps these; the
     * {@link Check} holds the detail. Both the server and the decoder build tiles with this one function.
     */
    public static List<WorldTile> legacyTiles(Check check) {
        if (check == null) return List.of();
        var tiles = new ArrayList<WorldTile>(check.cells().size());
        for (Cell cell : check.cells()) tiles.add(new WorldTile(cell.x(), cell.y(), cell.z(), legacyCode(cell.kind())));
        return tiles;
    }

    static int legacyCode(Kind kind) {
        return switch (kind) {
            case UNKNOWN, NOT_MODELLED -> 0;
            case BLOCKS -> 1;
            case TOO_BRIGHT, PEACEFUL, CUSTOM_RULE, PLAYER_NEAR -> 2;
            case PASSES, PARTIAL -> 3;
            case COLLIDER, MOB_IN_WAY -> 5;
            case LIQUID -> 6;
        };
    }
}
