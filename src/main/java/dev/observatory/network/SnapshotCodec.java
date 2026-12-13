package dev.observatory.network;

import dev.observatory.model.InspectionData.*;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.SpawnerData;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;

/** Bounded binary transport; no NBT blob, reflection, or debug-string parsing. */
public final class SnapshotCodec {
    // Each overlay is absent, sent in full, or a reference to the copy the receiver holds.
    private static final int ABSENT = 0;
    private static final int FULL = 1;
    private static final int UNCHANGED = 2;

    private SnapshotCodec() {}

    /** A decoded snapshot. Overlays named in {@code reuse} are null until a receiver restores them. */
    public record Decoded(Snapshot snapshot, OverlayReuse reuse) {}

    public static void write(FriendlyByteBuf b, Snapshot s) { write(b, s, OverlayReuse.NONE); }

    public static void write(FriendlyByteBuf b, Snapshot s, OverlayReuse reuse) {
        b.writeLong(s.gameTick()); b.writeLong(s.dayTime());
        text(b, s.dimension()); text(b, s.status()); text(b, s.message());
        list(b, s.mobs(), InspectionLimits.MAX_MOBS, SnapshotCodec::mob);
        list(b, s.pois(), InspectionLimits.MAX_POIS, (buf, p) -> {
            text(buf, p.kind()); pos(buf, p.x(), p.y(), p.z()); buf.writeVarInt(p.freeTickets());
        });
        list(b, s.spawners().rows(), InspectionLimits.MAX_SPAWNER_ROWS, SnapshotCodec::writeSpawnerRow);
        b.writeBoolean(s.spawners().truncated());
        overlay(b, s.scan(), reuse.scan(), reuse.scanFingerprint(), SnapshotCodec::writeScan);
        overlay(b, s.world(), reuse.world(), reuse.worldFingerprint(), SnapshotCodec::writeWorld);
        overlay(b, s.enclosure(), reuse.enclosure(), reuse.enclosureFingerprint(), SnapshotCodec::writeEnclosure);
        overlay(b, s.apiary(), reuse.apiary(), reuse.apiaryFingerprint(), ApiaryCodec::write);
        overlay(b, s.village(), reuse.village(), reuse.villageFingerprint(), VillageCodec::write);
        overlay(b, s.wander(), reuse.wander(), reuse.wanderFingerprint(), WanderCodec::write);
        overlay(b, s.teleport(), reuse.teleport(), reuse.teleportFingerprint(), TeleportCodec::write);
    }

    /** Reads a self-contained snapshot; one that references held overlays is rejected. */
    public static Snapshot read(FriendlyByteBuf b) {
        var decoded = readWire(b);
        if (decoded.reuse().any()) throw new DecoderException("Snapshot refers to overlays the reader doesn't hold");
        return decoded.snapshot();
    }

    public static Decoded readWire(FriendlyByteBuf b) {
        long tick = b.readLong(), day = b.readLong();
        String dimension = text(b), status = text(b), message = text(b);
        var mobs = list(b, InspectionLimits.MAX_MOBS, SnapshotCodec::mob);
        var pois = list(b, InspectionLimits.MAX_POIS, buf -> new PoiView(text(buf), buf.readInt(), buf.readInt(), buf.readInt(), buf.readVarInt()));
        var spawnerRows = list(b, InspectionLimits.MAX_SPAWNER_ROWS, SnapshotCodec::readSpawnerRow);
        var spawners = new SpawnerList(spawnerRows, b.readBoolean());
        int scanTag = tag(b);
        int scanPrint = scanTag == UNCHANGED ? b.readInt() : 0;
        AreaScan scan = scanTag == FULL ? readScan(b) : null;
        int worldTag = tag(b);
        int worldPrint = worldTag == UNCHANGED ? b.readInt() : 0;
        WorldOverlay world = worldTag == FULL ? readWorld(b) : null;
        int enclosureTag = tag(b);
        int enclosurePrint = enclosureTag == UNCHANGED ? b.readInt() : 0;
        EnclosureView enclosure = enclosureTag == FULL ? readEnclosure(b) : null;
        int apiaryTag = tag(b);
        int apiaryPrint = apiaryTag == UNCHANGED ? b.readInt() : 0;
        var apiary = apiaryTag == FULL ? ApiaryCodec.read(b) : null;
        int villageTag = tag(b);
        int villagePrint = villageTag == UNCHANGED ? b.readInt() : 0;
        var village = villageTag == FULL ? VillageCodec.read(b) : null;
        int wanderTag = tag(b);
        int wanderPrint = wanderTag == UNCHANGED ? b.readInt() : 0;
        var wander = wanderTag == FULL ? WanderCodec.read(b) : null;
        int teleportTag = tag(b);
        int teleportPrint = teleportTag == UNCHANGED ? b.readInt() : 0;
        var teleport = teleportTag == FULL ? TeleportCodec.read(b) : null;
        var reuse = new OverlayReuse(scanTag == UNCHANGED, scanPrint, worldTag == UNCHANGED, worldPrint,
                enclosureTag == UNCHANGED, enclosurePrint, apiaryTag == UNCHANGED, apiaryPrint,
                villageTag == UNCHANGED, villagePrint, wanderTag == UNCHANGED, wanderPrint,
                teleportTag == UNCHANGED, teleportPrint);
        return new Decoded(new Snapshot(tick, day, dimension, status, message, mobs, pois, scan, world, enclosure, apiary,
                village, wander, spawners, teleport),
                reuse.any() ? reuse : OverlayReuse.NONE);
    }

