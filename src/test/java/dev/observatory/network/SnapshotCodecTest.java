package dev.observatory.network;

import dev.observatory.model.InspectionData.*;
import dev.observatory.model.InspectionLimits;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotCodecTest {
    private final UUID id = UUID.fromString("143c4ca9-160c-4202-9de3-11b6ee45c714");
    private MobView villager() {
        return new MobView(id, 42, "Ada", "minecraft:farmer", new Point(2.5, 65, -3.5),
                "minecraft:work", -100, 8, false, false,
                List.of(new Destination("home", "minecraft:overworld", -12, 65, 24)),
                List.of(new Point(2.5,65,-3.5),new Point(3.5,65,-3.5)), 1,
                List.of(new ScheduleEntry(0,"minecraft:idle"),new ScheduleEntry(13000,"minecraft:rest")),
                List.of("Food reflects inventory only"), "minecraft:villager", "villager", "ground",
                "Walk target", new Point(-2, 65, -9.5), 16, 20);
    }
    private Snapshot snapshot() {
        return new Snapshot(123456, 6000, "minecraft:overworld", "ok", "Live observation",
                List.of(villager()), List.of(new PoiView("minecraft:home", -12,65,24,0)),
                new AreaScan(id, new Point(2,65,-3), 12,
                        List.of(new Tile(2,65,-3,0), new Tile(3,65,-3,2), new Tile(4,65,-3,3)),
                        true, "Scan edge reached", "open_gates", true, true, 1, 1, 1),
                new WorldOverlay(WorldLayer.HOSTILE_SPAWN, new Point(2, 65, -3), 24,
                        List.of(new WorldTile(2, 65, -3, 3), new WorldTile(3, 65, -3, 4)), true,
                        "Standard hostile ground spawn candidates", 27));
    }
    @Test void preservesIdentityNegativeCoordinatesAgeAndUnknownFrontier() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf,snapshot());
            assertEquals(snapshot(),SnapshotCodec.read(buf));
            assertEquals(0,buf.readableBytes());
        } finally {buf.release();}
    }
    @Test void rejectsOversizedInboundListBeforeAllocating() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeLong(0).writeLong(0);
            buf.writeUtf("").writeUtf("ok").writeUtf("");
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class,()->SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void refusesOversizedOutboundSnapshots() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var invalid = new Snapshot(0,0,"","ok","",Collections.nCopies(InspectionLimits.MAX_MOBS+1,villager()),List.of(),null);
            assertThrows(EncoderException.class,()->SnapshotCodec.write(buf,invalid));
        } finally {buf.release();}
    }
    @Test void emptyFailureResponseIsNotMistakenForAnObservation() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var denial = Snapshot.message("denied","Operator permission required");
            SnapshotCodec.write(buf,denial);
            assertEquals(denial,SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void rejectsInvalidWorldTileValue() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var world = new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(0, 64, 0), 12,
                    List.of(new WorldTile(0, 64, 0, 17)), true, "", 1);
            SnapshotCodec.write(buf, snapshot().withWorld(world));
            assertThrows(DecoderException.class, () -> SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
    @Test void snapshotsDoNotRetainMutableCollectorLists() {
        var values = new ArrayList<MobView>(); values.add(villager());
        var snapshot = new Snapshot(0,0,"","ok","",values,List.of(),null);
        values.clear();
        assertEquals(1,snapshot.mobs().size());
        assertThrows(UnsupportedOperationException.class,()->snapshot.mobs().clear());
    }
    @Test void worstCaseAllowedGeometryFitsClientPayloadBudget() {
        var base=villager();
        var max=new MobView(id,42,"x".repeat(256),"p".repeat(256),base.position(),"a".repeat(256),0,0,false,true,
                Collections.nCopies(InspectionLimits.MAX_DESTINATIONS,new Destination("home","minecraft:overworld",1,2,3)),
                Collections.nCopies(InspectionLimits.MAX_PATH_NODES,new Point(1,2,3)),0,
                Collections.nCopies(InspectionLimits.MAX_SCHEDULE,new ScheduleEntry(0,"minecraft:idle")),
                Collections.nCopies(InspectionLimits.MAX_NOTES,"n".repeat(256)),
                "minecraft:sheep", "livestock", "ground", "Wandering", new Point(-1, 64, 3), 8, 8);
        var large=new Snapshot(0,0,"minecraft:overworld","ok","",Collections.nCopies(InspectionLimits.MAX_MOBS,max),
                Collections.nCopies(InspectionLimits.MAX_POIS,new PoiView("minecraft:home",1,2,3,0)),
                new AreaScan(id,new Point(0,64,0),24,Collections.nCopies(InspectionLimits.MAX_TILES,new Tile(1,64,2,0)),true,"truncated", "current", true, false, InspectionLimits.MAX_TILES, 0, 0),
                new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(0, 64, 0), 24,
                        Collections.nCopies(InspectionLimits.MAX_WORLD_TILES, new WorldTile(0, 64, 0, 15)),
                        true, "", 1));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SnapshotCodec.write(buf,large);
            assertTrue(buf.readableBytes()<1_048_576,"Must fit NeoForge clientbound payload limit");
            assertEquals(large,SnapshotCodec.read(buf));
        } finally {buf.release();}
    }
}
