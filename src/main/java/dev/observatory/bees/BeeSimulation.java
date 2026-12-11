package dev.observatory.bees;

import dev.observatory.flight.Airspace;
import dev.observatory.flight.FlightSearch;
import dev.observatory.flight.FlightSearch.FlightPath;
import dev.observatory.flight.RandomTargets;
import dev.observatory.flight.RandomTargets.Cell;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;

/**
 * A model of vanilla bees, replayed over a captured {@link Airspace} for several in-game days.
 *
 * <p>Each bee runs Minecraft 1.21.1's bee goals in the engine's order and cadence: entering a
 * hive, pollinating, finding a hive, going home, returning to a remembered flower and wandering,
 * with a full goal pass every other tick and pollination every tick. Targets come from the
 * engine's random-position rules ({@link RandomTargets}) and routes from its flight search
 * ({@link FlightSearch}). Hives hold three bees, release them by day through their front, and
 * remember a flower.
 *
 * <p>It is a model, not the game: bees move at a steady estimated speed along their route with
 * no physics, face the way they last moved, and meet no players, mobs, breeding, anger or weather
 * changes. Damage follows the vanilla timings for wither roses, drowning, fire, lava and cactus,
 * without healing. The terrain never changes, so crops bees grow and blocks players place are not
 * seen. Results are estimates of tendencies over many runs.
 */
public final class BeeSimulation {
    public enum Activity { IDLE, WANDER, POLLINATE, GO_HOME, GO_TO_FLOWER }

    public enum EventKind {
        /** The bee was 32 blocks or more from its hive and forgot it. */
        FORGOT_HIVE,
        /** It reached its hive to find it full, and forgot it. */
        HIVE_FULL,
        /** No route home, or the trip took too long: it forgot and blacklisted the hive. */
        HOMING_FAILED,
        /** It kept planning the same route home without arriving. */
        HOMING_STUCK,
        /** A homeless bee chose a hive with space within 20 blocks. */
        FOUND_HIVE,
        /** It flew out of the surveyed space or into unloaded terrain. */
        LEFT_AREA,
        DIED
    }

    public enum Harm { WITHER, DROWNING, FIRE, LAVA, CACTUS, STING }

    /**
     * @param hive the hive concerned, or -1
     * @param distance block distance from that hive, or from the clicked hive when none
     */
    public record Event(EventKind kind, Activity activity, Harm harm, int x, int y, int z, int run, long tick, int hive, int distance) {}

    /**
     * @param fillHives start every hive full of fresh bees instead of the bees seen now
     * @param trailBees how many bees of the first run keep a trail
     */
    public record Options(int days, int runs, long seed, boolean fillHives, int trailBees, int trailEvery, int trailPoints) {
        public Options {
            if (days < 1 || days > 10) throw new IllegalArgumentException("days must be 1 to 10");
            if (runs < 1 || runs > 64) throw new IllegalArgumentException("runs must be 1 to 64");
            if (trailEvery < 1) throw new IllegalArgumentException("trailEvery must be positive");
        }
    }

    public record Totals(long outsideTicks, long nightOutsideTicks, long homelessTicks, long beyondWanderTicks,
                         long beyondForgetTicks, long trappedTicks, int endHome, int endHomeless, int endLeft, int endDied,
                         int honeyDeliveries, int pollinations) {}

    /**
     * @param runs runs completed; with {@code cancelled}, a cut-short run's ticks still count
     * @param beesPerRun bees at the start of each run
     * @param dwell outside bee-ticks per airspace cell, over all runs
     * @param pollinations completed pollinations per flower cell index, over all runs
     * @param events the first {@link #MAX_EVENTS} events
     * @param eventCounts every event, by kind then by what the bee was doing
     * @param deaths deaths by harm
     * @param honey honey deliveries per hive, over all runs
     */
    public record Result(int runs, int days, int beesPerRun, int[] dwell, Map<Integer, Integer> pollinations,
                         List<Event> events, int[][] eventCounts, int[] deaths, List<List<Cell>> trails, int[] honey,
                         Totals totals, boolean cancelled) {
        public int count(EventKind kind) {
            int total = 0;
            for (int value : eventCounts[kind.ordinal()]) total += value;
            return total;
        }

        public int count(EventKind kind, Activity activity) { return eventCounts[kind.ordinal()][activity.ordinal()]; }
    }

    public static final int MAX_EVENTS = 4096;

    private static final float HALF_PI = (float) (Math.PI / 2);
    private static final float TENTH_PI = (float) (Math.PI / 10);
    private static final int DAY = 24000;

    private final Airspace airspace;
    private final ApiarySeed seed;
    private final Options options;
    private final FlightSearch search;
    private final RandomTargets targets;
    private final FlowerSearch flowers;
    private final BooleanSupplier cancelled;

