package dev.observatory.flight;

import java.util.function.DoubleBinaryOperator;
import java.util.function.Supplier;

/**
 * Minecraft 1.21.1's random flight targets ({@code RandomPos}, {@code LandRandomPos},
 * {@code HoverRandomPos}, {@code AirAndWaterRandomPos} and {@code AirRandomPos}) read from an
 * {@link Airspace}, for a mob without a home restriction.
 *
 * <p>Random draws happen in the engine's order, so the same random sequence gives the same
 * target. {@code atan2} is injected because the engine uses its own table-based approximation;
 * a server passes {@code Mth::atan2} and tests may pass {@code Math::atan2}. Unknown cells are
 * never solid or water, and a target in one is refused.
 */
public final class RandomTargets {
    private static final int ATTEMPTS = 10;
    private static final double SQRT_OF_TWO = (float) Math.sqrt(2.0F);
    private static final float HALF_PI = (float) (Math.PI / 2);

    /** The random source a mob draws from: {@code RandomSource}'s calls that these helpers use. */
    public interface Rng {
        int nextInt(int bound);

        float nextFloat();

        double nextDouble();
    }

    /** The mob's position and its navigation's view of a target. */
    public interface Mover {
        double x();

        double y();

        double z();

        /** {@code PathNavigation.isStableDestination}. */
        boolean stableDestination(Airspace airspace, int x, int y, int z);

        /** {@code PathfinderMob.getWalkTargetValue}. */
        double walkTargetValue(Airspace airspace, int x, int y, int z);
    }

    public record Cell(int x, int y, int z) {}

    private final Airspace airspace;
    private final DoubleBinaryOperator atan2;

    public RandomTargets(Airspace airspace, DoubleBinaryOperator atan2) {
        this.airspace = airspace;
        this.atan2 = atan2;
    }

    public boolean solid(int x, int y, int z) { return airspace.has(x, y, z, Airspace.SOLID | Airspace.KNOWN); }

    public boolean water(int x, int y, int z) { return airspace.has(x, y, z, Airspace.WATER | Airspace.KNOWN); }

    /** {@code GoalUtils.hasMalus}, with unknown cells refused. */
    public boolean hasMalus(int x, int y, int z) {
        int flags = airspace.flags(x, y, z);
        return (flags & Airspace.KNOWN) == 0 || (flags & Airspace.TARGET_MALUS) != 0;
    }

    private boolean outsideLimits(int y) { return y < airspace.minBuildHeight() || y > airspace.maxBuildHeight(); }

    /** {@code RandomPos.generateRandomDirectionWithinRadians}: an offset, or null when it falls outside the square. */
    public Cell directionWithinRadians(Rng rng, int range, int yRange, int yOffset, double dirX, double dirZ, double maxAngle) {
        double base = atan2.applyAsDouble(dirZ, dirX) - (double) HALF_PI;
        double angle = base + (double) (2.0F * rng.nextFloat() - 1.0F) * maxAngle;
        double distance = Math.sqrt(rng.nextDouble()) * SQRT_OF_TWO * (double) range;
        double dx = -distance * Math.sin(angle);
        double dz = distance * Math.cos(angle);
        if (Math.abs(dx) > (double) range || Math.abs(dz) > (double) range) return null;
        int dy = rng.nextInt(2 * yRange + 1) - yRange + yOffset;
        return new Cell((int) Math.floor(dx), dy, (int) Math.floor(dz));
    }

    /** {@code RandomPos.generateRandomPosTowardDirection} without a restriction. */
    public Cell towardDirection(Mover mob, Cell offset) {
        return new Cell((int) Math.floor(offset.x() + mob.x()), (int) Math.floor(offset.y() + mob.y()),
                (int) Math.floor(offset.z() + mob.z()));
    }

    /** {@code LandRandomPos.generateRandomPosTowardDirection}: also needs a stable destination. */
    public Cell landTowardDirection(Mover mob, Cell offset) {
        Cell pos = towardDirection(mob, offset);
        return !outsideLimits(pos.y()) && mob.stableDestination(airspace, pos.x(), pos.y(), pos.z()) ? pos : null;
    }

