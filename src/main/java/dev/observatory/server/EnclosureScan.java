package dev.observatory.server;

import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureCell;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded, read-only flood of neighboring components on a fence's horizontal plane. */
final class EnclosureScan {
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int ENTITY_SAMPLE_LIMIT = 1024;

    private enum Tile { PASSABLE, WALL, EDGE, UNKNOWN }

    private final BlockPos anchor;
    @Nullable private final BlockPos preferredSeed;
    private final int radius;
    private final Map<BlockPos, Tile> tiles = new HashMap<>();
    private final Set<BlockPos> explored = new HashSet<>();
    private final ArrayDeque<BlockPos> seeds = new ArrayDeque<>();
    private final List<Component> closed = new ArrayList<>(2);
    @Nullable private Component current;
    private boolean unavailable;
    private boolean complete;
    private EnclosureView view;

    EnclosureScan(ServerLevel level, BlockPos anchor, int radius, @Nullable Direction face) {
        var terrain = new WorldAreaScan.LoadedTerrain(level, null, 0);
        BlockPos base = anchor.immutable();
        if (!level.isOutsideBuildHeight(base) && level.getWorldBorder().isWithinBounds(base)) {
            var selected = terrain.getBlockState(base);
            if (!terrain.hasMissingData() && anchorBlock(selected)) {
                for (int i = 0; i < 3 && anchorBlock(terrain.getBlockState(base.below())); i++) base = base.below();
            }
        }
        this.anchor = base;
        this.radius = Math.clamp(radius, 1, InspectionLimits.MAX_ENCLOSURE_RADIUS);
        this.preferredSeed = face == null || face.getAxis().isVertical() ? null : this.anchor.relative(face);

        if (level.isOutsideBuildHeight(base) || !level.getWorldBorder().isWithinBounds(base)) {
            finish(EnclosureStatus.UNKNOWN, "This boundary position is unavailable.");
            return;
        }
        terrain.beginSample();
        BlockState state = terrain.getBlockState(base);
        if (terrain.hasMissingData() || !anchorBlock(state)) {
            finish(EnclosureStatus.UNKNOWN, "Choose a loaded fence, wall, or closed fence gate.");
            return;
        }
        view = result(EnclosureStatus.SCANNING, List.of(), List.of(), 0, "Finding the enclosure.");
        for (Direction direction : HORIZONTAL) seeds.addLast(this.anchor.relative(direction));
    }