    // Accumulated over runs.
    private final int[] dwell;
    private final Map<Integer, Integer> pollinations = new HashMap<>();
    private final List<Event> events = new ArrayList<>();
    private final int[][] eventCounts = new int[EventKind.values().length][Activity.values().length];
    private final int[] deaths = new int[Harm.values().length];
    private final List<List<Cell>> trails = new ArrayList<>();
    private final int[] honey;
    private long outsideTicks, nightOutsideTicks, homelessTicks, beyondWanderTicks, beyondForgetTicks, trappedTicks;
    private int endHome, endHomeless, endLeft, endDied, honeyDeliveries, completedPollinations;

    // Per run.
    private SplittableRandom random;
    private RandomTargets.Rng rng;
    private List<Hive> hives;
    private List<Agent> outside;
    private int run;
    private long tick;
    private boolean night;

    private BeeSimulation(Airspace airspace, ApiarySeed seed, Options options, DoubleBinaryOperator atan2, BooleanSupplier cancelled) {
        this.airspace = airspace;
        this.seed = seed;
        this.options = options;
        this.search = new FlightSearch(airspace);
        this.targets = new RandomTargets(airspace, atan2);
        this.flowers = new FlowerSearch(airspace);
        this.cancelled = cancelled;
        this.dwell = new int[airspace.cellCount()];
        this.honey = new int[seed.hives().size()];
    }

    public static Result run(Airspace airspace, ApiarySeed seed, Options options, DoubleBinaryOperator atan2, BooleanSupplier cancelled) {
        return new BeeSimulation(airspace, seed, options, atan2, cancelled).runAll();
    }

    private Result runAll() {
        int beesPerRun = 0;
        int completed = 0;
        boolean stopped = false;
        long ticks = (long) options.days() * DAY;
        for (run = 0; run < options.runs() && !stopped; run++) {
            random = new SplittableRandom(options.seed() * 31 + run);
            rng = new RandomTargets.Rng() {
                @Override public int nextInt(int bound) { return random.nextInt(bound); }
                @Override public float nextFloat() { return (random.nextInt() >>> 8) * 0x1.0p-24f; }
                @Override public double nextDouble() { return random.nextDouble(); }
            };
            List<Agent> all = setUp();
            beesPerRun = all.size();
            for (tick = 0; tick < ticks; tick++) {
                if ((tick & 1023) == 0 && cancelled.getAsBoolean()) {
                    stopped = true;
                    break;
                }
                night = seed.world().isNight(tick);
                for (Hive hive : hives) tickHive(hive);
                for (Agent bee : List.copyOf(outside)) {
                    if (bee.state == State.OUTSIDE) tickBee(bee);
                }
                outside.removeIf(bee -> bee.state != State.OUTSIDE);
                if (outside.isEmpty() && hives.stream().allMatch(hive -> hive.occupants.isEmpty())) break;
            }
            // A run cut short has no end state; what it saw so far still counts in the totals.
            if (stopped) break;
            completed++;
            for (Agent bee : all) {
                switch (bee.state) {
                    case INSIDE -> endHome++;
                    case OUTSIDE -> {
                        if (bee.hive >= 0) endHome++;
                        else endHomeless++;
                    }
                    case LEFT -> endLeft++;
                    case DEAD -> endDied++;
                }
            }
        }
        Totals totals = new Totals(outsideTicks, nightOutsideTicks, homelessTicks, beyondWanderTicks, beyondForgetTicks,
                trappedTicks, endHome, endHomeless, endLeft, endDied, honeyDeliveries, completedPollinations);
        return new Result(completed, options.days(), beesPerRun, dwell, Map.copyOf(pollinations), List.copyOf(events),
                eventCounts, deaths, List.copyOf(trails), honey, totals, stopped);
    }

    private List<Agent> setUp() {
        hives = new ArrayList<>();
        outside = new ArrayList<>();
        List<Agent> all = new ArrayList<>();
        for (int index = 0; index < seed.hives().size(); index++) {
            ApiarySeed.Hive source = seed.hives().get(index);
            Hive hive = new Hive(index, source);
            hives.add(hive);
            List<ApiarySeed.Occupant> occupants = new ArrayList<>(source.occupants());
            if (options.fillHives()) {
                occupants.clear();
                for (int count = 0; count < BeeRules.HIVE_CAPACITY; count++) {
                    occupants.add(new ApiarySeed.Occupant(false, random.nextInt(BeeRules.HIVE_STAY_WITHOUT_NECTAR + 1),
                            BeeRules.HIVE_STAY_WITHOUT_NECTAR, BeeRules.MAX_HEALTH));
                }
            }
            for (ApiarySeed.Occupant occupant : occupants) {
                Agent bee = new Agent(all.size(), occupant.health());
                bee.nectar = occupant.nectar();
                bee.state = State.INSIDE;
                hive.occupants.add(new Stay(bee, occupant.ticksInHive(), occupant.minTicksInHive()));
                all.add(bee);
            }
        }
        if (!options.fillHives()) {
            for (ApiarySeed.Bee source : seed.bees()) {
                Agent bee = new Agent(all.size(), source.health());
                bee.x = source.x();
                bee.y = source.y();
                bee.z = source.z();
                bee.hive = source.hive();
                bee.nectar = source.nectar();
                bee.savedFlower = source.savedFlower();
                bee.stung = source.stung();
                bee.state = State.OUTSIDE;
                bee.cooldownFlower = 20 + random.nextInt(41);
                outside.add(bee);
                all.add(bee);
            }
        }
        if (run == 0) {
            for (int index = 0; index < Math.min(options.trailBees(), all.size()); index++) {
                all.get(index).trail = new ArrayList<>();
                trails.add(all.get(index).trail);
            }
        }
        return all;
    }

