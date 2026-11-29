package dev.observatory.server;

import dev.observatory.model.InspectionData.BlockBounds;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionLimits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Collects generated structure bounds from resident chunk metadata. */
final class StructureAreaScan implements WorldScan {
    private static final int MAX_RECORDS_PER_CHUNK = 256;
    private static final int MAX_STARTS_PER_SCAN = 1024;
    private static final int MAX_PIECES_PER_START = 128;
    private static final int MAX_PIECES_FOR_BOUNDS = 4096;

    private record StartKey(Structure structure, long chunk) {}

    private final BlockPos origin;
    private final Registry<Structure> structures;
    private final int radius;
    private final boolean includePieces;
    private final int firstChunkX;
    private final int firstChunkZ;
    private final int columns;
    private final int chunkCount;
    private final Set<StartKey> seen = new HashSet<>();
    private final ArrayDeque<StartKey> pending = new ArrayDeque<>();
    private final List<StructureBox> outlines = new ArrayList<>();
    private final List<StructureBox> allaySources = new ArrayList<>();
    private final List<StructureBox> pieces = new ArrayList<>();
    private int nextChunk;
    private int missingChunks;
    private int unavailableStarts;
    private boolean truncated;

    StructureAreaScan(ServerLevel level, BlockPos origin, int radius) {
        this(level, origin, radius, true);
    }

    StructureAreaScan(ServerLevel level, BlockPos origin, int radius, boolean includePieces) {
        this.origin = origin.immutable();
        structures = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        this.radius = Math.clamp(radius, 0, InspectionLimits.MAX_RADIUS);
        this.includePieces = includePieces;
        firstChunkX = (origin.getX() - this.radius) >> 4;
        firstChunkZ = (origin.getZ() - this.radius) >> 4;
        columns = ((origin.getX() + this.radius) >> 4) - firstChunkX + 1;
        int rows = ((origin.getZ() + this.radius) >> 4) - firstChunkZ + 1;
        chunkCount = columns * rows;
    }

    @Override
    public boolean complete() { return nextChunk == chunkCount && pending.isEmpty(); }

    @Override
    public void advance(ServerLevel level, long deadline, int maxSteps) {
        for (int step = 0; step < maxSteps && !complete() && System.nanoTime() < deadline; step++) {
            if (!pending.isEmpty()) {
                readStart(level, pending.removeFirst());
                continue;
            }
            int chunkX = firstChunkX + nextChunk % columns;
            int chunkZ = firstChunkZ + nextChunk / columns;
            nextChunk++;
            var chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
            if (chunk == null) missingChunks++;
            else readReferences(chunk);
        }
    }

    private void readReferences(LevelChunk chunk) {
        int records = 0;
        for (var entry : chunk.getAllStarts().entrySet()) {
            if (records++ >= MAX_RECORDS_PER_CHUNK) {
                truncated = true;
                return;
            }
            if (entry.getValue().isValid()) queue(entry.getKey(), chunk.getPos().toLong());
        }
        // StructureManager.startsForStructure can retrieve or load the start chunks.
        // Keep only keys here, then resolve them independently through getChunkNow.
        for (var entry : chunk.getAllReferences().entrySet()) {
            var references = entry.getValue().iterator();
            while (references.hasNext()) {
                if (records++ >= MAX_RECORDS_PER_CHUNK) {
                    truncated = true;
                    return;
                }
                queue(entry.getKey(), references.nextLong());
            }
        }
    }

    private void queue(Structure structure, long chunk) {
        var key = new StartKey(structure, chunk);
        if (seen.size() >= MAX_STARTS_PER_SCAN) {
            if (!seen.contains(key)) truncated = true;
            return;
        }
        if (seen.add(key)) pending.addLast(key);
    }