    /** {@code RandomPos.moveUpOutOfSolid}. */
    public Cell moveUpOutOfSolid(Cell pos) {
        if (!solid(pos.x(), pos.y(), pos.z())) return pos;
        int y = pos.y() + 1;
        while (y < airspace.maxBuildHeight() && solid(pos.x(), y, pos.z())) y++;
        return new Cell(pos.x(), y, pos.z());
    }

    /** {@code RandomPos.moveUpToAboveSolid}. */
    public Cell moveUpToAboveSolid(Cell pos, int aboveSolid) {
        if (aboveSolid < 0) throw new IllegalArgumentException("aboveSolid was " + aboveSolid);
        if (!solid(pos.x(), pos.y(), pos.z())) return pos;
        int top = pos.y() + 1;
        while (top < airspace.maxBuildHeight() && solid(pos.x(), top, pos.z())) top++;
        int y = top;
        while (y < airspace.maxBuildHeight() && y - top < aboveSolid) {
            if (solid(pos.x(), y + 1, pos.z())) break;
            y++;
        }
        return new Cell(pos.x(), y, pos.z());
    }

    /** {@code RandomPos.generateRandomPos}: ten tries, keeping the first with the highest walk value. */
    public Cell best(Mover mob, Supplier<Cell> attempt) {
        double bestValue = Double.NEGATIVE_INFINITY;
        Cell best = null;
        for (int index = 0; index < ATTEMPTS; index++) {
            Cell pos = attempt.get();
            if (pos != null) {
                double value = mob.walkTargetValue(airspace, pos.x(), pos.y(), pos.z());
                if (value > bestValue) {
                    bestValue = value;
                    best = pos;
                }
            }
        }
        return best;
    }

    /** {@code HoverRandomPos.getPos}. */
    public Cell hover(Rng rng, Mover mob, int range, int yRange, double dirX, double dirZ, float maxAngle, int maxAboveSolid, int minAboveSolid) {
        return best(mob, () -> {
            Cell offset = directionWithinRadians(rng, range, yRange, 0, dirX, dirZ, maxAngle);
            if (offset == null) return null;
            Cell pos = landTowardDirection(mob, offset);
            if (pos == null) return null;
            pos = moveUpToAboveSolid(pos, rng.nextInt(maxAboveSolid - minAboveSolid + 1) + minAboveSolid);
            return !water(pos.x(), pos.y(), pos.z()) && !hasMalus(pos.x(), pos.y(), pos.z()) ? pos : null;
        });
    }

    /** {@code AirAndWaterRandomPos.generateRandomPos}: one attempt. */
    public Cell airAndWaterAttempt(Rng rng, Mover mob, int range, int yRange, int yOffset, double dirX, double dirZ, double maxAngle) {
        Cell offset = directionWithinRadians(rng, range, yRange, yOffset, dirX, dirZ, maxAngle);
        if (offset == null) return null;
        Cell pos = towardDirection(mob, offset);
        if (outsideLimits(pos.y())) return null;
        pos = moveUpOutOfSolid(pos);
        return hasMalus(pos.x(), pos.y(), pos.z()) ? null : pos;
    }

    /** {@code AirAndWaterRandomPos.getPos}. */
    public Cell airAndWater(Rng rng, Mover mob, int range, int yRange, int yOffset, double dirX, double dirZ, double maxAngle) {
        return best(mob, () -> airAndWaterAttempt(rng, mob, range, yRange, yOffset, dirX, dirZ, maxAngle));
    }

    /** {@code AirRandomPos.getPosTowards}: a position in the direction of {@code (towardX, towardZ)} from the mob. */
    public Cell airTowards(Rng rng, Mover mob, int range, int yRange, int yOffset, double towardX, double towardY, double towardZ, double maxAngle) {
        double dirX = towardX - mob.x(), dirZ = towardZ - mob.z();
        return best(mob, () -> {
            Cell pos = airAndWaterAttempt(rng, mob, range, yRange, yOffset, dirX, dirZ, maxAngle);
            return pos != null && !water(pos.x(), pos.y(), pos.z()) ? pos : null;
        });
    }
}