    private static <T> void overlay(FriendlyByteBuf b, T value, boolean unchanged, int fingerprint,
            BiConsumer<FriendlyByteBuf, T> writer) {
        if (value == null) {
            b.writeByte(ABSENT);
        } else if (unchanged) {
            b.writeByte(UNCHANGED);
            b.writeInt(fingerprint);
        } else {
            b.writeByte(FULL);
            writer.accept(b, value);
        }
    }

    private static int tag(FriendlyByteBuf b) {
        int tag = b.readUnsignedByte();
        if (tag > UNCHANGED) throw new DecoderException("Invalid overlay tag");
        return tag;
    }

    private static void writeScan(FriendlyByteBuf b, AreaScan scan) {
        b.writeUUID(scan.mob()); point(b, scan.origin()); b.writeVarInt(scan.radius());
        b.writeBoolean(scan.truncated()); text(b, scan.note());
        CompactCodec.writeCells(b, scan.origin(), scan.tiles(), InspectionLimits.MAX_TILES,
                Tile::x, Tile::y, Tile::z, Tile::status);
        b.writeBoolean("open_gates".equals(scan.mode()));
        b.writeBoolean(scan.complete());
        b.writeBoolean(scan.comparisonAvailable());
        b.writeVarInt(scan.connected());
        b.writeVarInt(scan.additional());
        b.writeVarInt(scan.gates());
    }

