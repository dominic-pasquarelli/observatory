package dev.observatory.server.pathing;

import dev.observatory.flight.Airspace;
import java.util.function.BooleanSupplier;
import net.minecraft.world.level.pathfinder.PathType;

/**
 * Minecraft 1.21.1's flight path types for a one-block flying mob, worked out from an
 * {@link AirspaceCapture} without touching the world.
 *
 * <p>For each cell this follows {@code FlyNodeEvaluator.getPathType}: the block's own type, the
 * ground or hazard beneath an open cell, then the neighbour check. The body type then applies
 * {@code WalkNodeEvaluator.getPathTypeWithinMobBB} for doors and rails and
 * {@code getPathTypeOfMob}'s choice. Random target rules separately use the ground type
 * ({@code WalkNodeEvaluator.getPathTypeStatic}), so a cell also records whether the mob has a cost
 * there. A GameTest compares the results with the engine's own evaluator.
 *
 * <p>Two engine details depend on where the mob stands and are taken at their usual value: a
 * cell above a fence counts as a fence even under the mob, and a rail is never passable because
 * the mob is not riding one. Bodies wider or taller than one block are not supported.
 *
 * <p>Safe on any thread once the capture is complete.
 */
public final class FlyRules {
    private static final PathType[] TYPES = PathType.values();

    /**
     * A flying mob's pathfinding profile.
     *
     * @param malus the mob's cost for each path type, by ordinal
     */
    public record Profile(float[] malus, boolean canOpenDoors, boolean canPassDoors) {
        public Profile {
            if (malus.length != TYPES.length) throw new IllegalArgumentException("One cost per path type");
            malus = malus.clone();
        }

        public float malus(PathType type) { return malus[type.ordinal()]; }
    }

    private final AirspaceCapture capture;
    private final Profile profile;

    private FlyRules(AirspaceCapture capture, Profile profile) {
        this.capture = capture;
        this.profile = profile;
    }

    /**
     * Builds the airspace for every capture cell except the one-block margin. A cell is unknown
     * when any block its type reads is unknown. Returns null if {@code cancelled} turns true.
     */
    public static Airspace airspace(AirspaceCapture capture, Profile profile, BooleanSupplier cancelled) {
        if (!capture.complete()) throw new IllegalStateException("Capture still running");
        if (capture.sizeX < 3 || capture.sizeY < 3 || capture.sizeZ < 3) throw new IllegalArgumentException("Capture has no inner cells");
        var rules = new FlyRules(capture, profile);
        var builder = new Airspace.Builder(capture.minX + 1, capture.minY + 1, capture.minZ + 1,
                capture.sizeX - 2, capture.sizeY - 2, capture.sizeZ - 2, capture.minBuildHeight, capture.maxBuildHeight);
        int maxX = capture.minX + capture.sizeX - 1, maxY = capture.minY + capture.sizeY - 1, maxZ = capture.minZ + capture.sizeZ - 1;
        for (int y = capture.minY + 1; y < maxY; y++) {
            if (cancelled.getAsBoolean()) return null;
            for (int z = capture.minZ + 1; z < maxZ; z++) {
                for (int x = capture.minX + 1; x < maxX; x++) {
                    if (!rules.neighbourhoodKnown(x, y, z)) continue;
                    PathType body = rules.bodyType(x, y, z);
                    float cost = profile.malus(body);
                    int bits = capture.flags[capture.index(x, y, z)];
                    if (body == PathType.WALKABLE) bits |= Airspace.WALKABLE;
                    if (profile.malus(rules.groundType(x, y, z)) != 0.0F) bits |= Airspace.TARGET_MALUS;
                    builder.set(x, y, z, cost < 0 ? -1 : cost, bits);
                }
            }
        }
        return builder.build();
    }

    private boolean neighbourhoodKnown(int x, int y, int z) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if ((capture.flags[capture.index(x + dx, y + dy, z + dz)] & Airspace.KNOWN) == 0) return false;
                }
            }
        }
        return true;
    }

    private PathType raw(int x, int y, int z) { return TYPES[capture.raw[capture.index(x, y, z)]]; }

    /** FlyNodeEvaluator.getPathType. */
    PathType flyType(int x, int y, int z) {
        PathType type = raw(x, y, z);
        if (type == PathType.OPEN && y >= capture.minBuildHeight + 1) {
            PathType below = raw(x, y - 1, z);
            if (below == PathType.DAMAGE_FIRE || below == PathType.LAVA) {
                type = PathType.DAMAGE_FIRE;
            } else if (below == PathType.DAMAGE_OTHER) {
                type = PathType.DAMAGE_OTHER;
            } else if (below == PathType.COCOA) {
                type = PathType.COCOA;
            } else if (below == PathType.FENCE) {
                type = PathType.FENCE;
            } else {
                type = below != PathType.WALKABLE && below != PathType.OPEN && below != PathType.WATER
                        ? PathType.WALKABLE : PathType.OPEN;
            }
        }
        if (type == PathType.WALKABLE || type == PathType.OPEN) type = neighbourType(x, y, z, type);
        return type;
    }

    /** The one-block body's type: getPathTypeWithinMobBB's door and rail rules, then getPathTypeOfMob's choice. */
    PathType bodyType(int x, int y, int z) {
        PathType type = flyType(x, y, z);
        if (type == PathType.DOOR_WOOD_CLOSED && profile.canOpenDoors() && profile.canPassDoors()) type = PathType.WALKABLE_DOOR;
        if (type == PathType.DOOR_OPEN && !profile.canPassDoors()) type = PathType.BLOCKED;
        if (type == PathType.RAIL) type = PathType.UNPASSABLE_RAIL;
        // With one type in the set, getPathTypeOfMob returns it. Its final rule turns a free type
        // back into OPEN only when the block itself is OPEN, which these adjustments never leave.
        return type;
    }

    /** WalkNodeEvaluator.getPathTypeStatic, which random target rules check through GoalUtils.hasMalus. */
    PathType groundType(int x, int y, int z) {
        PathType type = raw(x, y, z);
        if (type != PathType.OPEN || y < capture.minBuildHeight + 1) return type;
        return switch (raw(x, y - 1, z)) {
            case OPEN, WATER, LAVA, WALKABLE -> PathType.OPEN;
            case DAMAGE_FIRE -> PathType.DAMAGE_FIRE;
            case DAMAGE_OTHER -> PathType.DAMAGE_OTHER;
            case STICKY_HONEY -> PathType.STICKY_HONEY;
            case POWDER_SNOW -> PathType.DANGER_POWDER_SNOW;
            case DAMAGE_CAUTIOUS -> PathType.DAMAGE_CAUTIOUS;
            case TRAPDOOR -> PathType.DANGER_TRAPDOOR;
            default -> neighbourType(x, y, z, PathType.WALKABLE);
        };
    }

    /** checkNeighbourBlocks over the captured adjacent types, in the engine's order. */
    private PathType neighbourType(int x, int y, int z, PathType fallback) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    byte adjacent = capture.adjacent[capture.index(x + dx, y + dy, z + dz)];
                    if (adjacent != AirspaceCapture.NO_TYPE) return TYPES[adjacent];
                }
            }
        }
        return fallback;
    }
}
