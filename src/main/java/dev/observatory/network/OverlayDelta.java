package dev.observatory.network;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;

import java.util.Objects;

/**
 * Sender-side record of the overlays a viewer already holds.
 *
 * <p>A finished terrain, World, enclosure, bee or village result can stay visible for a minute or more.
 * Instead of re-encoding thousands of unchanged tiles each second, the sender references
 * the copy the receiver already has. The receiver mirrors this state in
 * {@link SnapshotAssembler}; both change only when a snapshot is sent, in order.
 */
public final class OverlayDelta {
    private AreaScan scan;
    private WorldOverlay world;
    private EnclosureView enclosure;
    private ApiaryData.View apiary;
    private VillageData.View village;
    private WanderData.View wander;
    private TeleportData.View teleport;

    /** Compares with what was last sent, then records this snapshot as sent. */
    public OverlayReuse next(Snapshot snapshot) {
        boolean scanSame = snapshot.scan() != null && same(scan, snapshot.scan());
        boolean worldSame = snapshot.world() != null && same(world, snapshot.world());
        boolean enclosureSame = snapshot.enclosure() != null && same(enclosure, snapshot.enclosure());
        scan = snapshot.scan();
        world = snapshot.world();
        boolean apiarySame = snapshot.apiary() != null && same(apiary, snapshot.apiary());
        boolean villageSame = snapshot.village() != null && same(village, snapshot.village());
        boolean wanderSame = snapshot.wander() != null && same(wander, snapshot.wander());
        boolean teleportSame = snapshot.teleport() != null && same(teleport, snapshot.teleport());
        enclosure = snapshot.enclosure();
        apiary = snapshot.apiary();
        village = snapshot.village();
        wander = snapshot.wander();
        teleport = snapshot.teleport();
        return new OverlayReuse(scanSame, scanSame ? fingerprint(scan) : 0,
                worldSame, worldSame ? fingerprint(world) : 0,
                enclosureSame, enclosureSame ? fingerprint(enclosure) : 0,
                apiarySame, apiarySame ? fingerprint(apiary) : 0,
                villageSame, villageSame ? fingerprint(village) : 0,
                wanderSame, wanderSame ? fingerprint(wander) : 0,
                teleportSame, teleportSame ? fingerprint(teleport) : 0);
    }

    /** Forget what was sent, so the next snapshot carries every overlay in full. */
    public void reset() {
        scan = null;
        world = null;
        enclosure = null;
        apiary = null;
        village = null;
        wander = null;
        teleport = null;
    }

    private static boolean same(Object sent, Object current) {
        return sent == current || sent != null && sent.equals(current);
    }

    // Fingerprints use only values that hash identically in every JVM (no enum identity hashes).
    static int fingerprint(AreaScan scan) {
        return Objects.hash(scan.mob(), scan.radius(), scan.tiles().size(), scan.truncated(), scan.note(), scan.mode(),
                scan.complete(), scan.comparisonAvailable(), scan.connected(), scan.additional(), scan.gates());
    }

    static int fingerprint(WorldOverlay world) {
        return Objects.hash(world.layer().ordinal(), world.requestId(), world.sampledAt(), world.radius(),
                world.tiles().size(), world.complete(), world.note(), world.structures().size(), world.spawner() != null,
                world.spawner() != null && world.spawner().check() != null ? world.spawner().check().cells().size() : -1);
    }

    static int fingerprint(EnclosureView enclosure) {
        return Objects.hash(enclosure.status().ordinal(), enclosure.requestId(), enclosure.sampledAt(),
                enclosure.cells().size(), enclosure.animals().size(), enclosure.totalAnimals(), enclosure.note(),
                enclosure.edges().size(), enclosure.checks().size());
    }

    static int fingerprint(ApiaryData.View apiary) {
        return Objects.hash(apiary.status().ordinal(), apiary.requestId(), apiary.sampledAt(), apiary.progress(),
                apiary.note(), apiary.hives().size(), apiary.bees().size(), apiary.columns().size(),
                apiary.markers().size(), apiary.trails().size(), apiary.findings(), apiary.reachCells());
    }

    static int fingerprint(VillageData.View village) {
        return Objects.hash(village.status().ordinal(), village.scope().ordinal(), village.requestId(), village.sampledAt(),
                village.progress(), village.note(), village.residents().size(), village.pois().size(), village.routes().size(),
                village.cells().size(), village.markers().size(), village.findings(), village.walkCells());
    }

    static int fingerprint(TeleportData.View teleport) {
        return Objects.hash(teleport.status().ordinal(), teleport.requestId(), teleport.sampledAt(), teleport.progress(),
                teleport.type(), layerPrint(teleport.random()), layerPrint(teleport.chase()), teleport.notes());
    }

    private static int layerPrint(TeleportData.Layer layer) {
        if (layer == null) return 0;
        return Objects.hash(layer.kind().ordinal(), layer.cells().size(), layer.allCells(), layer.target(), layer.hypothetical(),
                Float.floatToIntBits(layer.landed()), Float.floatToIntBits(layer.unknown()),
                Float.floatToIntBits(layer.landedScale()), Float.floatToIntBits(layer.failedScale()));
    }

    static int fingerprint(WanderData.View wander) {
        return Objects.hash(wander.status().ordinal(), wander.requestId(), wander.sampledAt(), wander.progress(),
                wander.type(), wander.area(), wander.next(), wander.starts(), wander.cells().size(), wander.allCells(),
                wander.notes(), Float.floatToIntBits(wander.nextScale()), Float.floatToIntBits(wander.pullScale()));
    }
}
