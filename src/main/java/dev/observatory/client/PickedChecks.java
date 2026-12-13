package dev.observatory.client;

import dev.observatory.model.InspectionData.Snapshot;

/**
 * The checks a player starts by picking something in the world: a hive for the bee check, a bell
 * or a villager for the village check, a mob for the wander check, an enderman for the teleport check. One place to reset them all and filter their answers, so
 * adding a check touches this class rather than every reset path in {@link ClientState}.
 */
final class PickedChecks {
    private PickedChecks() {}

    /** Forgets every picked check without telling the server; used on disconnect, denial and pausing. */
    static void reset() {
        ApiaryClient.reset();
        VillageClient.reset();
        WanderClient.reset();
        TeleportClient.reset();
    }

    /** Keeps only each check's answer to its latest request. */
    static Snapshot accept(Snapshot snapshot, boolean authorized) {
        Snapshot kept = VillageClient.accept(ApiaryClient.accept(snapshot, authorized), authorized);
        return TeleportClient.accept(WanderClient.accept(kept, authorized), authorized);
    }
}