    // ---- Hives -------------------------------------------------------------------------------

    private void tickHive(Hive hive) {
        for (Iterator<Stay> iterator = hive.occupants.iterator(); iterator.hasNext(); ) {
            Stay stay = iterator.next();
            if (stay.ticksInHive++ > stay.minTicks) {
                // BeehiveBlockEntity.releaseOccupant: never by night or in rain, never through a blocked front.
                if (night || seed.world().raining()) continue;
                if (hive.source.frontBlocked()) {
                    trappedTicks++;
                    continue;
                }
                release(hive, stay.bee);
                iterator.remove();
            }
        }
    }

    private void release(Hive hive, Agent bee) {
        ApiarySeed.Hive source = hive.source;
        bee.resetOnRelease();
        bee.x = source.x() + 0.5 + 0.9 * source.frontX();
        bee.y = source.y() + 0.2;
        bee.z = source.z() + 0.5 + 0.9 * source.frontZ();
        bee.hive = hive.index;
        bee.cooldownFlower = 20 + random.nextInt(41);
        bee.phase = random.nextInt(2);
        if (hive.savedFlower != null && bee.savedFlower == null && rng.nextFloat() < 0.9F) bee.savedFlower = hive.savedFlower;
        if (bee.nectar) {
            bee.nectar = false;
            honey[hive.index]++;
            honeyDeliveries++;
        }
        bee.state = State.OUTSIDE;
        outside.add(bee);
    }

    private void enterHive(Agent bee) {
        Hive hive = hives.get(bee.hive);
        hive.occupants.add(new Stay(bee, 0, bee.nectar ? BeeRules.HIVE_STAY_WITH_NECTAR : BeeRules.HIVE_STAY_WITHOUT_NECTAR));
        if (bee.savedFlower != null && (hive.savedFlower == null || random.nextBoolean())) hive.savedFlower = bee.savedFlower;
        bee.state = State.INSIDE;
        bee.goal = Activity.IDLE;
        bee.path = null;
    }

    // ---- One bee tick ------------------------------------------------------------------------

    private void tickBee(Agent bee) {
        bee.age++;
        boolean fullPass = bee.age <= 1 || ((bee.age + bee.phase) & 1) == 0;
        if (fullPass) {
            goals(bee);
        } else if (bee.goal == Activity.POLLINATE) {
            pollinateTick(bee);
        }
        if (bee.state != State.OUTSIDE) return;

        if (bee.pollinating) {
            if (bee.savedFlower != null) {
                Cell flower = bee.savedFlower;
                moveStraight(bee, flower.x() + 0.5, flower.y() + 0.6, flower.z() + 0.5, BeeRules.POLLINATE_SPEED);
            }
        } else {
            navigationTick(bee);
        }

        int bx = bee.blockX(), by = bee.blockY(), bz = bee.blockZ();
        int index = airspace.index(bx, by, bz);
        if (index < 0 || !airspace.known(bx, by, bz)) {
            leave(bee);
            return;
        }
        int flags = airspace.flagsAt(index);
        // Bee.customServerAiStep: drowning, the sting countdown and time without nectar.
        bee.underwater = (flags & Airspace.WATER) != 0 ? bee.underwater + 1 : 0;
        if (bee.underwater > BeeRules.UNDERWATER_GRACE) hurt(bee, Harm.DROWNING);
        if (bee.stung) {
            bee.timeSinceSting++;
            if (bee.timeSinceSting % 5 == 0 && random.nextInt(Math.max(1, Math.min(1200, 1200 - bee.timeSinceSting))) == 0) {
                die(bee, Harm.STING);
                return;
            }
        }
        if (!bee.nectar) bee.ticksWithoutNectar++;
        contact(bee, flags);
        if (bee.state != State.OUTSIDE) return;

        // Bee.aiStep after the goals: countdowns, then a hive more than 32 blocks away is forgotten.
        if (bee.stayOut > 0) bee.stayOut--;
        if (bee.cooldownHive > 0) bee.cooldownHive--;
        if (bee.cooldownFlower > 0) bee.cooldownFlower--;
        if (bee.age % 20 == 0 && bee.hive >= 0 && tooFar(bee, hiveCell(bee.hive))) {
            record(EventKind.FORGOT_HIVE, bee, null, bee.hive);
            bee.hive = -1;
        }
        account(bee, index);
    }

