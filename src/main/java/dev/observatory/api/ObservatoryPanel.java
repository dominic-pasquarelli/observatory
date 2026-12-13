package dev.observatory.api;

import dev.observatory.client.ClientPanel;
import dev.observatory.model.HorseBreeding;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.SpawnerRow;
import dev.observatory.model.InspectionData.WorldLayer;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Controls the physical client's panel workflow on the Minecraft client thread.
 * Drafts and selections can be edited with the panel closed.
 */
public final class ObservatoryPanel {
    private ObservatoryPanel() {}

    public enum Tab { NEARBY, INSPECTOR, OVERLAYS, WORLD, ROUTES, ENCLOSURE, PALETTE, BEES, VILLAGE, SITE }
    /** {@code ALL} lists mobs and monster spawners; {@code SPAWNERS} lists only the spawners. */
    public enum NearbyCategory { ALL, VILLAGER, LIVESTOCK, HOSTILE, OTHER, SPAWNERS }
    public enum ExportStatus { SAVED, BUSY, NO_OBSERVATION, FAILED }

    /** Panel choices. Empty row and mate selections have null IDs. */
    public record State(boolean visible, Tab tab, boolean worldChooserOpen, NearbyCategory nearbyCategory,
            String nearbySearch, UUID highlightedNearby, UUID highlightedAnimal, WorldLayer worldLayer,
            int worldOffset, int schedulePreviewTick, UUID horseMate, HorsePairing.Goal pairingGoal) {}
    public record SchedulePreview(int tick, String activity, Optional<Destination> destination) {}
    public record ExportResult(ExportStatus status, Optional<Path> path) {}

    public static State state() { return ClientPanel.state(); }
    public static boolean open() { return ClientPanel.open(null); }
    public static boolean open(Tab tab) { return ClientPanel.open(tab); }
    public static boolean close() { return ClientPanel.close(); }
    public static void setTab(Tab tab) { ClientPanel.selectTab(tab); }
    public static boolean pickInWorld() { return ClientPanel.pickInWorld(); }

    public static void setNearbyFilter(NearbyCategory category, String search) { ClientPanel.setFilter(category, search); }
    public static List<MobView> nearbyMobs() { return ClientPanel.nearbyMobs(); }
    /** Loaded monster spawners the Nearby filter leaves. Empty in the client-view fallback. */
    public static List<SpawnerRow> nearbySpawners() { return ClientPanel.nearbySpawners(); }
    /** Checks one exact spawner block in the World tab's Mob spawner layer; false without server data. */
    public static boolean checkSpawner(BlockPoint block) { return ClientPanel.checkSpawner(block); }
    public static boolean highlightNearby(UUID mob) { return ClientPanel.highlightNearby(mob); }
    public static boolean inspectHighlightedMob() { return ClientPanel.inspectHighlightedMob(); }
    public static boolean highlightEnclosureAnimal(UUID mob) { return ClientPanel.highlightEnclosureAnimal(mob); }
    public static boolean inspectHighlightedAnimal() { return ClientPanel.inspectHighlightedAnimal(); }
    public static boolean locateHighlightedAnimal() { return ClientPanel.locateHighlightedAnimal(); }

    public static void setWorldChooserOpen(boolean open) { ClientPanel.setWorldChooser(open); }
    public static void setWorldDraft(WorldLayer layer, int offset) { ClientPanel.setWorldDraft(layer, offset); }
    public static boolean scanWorldDraft() { return ClientPanel.scanWorldDraft(); }

    public static void setSchedulePreviewTick(int tick) { ClientPanel.setSchedulePreviewTick(tick); }
    public static Optional<SchedulePreview> schedulePreview() { return ClientPanel.schedulePreview(); }
    public static boolean showTrades() { return ClientPanel.showTrades(); }
    public static boolean setHorseMate(UUID mate) { return ClientPanel.setHorseMate(mate); }
    public static List<MobView> horseMateCandidates() { return ClientPanel.horseMateCandidates(); }
    public static Optional<HorseBreeding.Comparison> horseComparison() { return ClientPanel.horseComparison(); }
    public static void setPairingGoal(HorsePairing.Goal goal) { ClientPanel.setPairingGoal(goal); }
    public static List<HorsePairing.Pair> recommendedPairs() { return ClientPanel.recommendedPairs(); }
    public static boolean setRecommendedPairHighlighted(boolean highlight) {
        return ClientPanel.setRecommendedPairHighlighted(highlight);
    }

    /** Starts the same local JSON export as the panel button and reports its outcome asynchronously. */
    public static CompletableFuture<ExportResult> exportJson() { return ClientPanel.exportJson(); }
}