    private void readStart(ServerLevel level, StartKey key) {
        ChunkPos pos = new ChunkPos(key.chunk());
        var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        var start = chunk == null ? null : chunk.getStartForStructure(key.structure());
        if (start == null || !start.isValid()) {
            unavailableStarts++;
            return;
        }
        var id = structures.getKey(key.structure());
        if (id == null) {
            unavailableStarts++;
            return;
        }
        if (start.getPieces().size() > MAX_PIECES_FOR_BOUNDS) {
            truncated = true;
            return;
        }
        BoundingBox bounds;
        try {
            bounds = start.getBoundingBox();
        } catch (RuntimeException unavailable) {
            // A mod can supply a custom adjustment. Leave this start unknown if the query fails.
            unavailableStarts++;
            return;
        }
        if (!intersectsSample(bounds)) return;
        if (outlines.size() >= InspectionLimits.MAX_STRUCTURE_BOXES) {
            truncated = true;
            return;
        }
        String kind = InspectionLimits.text(id.toString());
        outlines.add(box(kind, bounds, false, false));
        if (!includePieces) return;
        boolean findAllaySources = AllayInspector.supportsSourcePieces(id);
        int visited = 0;
        for (var piece : start.getPieces()) {
            boolean allaySource = findAllaySources && AllayInspector.isSourcePiece(id, piece);
            visited++;
            if (!allaySource && (visited > MAX_PIECES_PER_START || pieces.size() >= InspectionLimits.MAX_STRUCTURE_BOXES)) {
                truncated = true;
                if (!findAllaySources) break;
                continue;
            }
            BoundingBox pieceBounds = piece.getBoundingBox();
            if (!intersectsSample(pieceBounds)) continue;
            if (allaySource) {
                if (allaySources.size() < InspectionLimits.MAX_STRUCTURE_BOXES) {
                    allaySources.add(box(kind, pieceBounds, true, true));
                } else {
                    truncated = true;
                }
            } else if (!sameBounds(bounds, pieceBounds)) {
                pieces.add(box(kind, pieceBounds, true, false));
            }
        }
    }

    private boolean intersectsSample(BoundingBox bounds) {
        return bounds.intersects(origin.getX() - radius, origin.getZ() - radius,
                origin.getX() + radius, origin.getZ() + radius);
    }

    private static StructureBox box(String kind, BoundingBox bounds, boolean piece, boolean allaySource) {
        return new StructureBox(kind, new BlockBounds(bounds.minX(), bounds.minY(), bounds.minZ(),
                bounds.maxX(), bounds.maxY(), bounds.maxZ()), piece, allaySource);
    }

    private static boolean sameBounds(BoundingBox left, BoundingBox right) {
        return left.minX() == right.minX() && left.minY() == right.minY() && left.minZ() == right.minZ()
                && left.maxX() == right.maxX() && left.maxY() == right.maxY() && left.maxZ() == right.maxZ();
    }

    @Override
    public WorldOverlay snapshot() {
        int slots = InspectionLimits.MAX_STRUCTURE_BOXES - outlines.size();
        int sourceCount = Math.min(slots, allaySources.size());
        int pieceCount = Math.min(slots - sourceCount, pieces.size());
        List<StructureBox> boxes = new ArrayList<>(outlines);
        boxes.addAll(allaySources.subList(0, sourceCount));
        boxes.addAll(pieces.subList(0, pieceCount));
        String note = "Stored worldgen bounds, including terrain padding where present. "
                + "Chunks checked: " + nextChunk + "/" + chunkCount + ".";
        if (missingChunks > 0) note += " Unloaded chunks: " + missingChunks + ".";
        if (unavailableStarts > 0) note += " Unavailable starts: " + unavailableStarts + ".";
        if (truncated || pieceCount < pieces.size() || sourceCount < allaySources.size()) {
            note += " Some bounds were omitted by scan limits.";
        }
        return new WorldOverlay(WorldLayer.STRUCTURES, new Point(origin.getX(), origin.getY(), origin.getZ()),
                radius, List.of(), complete(), InspectionLimits.text(note)).withStructures(boxes);
    }
}