    private void contact(Agent bee, int flags) {
        if ((flags & BeeRules.LAVA) != 0) {
            die(bee, Harm.LAVA);
            return;
        }
        if ((flags & BeeRules.WITHER) != 0 && seed.world().witherHurts()) hurt(bee, Harm.WITHER);
        if ((flags & BeeRules.CACTUS) != 0) hurt(bee, Harm.CACTUS);
        if ((flags & BeeRules.FIRE) != 0) {
            hurt(bee, Harm.FIRE);
            bee.burning = Math.max(bee.burning, 160);
        }
        if (bee.burning > 0 && bee.state == State.OUTSIDE) {
            bee.burning--;
            if (bee.burning % 20 == 0) hurt(bee, Harm.FIRE);
        }
    }

    private void hurt(Agent bee, Harm harm) {
        if (bee.state != State.OUTSIDE) return;
        // Bee.hurt stops pollination before invulnerability decides whether the hit lands, so a bee
        // inside a wither rose or a cactus can never finish pollinating there.
        bee.pollinating = false;
        if (bee.lastHurt >= 0 && bee.age - bee.lastHurt < BeeRules.HURT_INTERVAL) return;
        bee.lastHurt = bee.age;
        bee.damage += 1;
        if (bee.damage >= bee.health) die(bee, harm);
    }

    private void die(Agent bee, Harm harm) {
        record(EventKind.DIED, bee, harm, bee.hive);
        bee.state = State.DEAD;
    }

    private void leave(Agent bee) {
        record(EventKind.LEFT_AREA, bee, null, bee.hive);
        bee.state = State.LEFT;
    }

    private void account(Agent bee, int index) {
        dwell[index]++;
        outsideTicks++;
        if (night) nightOutsideTicks++;
        if (bee.hive < 0) homelessTicks++;
        Cell home = bee.hive >= 0 ? hiveCell(bee.hive) : hiveCell(0);
        if (home != null) {
            long distance = distSqr(home, bee.blockX(), bee.blockY(), bee.blockZ());
            if (distance >= (long) BeeRules.WANDER_HOME_DISTANCE * BeeRules.WANDER_HOME_DISTANCE) beyondWanderTicks++;
            if (distance >= (long) BeeRules.FORGET_HIVE_DISTANCE * BeeRules.FORGET_HIVE_DISTANCE) beyondForgetTicks++;
        }
        if (bee.trail != null && bee.age % options.trailEvery() == 0 && bee.trail.size() < options.trailPoints()) {
            bee.trail.add(new Cell(bee.blockX(), bee.blockY(), bee.blockZ()));
        }
    }

    // ---- Goal selection (GoalSelector.tick, registration order) ------------------------------

    private void goals(Agent bee) {
        if (bee.goal != Activity.IDLE && !canContinue(bee)) stop(bee);
        if (enterHiveCanUse(bee)) {
            enterHive(bee);
            return;
        }
        if (canTake(bee, 4) && pollinateCanUse(bee)) take(bee, Activity.POLLINATE);
        if (locateHiveCanUse(bee)) locateHive(bee);
        if (canTake(bee, 5) && goHomeCanUse(bee)) take(bee, Activity.GO_HOME);
        if (canTake(bee, 6) && goToFlowerCanUse(bee)) take(bee, Activity.GO_TO_FLOWER);
        if (canTake(bee, 8) && wanderCanUse(bee)) take(bee, Activity.WANDER);
        switch (bee.goal) {
            case GO_HOME -> goHomeTick(bee);
            case GO_TO_FLOWER -> goToFlowerTick(bee);
            case POLLINATE -> pollinateTick(bee);
            default -> { }
        }
    }

    private static int priority(Activity goal) {
        return switch (goal) {
            case POLLINATE -> 4;
            case GO_HOME -> 5;
            case GO_TO_FLOWER -> 6;
            case WANDER -> 8;
            case IDLE -> Integer.MAX_VALUE;
        };
    }

    private static boolean canTake(Agent bee, int priority) { return priority(bee.goal) > priority; }

    private void take(Agent bee, Activity goal) {
        if (bee.goal != Activity.IDLE) stop(bee);
        bee.goal = goal;
        switch (goal) {
            case POLLINATE -> {
                bee.successful = 0;
                bee.pollinatingTicks = 0;
                bee.pollinating = true;
                bee.ticksWithoutNectar = 0;
                // canUse sent navigation toward the flower; it isn't followed while pollinating.
                bee.path = null;
            }
            case GO_HOME -> {
                bee.travelling = 0;
                bee.stuck = 0;
            }
            case GO_TO_FLOWER -> bee.travelling = 0;
            case WANDER -> wanderStart(bee);
            default -> { }
        }
    }

