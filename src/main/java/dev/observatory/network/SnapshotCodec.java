package dev.observatory.network;

import dev.observatory.model.InspectionData.*;
import dev.observatory.model.InspectionLimits;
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
    private SnapshotCodec() {}
    public static void write(FriendlyByteBuf b, Snapshot s) {
        b.writeLong(s.gameTick()); b.writeLong(s.dayTime());
        text(b, s.dimension()); text(b, s.status()); text(b, s.message());
        list(b, s.mobs(), InspectionLimits.MAX_MOBS, SnapshotCodec::mob);
        list(b, s.pois(), InspectionLimits.MAX_POIS, (buf, p) -> {
            text(buf, p.kind()); pos(buf, p.x(), p.y(), p.z()); buf.writeVarInt(p.freeTickets());
        });
        b.writeBoolean(s.scan() != null);
        if (s.scan() != null) {
            var scan = s.scan();
            b.writeUUID(scan.mob()); point(b, scan.origin()); b.writeVarInt(scan.radius());
            b.writeBoolean(scan.truncated()); text(b, scan.note());
            list(b, scan.tiles(), InspectionLimits.MAX_TILES, (buf, t) -> {
                pos(buf, t.x(), t.y(), t.z()); buf.writeByte(t.status());
            });
            b.writeBoolean("open_gates".equals(scan.mode()));
            b.writeBoolean(scan.complete());
            b.writeBoolean(scan.comparisonAvailable());
            b.writeVarInt(scan.connected());
            b.writeVarInt(scan.additional());
            b.writeVarInt(scan.gates());
        }
        b.writeBoolean(s.world() != null);
        if (s.world() != null) writeWorld(b, s.world());
    }
    public static Snapshot read(FriendlyByteBuf b) {
        long tick = b.readLong(), day = b.readLong();
        String dimension = text(b), status = text(b), message = text(b);
        var mobs = list(b, InspectionLimits.MAX_MOBS, SnapshotCodec::mob);
        var pois = list(b, InspectionLimits.MAX_POIS, buf -> new PoiView(text(buf), buf.readInt(), buf.readInt(), buf.readInt(), buf.readVarInt()));
        AreaScan scan = null;
        if (b.readBoolean()) {
            UUID id = b.readUUID(); Point origin = point(b); int radius = b.readVarInt();
            if (radius < 0 || radius > InspectionLimits.MAX_SCAN_RADIUS) throw new DecoderException("Invalid scan radius");
            boolean truncated = b.readBoolean(); String note = text(b);
            var tiles = list(b, InspectionLimits.MAX_TILES, buf -> {
                int x = buf.readInt(), y = buf.readInt(), z = buf.readInt(), value = buf.readUnsignedByte();
                if (value > 3) throw new DecoderException("Invalid tile status");
                return new Tile(x, y, z, value);
            });
            String mode = b.readBoolean() ? "open_gates" : "current";
            boolean complete = b.readBoolean();
            boolean comparisonAvailable = b.readBoolean();
            int connected = tileCount(b), additional = tileCount(b), gates = tileCount(b);
            scan = new AreaScan(id, origin, radius, tiles, truncated, note,
                    mode, complete, comparisonAvailable, connected, additional, gates);
        }
        WorldOverlay world = b.readBoolean() ? readWorld(b) : null;
        return new Snapshot(tick, day, dimension, status, message, mobs, pois, scan, world);
    }
    private static void writeWorld(FriendlyByteBuf b, WorldOverlay world) {
        writeLayer(b, world.layer());
        b.writeVarInt(world.requestId());
        point(b, world.origin());
        b.writeVarInt(world.radius());
        b.writeBoolean(world.complete());
        text(b, world.note());
        list(b, world.tiles(), InspectionLimits.MAX_WORLD_TILES, (buf, tile) -> {
            pos(buf, tile.x(), tile.y(), tile.z());
            buf.writeByte(tile.value());
        });
    }
    private static WorldOverlay readWorld(FriendlyByteBuf b) {
        WorldLayer layer = readLayer(b);
        int maximum = switch (layer) {
            case HOSTILE_SPAWN -> 4;
            case BLOCK_LIGHT -> 16;
            case CHUNKS -> 3;
            case NONE -> throw new DecoderException("Missing world overlay layer");
        };
        int requestId = readRequestId(b);
        Point origin = point(b);
        int radius = b.readVarInt();
        if (radius < 0 || radius > InspectionLimits.MAX_WORLD_RADIUS) {
            throw new DecoderException("Invalid world overlay radius");
        }
        boolean complete = b.readBoolean();
        String note = text(b);
        var tiles = list(b, InspectionLimits.MAX_WORLD_TILES, buf -> {
            int x = buf.readInt(), y = buf.readInt(), z = buf.readInt(), value = buf.readUnsignedByte();
            if (value > maximum) throw new DecoderException("Invalid world tile value");
            return new WorldTile(x, y, z, value);
        });
        return new WorldOverlay(layer, origin, radius, tiles, complete, note, requestId);
    }
    static void writeLayer(FriendlyByteBuf b, WorldLayer layer) {
        b.writeByte(switch (layer) {
            case NONE -> 0;
            case HOSTILE_SPAWN -> 1;
            case BLOCK_LIGHT -> 2;
            case CHUNKS -> 3;
        });
    }
    static WorldLayer readLayer(FriendlyByteBuf b) {
        return switch (b.readUnsignedByte()) {
            case 0 -> WorldLayer.NONE;
            case 1 -> WorldLayer.HOSTILE_SPAWN;
            case 2 -> WorldLayer.BLOCK_LIGHT;
            case 3 -> WorldLayer.CHUNKS;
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
        list(b,v.path(),InspectionLimits.MAX_PATH_NODES,SnapshotCodec::point); b.writeVarInt(v.pathIndex());
        list(b,v.schedule(),InspectionLimits.MAX_SCHEDULE,(buf,s)->{buf.writeVarInt(s.tick()); text(buf,s.activity());});
        list(b,v.notes(),InspectionLimits.MAX_NOTES,SnapshotCodec::text);
        text(b, v.type()); text(b, v.category()); text(b, v.navigation()); text(b, v.intent());
        b.writeBoolean(v.target() != null);
        if (v.target() != null) point(b, v.target());
        b.writeFloat(v.health()); b.writeFloat(v.maxHealth());
    }
    private static MobView mob(FriendlyByteBuf b) {
        UUID id=b.readUUID(); int entity=b.readVarInt(); String name=text(b), profession=text(b); Point position=point(b);
        String activity=text(b); int age=b.readVarInt(),food=b.readVarInt(); boolean sleeping=b.readBoolean(),breed=b.readBoolean();
        var destinations=list(b,InspectionLimits.MAX_DESTINATIONS,buf->new Destination(text(buf),text(buf),buf.readInt(),buf.readInt(),buf.readInt()));
        var path=list(b,InspectionLimits.MAX_PATH_NODES,SnapshotCodec::point); int index=b.readVarInt();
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
        return new MobView(id, entity, name, profession, position, activity, age, food,
                sleeping, breed, destinations, path, index, schedule, notes,
                type, category, navigation, intent, target, health, maximumHealth);
    }
    private static void text(FriendlyByteBuf b,String s){b.writeUtf(InspectionLimits.text(s),InspectionLimits.MAX_TEXT);}
    private static String text(FriendlyByteBuf b){return b.readUtf(InspectionLimits.MAX_TEXT);}
    private static void point(FriendlyByteBuf b,Point p){b.writeDouble(p.x());b.writeDouble(p.y());b.writeDouble(p.z());}
    private static Point point(FriendlyByteBuf b){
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