    private static AreaScan readScan(FriendlyByteBuf b) {
        UUID id = b.readUUID(); Point origin = point(b); int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_SCAN_RADIUS) throw new DecoderException("Invalid scan radius");
        boolean truncated = b.readBoolean(); String note = text(b);
        var tiles = CompactCodec.readCells(b, origin, InspectionLimits.MAX_TILES, true, (x, y, z, value) -> {
            if (value > 3) throw new DecoderException("Invalid tile status");
            return new Tile(x, y, z, value);
        });
        String mode = b.readBoolean() ? "open_gates" : "current";
        boolean complete = b.readBoolean();
        boolean comparisonAvailable = b.readBoolean();
        int connected = tileCount(b), additional = tileCount(b), gates = tileCount(b);
        return new AreaScan(id, origin, radius, tiles, truncated, note,
                mode, complete, comparisonAvailable, connected, additional, gates);
    }
    private static void writeEnclosure(FriendlyByteBuf b, EnclosureView view) {
        writeEnclosureStatus(b, view.status());
        b.writeVarInt(view.requestId());
        b.writeLong(view.sampledAt());
        point(b, view.anchor());
        text(b, view.note());
        CompactCodec.writeCells(b, view.anchor(), view.cells(), InspectionLimits.MAX_ENCLOSURE_CELLS,
                EnclosureCell::x, EnclosureCell::y, EnclosureCell::z, null);
        list(b, view.animals(), InspectionLimits.MAX_ENCLOSURE_ANIMALS, (buf, animal) -> {
            buf.writeUUID(animal.id());
            buf.writeVarInt(animal.entityId());
            text(buf, animal.name());
            text(buf, animal.type());
            point(buf, animal.position());
            buf.writeVarInt(animal.age());
            writeOptionalHorse(buf, animal.horse());
            buf.writeVarInt(Math.max(0, animal.loveTicks()));
            text(buf, animal.activity());
            buf.writeBoolean(animal.wantsOut());
        });
        b.writeVarInt(view.totalAnimals());
        CompactCodec.writeCells(b, view.anchor(), view.edges(), InspectionLimits.MAX_ENCLOSURE_EDGES,
                EnclosureEdge::x, EnclosureEdge::y, EnclosureEdge::z, edge -> edge.kind().ordinal() << 2 | edge.side());
        list(b, view.checks(), InspectionLimits.MAX_ENCLOSURE_CHECKS, (buf, check) -> {
            text(buf, check.type());
            buf.writeBoolean(check.baby());
            buf.writeVarInt(check.inside());
            writeEnclosureStatus(buf, check.status());
            text(buf, check.note());
            CompactCodec.writeCells(buf, view.anchor(), check.route(), InspectionLimits.MAX_ROUTE_POINTS,
                    BlockPoint::x, BlockPoint::y, BlockPoint::z, null);
            CompactCodec.writeCells(buf, view.anchor(), check.spots(), InspectionLimits.MAX_WEAK_SPOTS,
                    WeakSpot::x, WeakSpot::y, WeakSpot::z, spot -> spot.kind().ordinal());
        });
    }
    private static void writeEnclosureStatus(FriendlyByteBuf b, EnclosureStatus status) {
        b.writeByte(switch (status) {
            case SCANNING -> 0;
            case CLOSED -> 1;
            case OPEN -> 2;
            case UNKNOWN -> 3;
            case AMBIGUOUS -> 4;
            case CLOSED_TO_WANDERING -> 5;
        });
    }
    private static EnclosureStatus readEnclosureStatus(FriendlyByteBuf b) {
        return switch (b.readUnsignedByte()) {
            case 0 -> EnclosureStatus.SCANNING;
            case 1 -> EnclosureStatus.CLOSED;
            case 2 -> EnclosureStatus.OPEN;
            case 3 -> EnclosureStatus.UNKNOWN;
            case 4 -> EnclosureStatus.AMBIGUOUS;
            case 5 -> EnclosureStatus.CLOSED_TO_WANDERING;
            default -> throw new DecoderException("Invalid enclosure status");
        };
    }
    private static EnclosureView readEnclosure(FriendlyByteBuf b) {
        EnclosureStatus status = readEnclosureStatus(b);
        int id = readRequestId(b);
        long sampledAt = b.readLong();
        Point anchor = point(b);
        String note = text(b);
        var cells = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_ENCLOSURE_CELLS, false,
                (x, y, z, value) -> new EnclosureCell(x, y, z));
        int animalLimit = status.enclosed() ? InspectionLimits.MAX_ENCLOSURE_ANIMALS : 0;
        var animals = list(b, animalLimit, buf -> {
            UUID animalId = buf.readUUID();
            int entityId = buf.readVarInt();
            String name = text(buf), type = text(buf);
            Point position = point(buf);
            int age = buf.readVarInt();
            HorseView horse = buf.readBoolean() ? readHorse(buf) : null;
            int love = buf.readVarInt();
            if (love < 0) throw new DecoderException("Invalid love time");
            return new EnclosureAnimal(animalId, entityId, name, type, position, age, horse, love, text(buf), buf.readBoolean());
        });
        int total = b.readVarInt();
        if (total < animals.size() || total > animalLimit + (animalLimit > 0 ? 1 : 0)) {
            throw new DecoderException("Invalid enclosure animal count");
        }
        var edges = CompactCodec.readCells(b, anchor, InspectionLimits.MAX_ENCLOSURE_EDGES, true, (x, y, z, value) -> {
            int kind = value >> 2;
            if (kind >= BarrierKind.values().length) throw new DecoderException("Invalid enclosure edge");
            return new EnclosureEdge(x, y, z, value & 3, BarrierKind.values()[kind]);
        });
        var checks = list(b, InspectionLimits.MAX_ENCLOSURE_CHECKS, buf -> {
            String type = text(buf);
            boolean baby = buf.readBoolean();
            int inside = buf.readVarInt();
            if (inside < 0) throw new DecoderException("Invalid enclosure check count");
            EnclosureStatus checked = readEnclosureStatus(buf);
            String checkNote = text(buf);
            var route = CompactCodec.readCells(buf, anchor, InspectionLimits.MAX_ROUTE_POINTS, false,
                    (x, y, z, value) -> new BlockPoint(x, y, z));
            var spots = CompactCodec.readCells(buf, anchor, InspectionLimits.MAX_WEAK_SPOTS, true, (x, y, z, value) -> {
                if (value >= RouteStep.values().length) throw new DecoderException("Invalid route step");
                return new WeakSpot(x, y, z, RouteStep.values()[value]);
            });
            return new EnclosureCheck(type, baby, inside, checked, checkNote, route, spots);
        });
        return new EnclosureView(status, anchor, cells, animals, total, note, id, sampledAt, edges, checks);
    }
    private static void writeWorld(FriendlyByteBuf b, WorldOverlay world) {
        writeLayer(b, world.layer());
        b.writeVarInt(world.requestId());
        b.writeLong(world.sampledAt());
        point(b, world.origin());
        b.writeVarInt(world.radius());
        b.writeBoolean(world.complete());
        text(b, world.note());
        // Spawner tiles are rebuilt from the check's cells on read, so they are not sent twice.
        if (world.layer() == WorldLayer.SPAWNER && !world.tiles().equals(
                SpawnerData.legacyTiles(world.spawner() == null ? null : world.spawner().check()))) {
            throw new EncoderException("Spawner tiles must come from the spawner check");
        }
        CompactCodec.writeRaster(b, world.layer() == WorldLayer.SPAWNER ? List.of() : world.tiles(),
                InspectionLimits.MAX_WORLD_TILES, WorldTile::x, WorldTile::y, WorldTile::z, WorldTile::value);
        if (world.layer() == WorldLayer.GOLEM_SPAWN || world.layer() == WorldLayer.SPAWNER) {
            b.writeBoolean(world.attemptBounds() != null);
            if (world.attemptBounds() != null) writeBounds(b, world.attemptBounds());
        }
        if (world.layer() == WorldLayer.STRUCTURES) {
            list(b, world.structures(), InspectionLimits.MAX_STRUCTURE_BOXES, (buf, box) -> {
                text(buf, box.kind());
                writeBounds(buf, box.bounds());
                buf.writeBoolean(box.piece());
                buf.writeBoolean(box.allaySource());
            });
        }
        if (world.layer() == WorldLayer.SPAWNER) {
            b.writeBoolean(world.spawner() != null);
            if (world.spawner() != null) writeSpawner(b, world.spawner());
        }
    }
    private static WorldOverlay readWorld(FriendlyByteBuf b) {
        WorldLayer layer = readLayer(b);
        int maximum = switch (layer) {
            case HOSTILE_SPAWN, GOLEM_SPAWN -> 4;
            case BLOCK_LIGHT, SKY_LIGHT -> 16;
            case CHUNKS -> 3;
            case SLIME_CHUNKS -> 2;
            case GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN -> 6;
            case SPAWNER -> 6;
            case STRUCTURES -> 0;
            case NONE -> throw new DecoderException("Missing world overlay layer");
        };
        int requestId = readRequestId(b);
        long sampledAt = b.readLong();
        Point origin = point(b);
        int radius = b.readVarInt();
        int radiusLimit = layer == WorldLayer.STRUCTURES ? InspectionLimits.MAX_RADIUS : InspectionLimits.MAX_WORLD_RADIUS;
        if (radius < 0 || radius > radiusLimit) {
            throw new DecoderException("Invalid world overlay radius");
        }
        boolean complete = b.readBoolean();
        String note = text(b);
        int tileLimit = layer == WorldLayer.STRUCTURES ? 0 : InspectionLimits.MAX_WORLD_TILES;
        var tiles = CompactCodec.readRaster(b, tileLimit,
                (x, y, z, value) -> value <= maximum && !(layer.chunkTiles() && ((x | z) & 15) != 0),
                WorldTile::new);
        var bounds = (layer == WorldLayer.GOLEM_SPAWN || layer == WorldLayer.SPAWNER) && b.readBoolean()
                ? readBounds(b) : null;
        List<StructureBox> structures = layer == WorldLayer.STRUCTURES
                ? list(b, InspectionLimits.MAX_STRUCTURE_BOXES,
                        buf -> new StructureBox(text(buf), readBounds(buf), buf.readBoolean(), buf.readBoolean()))
                : List.of();
        SpawnerView spawner = layer == WorldLayer.SPAWNER && b.readBoolean() ? readSpawner(b) : null;
        if (layer == WorldLayer.SPAWNER) {
            if (!tiles.isEmpty()) throw new DecoderException("Spawner tiles travel in the spawner check");
            tiles = SpawnerData.legacyTiles(spawner == null ? null : spawner.check());
        }
        return new WorldOverlay(layer, origin, radius, tiles, complete, note, requestId, sampledAt, bounds, structures, spawner);
    }
    private static void writeSpawner(FriendlyByteBuf b, SpawnerView spawner) {
        point(b, spawner.center());
        text(b, spawner.entityId());
        b.writeVarInt(spawner.delay());
        b.writeVarInt(spawner.minDelay());
        b.writeVarInt(spawner.maxDelay());
        b.writeVarInt(spawner.spawnCount());
        b.writeVarInt(spawner.spawnRange());
        b.writeVarInt(spawner.activationRange());
        b.writeVarInt(spawner.nearbyCount());
        b.writeVarInt(spawner.nearbyLimit());
        b.writeBoolean(spawner.active());
        b.writeBoolean(spawner.customPosition());
        b.writeBoolean(spawner.customRules());
        b.writeBoolean(spawner.check() != null);
        if (spawner.check() != null) SpawnerCodec.write(b, spawner.check());
    }
    private static SpawnerView readSpawner(FriendlyByteBuf b) {
        Point center = point(b);
        String type = text(b);
        int delay = b.readVarInt(), minimum = b.readVarInt(), maximum = b.readVarInt(), count = b.readVarInt();
        int range = b.readVarInt(), activation = b.readVarInt(), nearby = b.readVarInt(), limit = b.readVarInt();
        if (delay < -1 || minimum < 0 || maximum < 0 || count < 0 || range < 0 || activation < 0
                || nearby < -1 || limit < 0) throw new DecoderException("Invalid spawner settings");
        boolean active = b.readBoolean(), customPosition = b.readBoolean(), customRules = b.readBoolean();
        var check = b.readBoolean() ? SpawnerCodec.read(b) : null;
        return new SpawnerView(center, type, delay, minimum, maximum, count, range, activation, nearby, limit,
                active, customPosition, customRules, check);
    }
    private static void writeSpawnerRow(FriendlyByteBuf b, SpawnerRow row) {
        pos(b, row.block().x(), row.block().y(), row.block().z());
        text(b, row.entityId());
        b.writeVarInt(row.delay());
        b.writeVarInt(row.activationRange());
        b.writeBoolean(row.active());
    }
    private static SpawnerRow readSpawnerRow(FriendlyByteBuf b) {
        var block = new BlockPoint(b.readInt(), b.readInt(), b.readInt());
        String type = text(b);
        int delay = b.readVarInt(), activation = b.readVarInt();
        if (delay < -1 || activation < 0) throw new DecoderException("Invalid spawner row");
        return new SpawnerRow(block, type, delay, activation, b.readBoolean());
    }
    private static void writeBounds(FriendlyByteBuf b, BlockBounds bounds) {
        pos(b, bounds.minX(), bounds.minY(), bounds.minZ());
        pos(b, bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }
    private static BlockBounds readBounds(FriendlyByteBuf b) {
        var bounds = new BlockBounds(b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt());
        if (bounds.minX() > bounds.maxX() || bounds.minY() > bounds.maxY() || bounds.minZ() > bounds.maxZ()) {
            throw new DecoderException("Invalid world bounds");
        }
        return bounds;
    }
    static void writeLayer(FriendlyByteBuf b, WorldLayer layer) {
        b.writeByte(switch (layer) {
            case NONE -> 0;
            case HOSTILE_SPAWN -> 1;
            case BLOCK_LIGHT -> 2;
            case CHUNKS -> 3;
            case SKY_LIGHT -> 4;
            case SLIME_CHUNKS -> 5;
            case GOLEM_SPAWN -> 6;
            case STRUCTURES -> 7;
            case GUARDIAN_SPAWN -> 8;
            case PILLAGER_SPAWN -> 9;
            case PASSIVE_SPAWN -> 10;
            case SPAWNER -> 11;
        });
    }
    static WorldLayer readLayer(FriendlyByteBuf b) {
        return switch (b.readUnsignedByte()) {
            case 0 -> WorldLayer.NONE;
            case 1 -> WorldLayer.HOSTILE_SPAWN;
            case 2 -> WorldLayer.BLOCK_LIGHT;
            case 3 -> WorldLayer.CHUNKS;
            case 4 -> WorldLayer.SKY_LIGHT;
            case 5 -> WorldLayer.SLIME_CHUNKS;
            case 6 -> WorldLayer.GOLEM_SPAWN;
            case 7 -> WorldLayer.STRUCTURES;
            case 8 -> WorldLayer.GUARDIAN_SPAWN;
            case 9 -> WorldLayer.PILLAGER_SPAWN;
            case 10 -> WorldLayer.PASSIVE_SPAWN;
            case 11 -> WorldLayer.SPAWNER;
            default -> throw new DecoderException("Invalid world overlay layer");
        };
    }
    static int readRequestId(FriendlyByteBuf b) {
        int id = b.readVarInt();
        if (id < 0) throw new DecoderException("Invalid world request ID");
        return id;
    }
    private static int tileCount(FriendlyByteBuf b) {
        int count = b.readVarInt();
        if (count < 0 || count > InspectionLimits.MAX_TILES) throw new DecoderException("Invalid terrain tile count");
        return count;
    }
    private static void mob(FriendlyByteBuf b, MobView v) {
        b.writeUUID(v.id()); b.writeVarInt(v.entityId()); text(b,v.name()); text(b,v.profession()); point(b,v.position());
        text(b,v.activity()); b.writeVarInt(v.age()); b.writeVarInt(v.inventoryFoodUnits());
        b.writeBoolean(v.sleeping()); b.writeBoolean(v.canBreed());
        list(b,v.destinations(),InspectionLimits.MAX_DESTINATIONS,(buf,d)->{
            text(buf,d.kind()); text(buf,d.dimension()); pos(buf,d.x(),d.y(),d.z());
        });
        CompactCodec.writePath(b, v.path(), InspectionLimits.MAX_PATH_NODES); b.writeVarInt(v.pathIndex());
        list(b,v.schedule(),InspectionLimits.MAX_SCHEDULE,(buf,s)->{buf.writeVarInt(s.tick()); text(buf,s.activity());});
        list(b,v.notes(),InspectionLimits.MAX_NOTES,SnapshotCodec::text);
        text(b, v.type()); text(b, v.category()); text(b, v.navigation()); text(b, v.intent());
        b.writeBoolean(v.target() != null);
        if (v.target() != null) point(b, v.target());
        b.writeFloat(v.health()); b.writeFloat(v.maxHealth());
        b.writeBoolean(v.trades() != null);
        if (v.trades() != null) writeTrades(b, v.trades());
        b.writeBoolean(v.bell() != null);
        if (v.bell() != null) {
            point(b, v.bell().center());
            b.writeDouble(v.bell().hearingRadius());
        }
        writeOptionalHorse(b, v.horse());
        b.writeBoolean(v.allay() != null);
        if (v.allay() != null) {
            b.writeBoolean(v.allay().dancing());
            b.writeBoolean(v.allay().canDuplicate());
            b.writeVarLong(v.allay().cooldownTicks());
        }
        writeOptionalBlockPoint(b, v.targetBlock());
        writeOptionalEntityTarget(b, v.attackTarget());
        b.writeBoolean(v.warden() != null);
        if (v.warden() != null) {
            b.writeVarInt(v.warden().anger());
            b.writeVarInt(v.warden().angryThreshold());
            text(b, v.warden().state());
            writeOptionalEntityTarget(b, v.warden().suspect());
            writeOptionalBlockPoint(b, v.warden().disturbance());
        }
        TeleportCodec.writeEnderman(b, v.enderman());
    }
    private static void writeOptionalBlockPoint(FriendlyByteBuf b, BlockPoint block) {
        b.writeBoolean(block != null);
        if (block != null) pos(b, block.x(), block.y(), block.z());
    }
    private static BlockPoint readOptionalBlockPoint(FriendlyByteBuf b) {
        return b.readBoolean() ? new BlockPoint(b.readInt(), b.readInt(), b.readInt()) : null;
    }
    private static void writeOptionalEntityTarget(FriendlyByteBuf b, EntityTarget target) {
        b.writeBoolean(target != null);
        if (target != null) {
            text(b, target.name());
            text(b, target.type());
            point(b, target.position());
        }
    }
    private static EntityTarget readOptionalEntityTarget(FriendlyByteBuf b) {
        return b.readBoolean() ? new EntityTarget(text(b), text(b), point(b)) : null;
    }
    private static void writeOptionalHorse(FriendlyByteBuf b, HorseView horse) {
        b.writeBoolean(horse != null);
        if (horse != null) {
            b.writeDouble(horse.baseHealth());
            b.writeDouble(horse.baseSpeed());
            b.writeDouble(horse.baseJump());
            b.writeBoolean(horse.tamed());
            b.writeBoolean(horse.fullHealth());
            b.writeVarInt(horse.loveTicks());
            b.writeBoolean(horse.mounted());
        }
    }
    private static MobView mob(FriendlyByteBuf b) {
        UUID id=b.readUUID(); int entity=b.readVarInt(); String name=text(b), profession=text(b); Point position=point(b);
        String activity=text(b); int age=b.readVarInt(),food=b.readVarInt(); boolean sleeping=b.readBoolean(),breed=b.readBoolean();
        var destinations=list(b,InspectionLimits.MAX_DESTINATIONS,buf->new Destination(text(buf),text(buf),buf.readInt(),buf.readInt(),buf.readInt()));
        var path=CompactCodec.readPath(b, InspectionLimits.MAX_PATH_NODES); int index=b.readVarInt();
        if(index<0 || index>InspectionLimits.MAX_PATH_NODES)throw new DecoderException("Invalid path progress");
        var schedule=list(b,InspectionLimits.MAX_SCHEDULE,buf->{
            int tick=buf.readVarInt(); if(tick<0 || tick>=24000)throw new DecoderException("Invalid schedule tick");
            return new ScheduleEntry(tick,text(buf));
        });
        var notes=list(b,InspectionLimits.MAX_NOTES,SnapshotCodec::text);
        String type = text(b), category = text(b), navigation = text(b), intent = text(b);
        Point target = b.readBoolean() ? point(b) : null;
        float health = b.readFloat(), maximumHealth = b.readFloat();
        if (!Float.isFinite(health) || !Float.isFinite(maximumHealth)) throw new DecoderException("Invalid mob health");
        TradeListing trades = b.readBoolean() ? readTrades(b) : null;
        BellView bell = null;
        if (b.readBoolean()) {
            Point center = point(b);
            double radius = b.readDouble();
            if (!(radius > 0 && radius <= 32)) throw new DecoderException("Invalid bell hearing radius");
            bell = new BellView(center, radius);
        }
        HorseView horse = b.readBoolean() ? readHorse(b) : null;
        AllayView allay = null;
        if (b.readBoolean()) {
            boolean dancing = b.readBoolean(), canDuplicate = b.readBoolean();
            long cooldown = b.readVarLong();
            if (cooldown < 0) throw new DecoderException("Invalid allay cooldown");
            allay = new AllayView(dancing, canDuplicate, cooldown);
        }
        BlockPoint targetBlock = readOptionalBlockPoint(b);
        EntityTarget attackTarget = readOptionalEntityTarget(b);
        WardenView warden = null;
        if (b.readBoolean()) {
            int anger = b.readVarInt(), threshold = b.readVarInt();
            if (anger < 0 || threshold <= 0) throw new DecoderException("Invalid Warden anger");
            warden = new WardenView(anger, threshold, text(b), readOptionalEntityTarget(b), readOptionalBlockPoint(b));
        }
        return new MobView(id, entity, name, profession, position, activity, age, food,
                sleeping, breed, destinations, path, index, schedule, notes,
                type, category, navigation, intent, target, health, maximumHealth, trades, bell, horse, allay,
                targetBlock, attackTarget, warden, TeleportCodec.readEnderman(b));
    }
    private static HorseView readHorse(FriendlyByteBuf b) {
        double health = b.readDouble(), speed = b.readDouble(), jump = b.readDouble();
        boolean tamed = b.readBoolean(), fullHealth = b.readBoolean();
        int love = b.readVarInt();
        if (!Double.isFinite(health) || !Double.isFinite(speed) || !Double.isFinite(jump)
                || health < 0 || speed < 0 || jump < 0 || love < 0) throw new DecoderException("Invalid horse attributes");
        return new HorseView(health, speed, jump, tamed, fullHealth, love, b.readBoolean());
    }
    private static void writeTrades(FriendlyByteBuf b, TradeListing trades) {
        b.writeVarInt(trades.level());
        b.writeVarInt(trades.experience());
        b.writeBoolean(trades.generated());
        b.writeBoolean(trades.truncated());
        list(b, trades.offers(), InspectionLimits.MAX_TRADE_OFFERS, (buf, offer) -> {
            writeTradeItem(buf, offer.first());
            buf.writeBoolean(offer.second() != null);
            if (offer.second() != null) writeTradeItem(buf, offer.second());
            writeTradeItem(buf, offer.result());
            buf.writeVarInt(offer.uses());
            buf.writeVarInt(offer.maxUses());
        });
    }
    private static TradeListing readTrades(FriendlyByteBuf b) {
        int level = tradeNumber(b), experience = tradeNumber(b);
        boolean generated = b.readBoolean(), truncated = b.readBoolean();
        var offers = list(b, generated ? InspectionLimits.MAX_TRADE_OFFERS : 0, buf -> {
            TradeItem first = readTradeItem(buf);
            TradeItem second = buf.readBoolean() ? readTradeItem(buf) : null;
            TradeItem result = readTradeItem(buf);
            return new TradeOffer(first, second, result, tradeNumber(buf), tradeNumber(buf));
        });
        return new TradeListing(level, experience, generated, truncated, offers);
    }
    private static void writeTradeItem(FriendlyByteBuf b, TradeItem item) {
        text(b, item.item());
        b.writeVarInt(item.count());
        text(b, item.detail());
    }
    private static TradeItem readTradeItem(FriendlyByteBuf b) {
        String item = text(b);
        int count = tradeNumber(b);
        if (item.isBlank() || count == 0) throw new DecoderException("Invalid trade item");
        return new TradeItem(item, count, text(b));
    }
    private static int tradeNumber(FriendlyByteBuf b) {
        int number = b.readVarInt();
        if (number < 0) throw new DecoderException("Invalid trade number");
        return number;
    }
    static void text(FriendlyByteBuf b,String s){b.writeUtf(InspectionLimits.text(s),InspectionLimits.MAX_TEXT);}
    static String text(FriendlyByteBuf b){return b.readUtf(InspectionLimits.MAX_TEXT);}
    static void point(FriendlyByteBuf b,Point p){b.writeDouble(p.x());b.writeDouble(p.y());b.writeDouble(p.z());}
    static Point point(FriendlyByteBuf b){
        double x=b.readDouble(),y=b.readDouble(),z=b.readDouble();
        if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z))throw new DecoderException("Nonfinite position");
        return new Point(x,y,z);
    }
    private static void pos(FriendlyByteBuf b,int x,int y,int z){b.writeInt(x);b.writeInt(y);b.writeInt(z);}
    private static <T> void list(FriendlyByteBuf b,List<T> values,int max,BiConsumer<FriendlyByteBuf,T> writer){
        if(values.size()>max)throw new EncoderException("Snapshot list exceeds protocol limit");
        b.writeVarInt(values.size()); for(T value:values)writer.accept(b,value);
    }
    private static <T> List<T> list(FriendlyByteBuf b,int max,Function<FriendlyByteBuf,T> reader){
        int size=b.readVarInt(); if(size<0||size>max)throw new DecoderException("Snapshot list exceeds protocol limit");
        var values=new ArrayList<T>(size); for(int i=0;i<size;i++)values.add(reader.apply(b)); return List.copyOf(values);
    }
}