    private boolean canContinue(Agent bee) {
        return switch (bee.goal) {
            case POLLINATE -> pollinateCanContinue(bee);
            case GO_HOME -> goHomeCanUse(bee);
            case GO_TO_FLOWER -> goToFlowerCanUse(bee);
            case WANDER -> !navigationDone(bee);
            case IDLE -> false;
        };
    }

    private void stop(Agent bee) {
        switch (bee.goal) {
            case POLLINATE -> {
                if (bee.successful > BeeRules.POLLINATION_TICKS) {
                    bee.nectar = true;
                    bee.ticksWithoutNectar = 0;
                    if (bee.savedFlower != null) {
                        int flower = airspace.index(bee.savedFlower.x(), bee.savedFlower.y(), bee.savedFlower.z());
                        if (flower >= 0) pollinations.merge(flower, 1, Integer::sum);
                    }
                    completedPollinations++;
                }
                bee.pollinating = false;
                bee.path = null;
                bee.cooldownFlower = BeeRules.FLOWER_COOLDOWN;
            }
            case GO_HOME -> {
                bee.travelling = 0;
                bee.stuck = 0;
                bee.path = null;
                bee.multiplier = 1;
            }
            case GO_TO_FLOWER -> {
                bee.travelling = 0;
                bee.path = null;
                bee.multiplier = 1;
            }
            default -> { }
        }
        bee.goal = Activity.IDLE;
    }

    private boolean wantsToEnterHive(Agent bee) {
        if (bee.stayOut > 0 || bee.pollinating || bee.stung) return false;
        boolean reason = bee.ticksWithoutNectar > BeeRules.TICKS_BEFORE_TIRED || seed.world().raining() || night || bee.nectar;
        return reason && !(bee.hive >= 0 && hives.get(bee.hive).source.fireNearby());
    }

    private boolean enterHiveCanUse(Agent bee) {
        if (bee.hive < 0 || !wantsToEnterHive(bee)) return false;
        ApiarySeed.Hive source = hives.get(bee.hive).source;
        double dx = source.x() + 0.5 - bee.x, dy = source.y() + 0.5 - bee.y, dz = source.z() + 0.5 - bee.z;
        if (dx * dx + dy * dy + dz * dz >= 4.0) return false;
        if (hives.get(bee.hive).occupants.size() < BeeRules.HIVE_CAPACITY) return true;
        record(EventKind.HIVE_FULL, bee, null, bee.hive);
        bee.hive = -1;
        return false;
    }

    private boolean pollinateCanUse(Agent bee) {
        if (bee.cooldownFlower > 0 || bee.nectar || seed.world().raining()) return false;
        Cell flower = flowers.from(bee.blockX(), bee.blockY(), bee.blockZ());
        if (flower != null) {
            bee.savedFlower = flower;
            return true;
        }
        bee.cooldownFlower = 20 + random.nextInt(41);
        return false;
    }

    private boolean pollinateCanContinue(Agent bee) {
        if (!bee.pollinating || bee.savedFlower == null || seed.world().raining()) return false;
        if (bee.successful > BeeRules.POLLINATION_TICKS) return rng.nextFloat() < 0.2F;
        if (bee.age % 20 == 0 && !airspace.has(bee.savedFlower.x(), bee.savedFlower.y(), bee.savedFlower.z(), BeeRules.FLOWER_TAG)) {
            bee.savedFlower = null;
            return false;
        }
        return true;
    }

    private void pollinateTick(Agent bee) {
        bee.pollinatingTicks++;
        if (bee.pollinatingTicks > BeeRules.MAX_POLLINATING_TICKS) {
            bee.savedFlower = null;
            return;
        }
        if (bee.savedFlower == null) return;
        double dx = bee.savedFlower.x() + 0.5 - bee.x, dy = bee.savedFlower.y() + 0.6 - bee.y, dz = bee.savedFlower.z() + 0.5 - bee.z;
        if (Math.sqrt(dx * dx + dy * dy + dz * dz) <= 1.0) bee.successful++;
    }

    private boolean locateHiveCanUse(Agent bee) {
        return bee.cooldownHive == 0 && bee.hive < 0 && wantsToEnterHive(bee);
    }