    static boolean anchorBlock(BlockState state) {
        if (state.getBlock() instanceof FenceGateBlock) return !state.getValue(FenceGateBlock.OPEN);
        return state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS);
    }

    boolean complete() { return complete; }
    EnclosureView snapshot() { return view; }

    void advance(ServerLevel level, long deadline, int maxSteps) {
        var terrain = new WorldAreaScan.LoadedTerrain(level, null, 0);
        for (int remaining = maxSteps; remaining > 0 && !complete && System.nanoTime() < deadline; remaining--) {
            if (current == null) {
                if (seeds.isEmpty()) {
                    chooseEnclosure(level);
                    continue;
                }
                startComponent(terrain, seeds.removeFirst());
            } else if (current.frontier.isEmpty()) {
                unavailable |= current.unknown;
                if (!current.edge && !current.unknown) closed.add(current);
                current = null;
            } else {
                BlockPos cell = current.frontier.removeFirst();
                for (Direction direction : HORIZONTAL) {
                    BlockPos adjacent = cell.relative(direction);
                    switch (tile(terrain, adjacent)) {
                        case PASSABLE -> addCell(current, adjacent);
                        case EDGE -> current.edge = true;
                        case UNKNOWN -> current.unknown = true;
                        case WALL -> { }
                    }
                }
                // A region reaching the scan edge can't be the pen; stop flooding the outside.
                if (current.edge) current.frontier.clear();
            }
        }
    }

    private void startComponent(WorldAreaScan.LoadedTerrain terrain, BlockPos seed) {
        Tile state = tile(terrain, seed);
        if (state == Tile.UNKNOWN) unavailable = true;
        if (state != Tile.PASSABLE || explored.contains(seed)) return;
        current = new Component();
        addCell(current, seed);
    }

    private void addCell(Component component, BlockPos pos) {
        if (!explored.add(pos)) return;
        component.cells.add(pos);
        component.frontier.addLast(pos);
    }

    private Tile tile(WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (Math.abs(pos.getX() - anchor.getX()) > radius || Math.abs(pos.getZ() - anchor.getZ()) > radius) {
            return Tile.EDGE;
        }
        return tiles.computeIfAbsent(pos, key -> classify(terrain, key));
    }

    private static Tile classify(WorldAreaScan.LoadedTerrain terrain, BlockPos pos) {
        if (!terrain.getWorldBorder().isWithinBounds(pos)) return Tile.UNKNOWN;
        terrain.beginSample();
        try {
            BlockState state = terrain.getBlockState(pos);
            if (terrain.hasMissingData()) return Tile.UNKNOWN;
            if (state.getBlock() instanceof FenceGateBlock) {
                return state.getValue(FenceGateBlock.OPEN) ? Tile.PASSABLE : Tile.WALL;
            }
            if (anchorBlock(state)) return Tile.WALL;
            // Full collision blocks can form a boundary. Partial blocks don't seal a column.
            boolean solid = Block.isShapeFullBlock(state.getCollisionShape(terrain, pos));
            if (terrain.hasMissingData()) return Tile.UNKNOWN;
            return solid ? Tile.WALL : Tile.PASSABLE;
        } catch (RuntimeException exception) {
            // Some modded shapes require a live Level. Preserve this edge as unknown.
            return Tile.UNKNOWN;
        }
    }

    private void chooseEnclosure(ServerLevel level) {
        if (closed.isEmpty()) {
            if (unavailable) {
                finish(EnclosureStatus.UNKNOWN, "Some boundary terrain is unavailable. A closed area could not be verified.");
            } else {
                finish(EnclosureStatus.OPEN, "No closed area in range. Check for an open gate or gap.");
            }
            return;
        }
        if (closed.size() == 1) {
            sampleAnimals(level, closed.getFirst().cells);
            return;
        }
        for (Component side : closed) {
            if (side.cells.contains(preferredSeed)) {
                sampleAnimals(level, side.cells);
                return;
            }
        }
        finish(EnclosureStatus.AMBIGUOUS, "This boundary touches multiple pens. Click a face towards one pen or choose an outer fence.");
    }

    private void sampleAnimals(ServerLevel level, Set<BlockPos> interior) {
        int minX = anchor.getX(), minZ = anchor.getZ(), maxX = minX, maxZ = minZ;
        List<EnclosureCell> cells = new ArrayList<>(interior.size());
        for (BlockPos pos : interior) {
            minX = Math.min(minX, pos.getX());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxZ = Math.max(maxZ, pos.getZ());
            cells.add(new EnclosureCell(pos.getX(), pos.getY(), pos.getZ()));
        }
        AABB box = new AABB(minX, anchor.getY(), minZ, maxX + 1.0, anchor.getY() + 1.0, maxZ + 1.0);
        EntityTypeTest<Entity, Animal> type = EntityTypeTest.forClass(Animal.class);
        var sample = new ArrayList<Animal>();
        level.getEntities(type, box, Animal::isAlive, sample, ENTITY_SAMPLE_LIMIT);
        boolean sampleCapped = sample.size() == ENTITY_SAMPLE_LIMIT;
        sample.removeIf(animal -> !interior.contains(animal.blockPosition()));
        int total = sample.size();
        if (total > InspectionLimits.MAX_ENCLOSURE_ANIMALS) {
            // Retain available breeding candidates when a mixed pen exceeds the list size.
            sample.sort(Comparator.comparing(animal -> animal.getClass() != Horse.class));
        }
        int limit = Math.min(total, InspectionLimits.MAX_ENCLOSURE_ANIMALS);
        List<EnclosureAnimal> animals = new ArrayList<>(limit);
        for (Animal animal : sample.subList(0, limit)) {
            var pos = animal.position();
            animals.add(new EnclosureAnimal(animal.getUUID(), animal.getId(), InspectionLimits.text(animal.getName().getString()),
                    InspectionLimits.text(BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).toString()),
                    new Point(pos.x, pos.y, pos.z), animal.getAge(), HorseInspector.sample(animal)));
        }
        animals.sort(Comparator.comparing(EnclosureAnimal::type).thenComparing(EnclosureAnimal::name)
                .thenComparing(EnclosureAnimal::id));
        boolean capped = total > limit || sampleCapped;
        String note = capped ? "The animal list at this level is incomplete." : "Animals on the sampled level.";
        view = result(EnclosureStatus.CLOSED, cells, animals,
                Math.min(total, InspectionLimits.MAX_ENCLOSURE_ANIMALS + 1), note);
        complete = true;
    }

    private void finish(EnclosureStatus status, String note) {
        view = result(status, List.of(), List.of(), 0, note);
        complete = true;
    }

    private EnclosureView result(EnclosureStatus status, List<EnclosureCell> cells, List<EnclosureAnimal> animals,
            int total, String note) {
        return new EnclosureView(status, new Point(anchor.getX(), anchor.getY(), anchor.getZ()), cells, animals, total, note);
    }

    private static final class Component {
        private final Set<BlockPos> cells = new LinkedHashSet<>();
        private final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
        private boolean edge;
        private boolean unknown;
    }
}
