package dev.observatory.network;

import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;

import java.util.function.ToIntFunction;

/**
 * Receiver-side counterpart of {@link OverlayDelta}: restores overlays the sender marked
 * unchanged. Used only from the thread that handles incoming snapshots.
 *
 * <p>If a held copy is missing or its fingerprint differs, the overlay is left out rather
 * than shown stale, and the next query asks the sender to resend everything.
 */
public final class SnapshotAssembler {
    private AreaScan scan;
    private WorldOverlay world;
    private EnclosureView enclosure;
    private ApiaryData.View apiary;
    private VillageData.View village;
    private WanderData.View wander;
    private TeleportData.View teleport;
    private boolean resync;

    public Snapshot assemble(SnapshotPayload payload) {
        Snapshot snapshot = payload.snapshot();
        OverlayReuse reuse = payload.reuse();
        // An in-memory connection can deliver the sender's objects without encoding them.
        AreaScan nextScan = snapshot.scan() != null ? snapshot.scan()
                : reuse.scan() ? held(scan, reuse.scanFingerprint(), OverlayDelta::fingerprint) : null;
        WorldOverlay nextWorld = snapshot.world() != null ? snapshot.world()
                : reuse.world() ? held(world, reuse.worldFingerprint(), OverlayDelta::fingerprint) : null;
        EnclosureView nextEnclosure = snapshot.enclosure() != null ? snapshot.enclosure()
                : reuse.enclosure() ? held(enclosure, reuse.enclosureFingerprint(), OverlayDelta::fingerprint) : null;
        ApiaryData.View nextApiary = snapshot.apiary() != null ? snapshot.apiary()
                : reuse.apiary() ? held(apiary, reuse.apiaryFingerprint(), OverlayDelta::fingerprint) : null;
        VillageData.View nextVillage = snapshot.village() != null ? snapshot.village()
                : reuse.village() ? held(village, reuse.villageFingerprint(), OverlayDelta::fingerprint) : null;
        WanderData.View nextWander = snapshot.wander() != null ? snapshot.wander()
                : reuse.wander() ? held(wander, reuse.wanderFingerprint(), OverlayDelta::fingerprint) : null;
        TeleportData.View nextTeleport = snapshot.teleport() != null ? snapshot.teleport()
                : reuse.teleport() ? held(teleport, reuse.teleportFingerprint(), OverlayDelta::fingerprint) : null;
        scan = nextScan;
        world = nextWorld;
        enclosure = nextEnclosure;
        apiary = nextApiary;
        village = nextVillage;
        wander = nextWander;
        teleport = nextTeleport;
        if (nextScan == snapshot.scan() && nextWorld == snapshot.world() && nextEnclosure == snapshot.enclosure()
                && nextApiary == snapshot.apiary() && nextVillage == snapshot.village() && nextWander == snapshot.wander()
                && nextTeleport == snapshot.teleport()) {
            return snapshot;
        }
        // Mobs, POIs and spawner rows are always sent in full and pass through unchanged.
        return snapshot.withScan(nextScan).withWorld(nextWorld).withEnclosure(nextEnclosure).withApiary(nextApiary)
                .withVillage(nextVillage).withWander(nextWander).withTeleport(nextTeleport);
    }

    /** True once after a reference couldn't be restored. */
    public boolean takeResync() {
        boolean requested = resync;
        resync = false;
        return requested;
    }

    private <T> T held(T copy, int expected, ToIntFunction<T> fingerprint) {
        if (copy != null && fingerprint.applyAsInt(copy) == expected) return copy;
        resync = true;
        return null;
    }
}