    private void locateHive(Agent bee) {
        bee.cooldownHive = BeeRules.HIVE_SEARCH_COOLDOWN;
        List<Hive> candidates = new ArrayList<>();
        long limit = (long) BeeRules.FIND_HIVE_DISTANCE * BeeRules.FIND_HIVE_DISTANCE;
        for (Hive hive : hives) {
            if (hive.occupants.size() < BeeRules.HIVE_CAPACITY && distSqr(hiveCell(hive.index), bee.blockX(), bee.blockY(), bee.blockZ()) <= limit) {
                candidates.add(hive);
            }
        }
        if (candidates.isEmpty()) return;
        candidates.sort((a, b) -> Long.compare(distSqr(hiveCell(a.index), bee.blockX(), bee.blockY(), bee.blockZ()),
                distSqr(hiveCell(b.index), bee.blockX(), bee.blockY(), bee.blockZ())));
        for (Hive hive : candidates) {
            if (!bee.blacklist.contains(hive.index)) {
                bee.hive = hive.index;
                record(EventKind.FOUND_HIVE, bee, null, hive.index);
                return;
            }
        }
        bee.blacklist.clear();
        bee.hive = candidates.get(0).index;
        record(EventKind.FOUND_HIVE, bee, null, bee.hive);
    }

    private boolean goHomeCanUse(Agent bee) {
        return bee.hive >= 0 && wantsToEnterHive(bee) && !reachedHive(bee);
    }

    private boolean reachedHive(Agent bee) {
        Cell hive = hiveCell(bee.hive);
        if (closerThan(bee, hive, 2)) return true;
        FlightPath path = bee.path;
        return path != null && path.targetX() == hive.x() && path.targetY() == hive.y() && path.targetZ() == hive.z()
                && path.reached() && navigationDone(bee);
    }

    private void goHomeTick(Agent bee) {
        if (bee.hive < 0) return;
        bee.travelling++;
        Cell hive = hiveCell(bee.hive);
        if (bee.travelling > BeeRules.TRAVEL_GIVE_UP_TICKS / 2) {
            dropHive(bee, EventKind.HOMING_FAILED, true);
        } else if (navigationDone(bee)) {
            if (!closerThan(bee, hive, BeeRules.DIRECT_HOMING_DISTANCE)) {
                if (tooFar(bee, hive)) dropHive(bee, EventKind.FORGOT_HIVE, false);
                else pathfindRandomlyTowards(bee, hive);
            } else {
                bee.multiplier = 10;
                FlightPath path = createPath(bee, hive, 2);
                moveTo(bee, path, 1.0);
                if (bee.path == null || !bee.path.reached()) {
                    dropHive(bee, EventKind.HOMING_FAILED, true);
                } else if (bee.lastPath != null && bee.path.sameAs(bee.lastPath)) {
                    if (++bee.stuck > BeeRules.STUCK_GIVE_UP_GOAL_TICKS) {
                        dropHive(bee, EventKind.HOMING_STUCK, false);
                        bee.stuck = 0;
                    }
                } else {
                    bee.lastPath = bee.path;
                }
            }
        }
    }

    private void dropHive(Agent bee, EventKind why, boolean blacklist) {
        record(why, bee, null, bee.hive);
        if (blacklist) {
            bee.blacklist.add(bee.hive);
            while (bee.blacklist.size() > 3) bee.blacklist.removeFirst();
        }
        bee.hive = -1;
        bee.cooldownHive = BeeRules.HIVE_SEARCH_COOLDOWN;
    }

    private boolean goToFlowerCanUse(Agent bee) {
        Cell flower = bee.savedFlower;
        return flower != null && bee.ticksWithoutNectar > BeeRules.TICKS_BEFORE_KNOWN_FLOWER
                && airspace.has(flower.x(), flower.y(), flower.z(), BeeRules.FLOWER_TAG) && !closerThan(bee, flower, 2);
    }

    private void goToFlowerTick(Agent bee) {
        if (bee.savedFlower == null) return;
        bee.travelling++;
        if (bee.travelling > BeeRules.TRAVEL_GIVE_UP_TICKS / 2) {
            bee.savedFlower = null;
        } else if (navigationDone(bee)) {
            if (tooFar(bee, bee.savedFlower)) bee.savedFlower = null;
            else pathfindRandomlyTowards(bee, bee.savedFlower);
        }
    }

    private boolean wanderCanUse(Agent bee) {
        return navigationDone(bee) && random.nextInt(10) == 0;
    }

    private void wanderStart(Agent bee) {
        double dirX, dirZ;
        Cell hive = bee.hive >= 0 ? hiveCell(bee.hive) : null;
        if (hive != null && !tooFar(bee, hive) && !closerThan(bee, hive, BeeRules.WANDER_HOME_DISTANCE)) {
            double dx = hive.x() + 0.5 - bee.x, dy = hive.y() + 0.5 - bee.y, dz = hive.z() + 0.5 - bee.z;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            dirX = length < 1.0E-5 ? 0 : dx / length;
            dirZ = length < 1.0E-5 ? 0 : dz / length;
        } else {
            dirX = bee.headingX;
            dirZ = bee.headingZ;
        }
        Mover mover = new Mover(bee);
        Cell target = targets.hover(rng, mover, 8, 7, dirX, dirZ, HALF_PI, 3, 1);
        if (target == null) target = targets.airAndWater(rng, mover, 8, 4, -2, dirX, dirZ, (double) HALF_PI);
        if (target != null) moveTo(bee, createPath(bee, target, 1), 1.0);
    }

    /** Bee.pathfindRandomlyTowards: a hop of up to eight blocks roughly toward a far target. */
    private void pathfindRandomlyTowards(Agent bee, Cell target) {
        double tx = target.x() + 0.5, ty = target.y(), tz = target.z() + 0.5;
        int bx = bee.blockX(), by = bee.blockY(), bz = bee.blockZ();
        int dy = (int) ty - by;
        int yOffset = dy > 2 ? 4 : dy < -2 ? -4 : 0;
        int range = 6, yRange = 8;
        int manhattan = Math.abs(bx - target.x()) + Math.abs(by - target.y()) + Math.abs(bz - target.z());
        if (manhattan < 15) {
            range = manhattan / 2;
            yRange = manhattan / 2;
        }
        Cell hop = targets.airTowards(rng, new Mover(bee), range, yRange, yOffset, tx, ty, tz, (double) TENTH_PI);
        if (hop != null) {
            bee.multiplier = 0.5F;
            moveTo(bee, createPath(bee, hop, 1), 1.0);
        }
    }

    // ---- Navigation ----------------------------------------------------------------------------

    private FlightPath createPath(Agent bee, Cell target, int accuracy) {
        FlightPath current = bee.path;
        if (current != null && !navigationDone(bee) && current.targetX() == target.x() && current.targetY() == target.y()
                && current.targetZ() == target.z()) {
            return current;
        }
        int sx = bee.blockX(), sy = (int) Math.floor(bee.y + 0.5), sz = bee.blockZ();
        if (!airspace.accepted(sx, sy, sz)) {
            // FlyNodeEvaluator.getStart tries cells around a small body; these are checked nearest first.
            search:
            for (int dy : new int[] {0, 1, -1}) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (airspace.accepted(sx + dx, sy + dy, sz + dz)) {
                            sx += dx;
                            sy += dy;
                            sz += dz;
                            break search;
                        }
                    }
                }
            }
        }
        int budget = (int) ((float) BeeRules.MAX_VISITED_NODES * bee.multiplier);
        return search.find(sx, sy, sz, target.x(), target.y(), target.z(), accuracy, budget, BeeRules.FOLLOW_RANGE);
    }

    private void moveTo(Agent bee, FlightPath path, double speed) {
        if (path == null) {
            bee.path = null;
            return;
        }
        if (!path.sameAs(bee.path)) {
            bee.path = path;
            bee.pathIndex = 0;
        }
        bee.speed = speed;
    }

    private static boolean navigationDone(Agent bee) {
        return bee.path == null || bee.pathIndex >= bee.path.size();
    }

    private void navigationTick(Agent bee) {
        if (navigationDone(bee)) return;
        FlightPath path = bee.path;
        double nx = path.x(bee.pathIndex) + 0.5, ny = path.y(bee.pathIndex), nz = path.z(bee.pathIndex) + 0.5;
        // PathNavigation.followThePath: a waypoint counts once the body is within it.
        if (Math.abs(bee.x - nx) < 0.4 && Math.abs(bee.z - nz) < 0.4 && Math.abs(bee.y - ny) < 1.0) {
            bee.pathIndex++;
            if (navigationDone(bee)) return;
            nx = path.x(bee.pathIndex) + 0.5;
            ny = path.y(bee.pathIndex);
            nz = path.z(bee.pathIndex) + 0.5;
        }
        move(bee, nx, ny, nz, Math.min(0.157, BeeRules.CRUISE_SPEED * bee.speed), false);
    }

    private void moveStraight(Agent bee, double x, double y, double z, double speed) {
        move(bee, x, y, z, speed, true);
    }

    private void move(Agent bee, double tx, double ty, double tz, double speed, boolean collide) {
        double dx = tx - bee.x, dy = ty - bee.y, dz = tz - bee.z;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance < 1.0E-6) return;
        double step = Math.min(speed, distance);
        double nx = bee.x + dx / distance * step, ny = bee.y + dy / distance * step, nz = bee.z + dz / distance * step;
        if (collide && (blocks((int) Math.floor(nx), (int) Math.floor(ny), (int) Math.floor(nz))
                || blocks((int) Math.floor(nx), (int) Math.floor(ny + 0.59), (int) Math.floor(nz)))) {
            return;
        }
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal > 1.0E-6) {
            bee.headingX = dx / horizontal;
            bee.headingZ = dz / horizontal;
        }
        bee.x = nx;
        bee.y = ny;
        bee.z = nz;
    }

    /** Whether straight flight that ignores pathfinding stops at this cell. */
    private boolean blocks(int x, int y, int z) {
        int flags = airspace.flags(x, y, z);
        return (flags & Airspace.COLLIDES) != 0 && !airspace.accepted(x, y, z);
    }

    // ---- Helpers -------------------------------------------------------------------------------

    private Cell hiveCell(int index) {
        if (index < 0 || index >= seed.hives().size()) return null;
        ApiarySeed.Hive hive = seed.hives().get(index);
        return new Cell(hive.x(), hive.y(), hive.z());
    }

    private static long distSqr(Cell cell, int x, int y, int z) {
        long dx = cell.x() - x, dy = cell.y() - y, dz = cell.z() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean closerThan(Agent bee, Cell cell, int distance) {
        return distSqr(cell, bee.blockX(), bee.blockY(), bee.blockZ()) < (long) distance * distance;
    }

    private static boolean tooFar(Agent bee, Cell cell) { return !closerThan(bee, cell, BeeRules.FORGET_HIVE_DISTANCE); }

    private void record(EventKind kind, Agent bee, Harm harm, int hive) {
        Cell from = hive >= 0 ? hiveCell(hive) : hiveCell(0);
        int distance = from == null ? -1 : (int) Math.round(Math.sqrt(distSqr(from, bee.blockX(), bee.blockY(), bee.blockZ())));
        eventCounts[kind.ordinal()][bee.goal.ordinal()]++;
        if (harm != null) deaths[harm.ordinal()]++;
        if (events.size() < MAX_EVENTS) {
            events.add(new Event(kind, bee.goal, harm, bee.blockX(), bee.blockY(), bee.blockZ(), run, tick, hive, distance));
        }
    }

    private final class Mover implements RandomTargets.Mover {
        private final Agent bee;

        Mover(Agent bee) { this.bee = bee; }

        @Override public double x() { return bee.x; }
        @Override public double y() { return bee.y; }
        @Override public double z() { return bee.z; }

        @Override
        public boolean stableDestination(Airspace space, int x, int y, int z) {
            // The bee's navigation: anything but air below.
            return space.known(x, y - 1, z) && !space.has(x, y - 1, z, Airspace.AIR);
        }

        @Override
        public double walkTargetValue(Airspace space, int x, int y, int z) {
            return space.has(x, y, z, Airspace.AIR | Airspace.KNOWN) ? 10.0 : 0.0;
        }
    }

    private enum State { INSIDE, OUTSIDE, LEFT, DEAD }

    private static final class Hive {
        final int index;
        final ApiarySeed.Hive source;
        final List<Stay> occupants = new ArrayList<>();
        Cell savedFlower;

        Hive(int index, ApiarySeed.Hive source) {
            this.index = index;
            this.source = source;
            this.savedFlower = source.savedFlower();
        }
    }

    private static final class Stay {
        final Agent bee;
        int ticksInHive;
        final int minTicks;

        Stay(Agent bee, int ticksInHive, int minTicks) {
            this.bee = bee;
            this.ticksInHive = ticksInHive;
            this.minTicks = minTicks;
        }
    }

    private static final class Agent {
        final int id;
        final float health;
        State state = State.OUTSIDE;
        double x, y, z;
        double headingX = 0, headingZ = 1;
        int age, phase;
        int hive = -1;
        Cell savedFlower;
        boolean nectar, stung;
        int ticksWithoutNectar, cooldownFlower, cooldownHive, stayOut, timeSinceSting;
        Activity goal = Activity.IDLE;
        FlightPath path, lastPath;
        int pathIndex;
        double speed = 1;
        float multiplier = 1;
        int travelling, stuck;
        final ArrayDeque<Integer> blacklist = new ArrayDeque<>();
        boolean pollinating;
        int successful, pollinatingTicks;
        float damage;
        int lastHurt = -1, underwater, burning;
        List<Cell> trail;

        Agent(int id, float health) {
            this.id = id;
            this.health = health;
        }

        int blockX() { return (int) Math.floor(x); }
        int blockY() { return (int) Math.floor(y); }
        int blockZ() { return (int) Math.floor(z); }

        /**
         * A released bee is a new entity loaded from the hive's copy: the ignored save fields
         * (rotation, time without nectar, the stay-out countdown) and goal state start afresh, so it
         * faces south. Damage, nectar, the sting and a remembered flower carry over.
         */
        void resetOnRelease() {
            age = 0;
            headingX = 0;
            headingZ = 1;
            ticksWithoutNectar = 0;
            stayOut = 0;
            cooldownHive = 0;
            goal = Activity.IDLE;
            path = null;
            lastPath = null;
            pathIndex = 0;
            multiplier = 1;
            travelling = 0;
            stuck = 0;
            blacklist.clear();
            pollinating = false;
            successful = 0;
            pollinatingTicks = 0;
            underwater = 0;
            burning = 0;
            lastHurt = -1;
        }
    }
}
