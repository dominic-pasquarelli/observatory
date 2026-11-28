package dev.observatory.client;

import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.VillagerView;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.network.QueryPayload;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Client-only session state. It never reads or changes an entity's server brain. */
public final class ClientState {
    public static boolean enabled;
    public static boolean inspect;
    public static boolean paths = true;
    public static boolean destinations = true;
    public static boolean pois;
    public static boolean terrain = true;
    public static boolean curtains = true;
    public static boolean showAll = true;
    public static float opacity = 0.8F;
    public static int radius = 32;
    private static Snapshot snapshot = Snapshot.message("waiting", "Open Observatory to begin inspection.");
    private static UUID selected;
    private static final Set<UUID> pinned = new LinkedHashSet<>();
    private static long receivedNanos;
    private static int ticks;
    private static int lastSentTick = -80;
    private static boolean queryPending;
    private static boolean scanPending;
    private static String dimension = "";

    private ClientState() {}

    public static Snapshot snapshot() { return snapshot; }
    public static UUID selected() { return selected; }
    public static Set<UUID> pinned() { return Set.copyOf(pinned); }
    public static boolean visible(UUID id) { return showAll || id.equals(selected) || pinned.contains(id); }
    public static VillagerView selectedView() {
        return selected == null ? null : snapshot.villagers().stream()
                .filter(view -> view.id().equals(selected)).findFirst().orElse(null);
    }
    public static boolean isFresh() {
        return receivedNanos != 0 && System.nanoTime() - receivedNanos < 15_000_000_000L
                && "ok".equals(snapshot.status());
    }
    public static String statusLabel() {
        if ("ok".equals(snapshot.status())) return isFresh() ? "LIVE" : "STALE";
        return snapshot.status().toUpperCase(java.util.Locale.ROOT);
    }
    public static boolean scanPending() { return scanPending; }
    public static long ageMillis() {
        return receivedNanos == 0 ? -1 : Math.max(0, (System.nanoTime() - receivedNanos) / 1_000_000);
    }
    public static void accept(Snapshot incoming) {
        snapshot = incoming;
        receivedNanos = System.nanoTime();
    }
    public static void select(UUID id) {
        selected = id;
        request(false);
    }
    public static void togglePin() {
        if (selected == null) return;
        if (!pinned.remove(selected)) {
            if (pinned.size() >= 16) pinned.remove(pinned.iterator().next());
            pinned.add(selected);
        }
    }
    public static void setEnabled(boolean value) {
        enabled = value;
        if (!enabled) { inspect = false; scanPending = false; }
        request(false);
    }
    public static void request(boolean scan) {
        // A screen action can enable inspection, change selection, and request a
        // scan in the same frame. Merge those actions into one bounded request.
        queryPending = true;
        scanPending = enabled && (scanPending || scan);
    }
    private static void flushQuery() {
        if (!queryPending || ticks - lastSentTick < 8) return;
        if (ObservatoryNetwork.canQuery()) {
            ObservatoryNetwork.sendQuery(new QueryPayload(enabled, radius, selected, scanPending));
        } else if (enabled) {
            snapshot = Snapshot.message("unavailable", "Server inspection unavailable. Install Observatory on this server.");
            receivedNanos = 0;
        }
        queryPending = false;
        scanPending = false;
        lastSentTick = ticks;
    }
    public static void openScreen() {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!enabled) setEnabled(true);
        game.setScreen(new ObservatoryScreen());
    }
    public static void toggleInspect() {
        setInspect(!inspect);
        Minecraft game = Minecraft.getInstance();
        if (game.player != null) game.player.displayClientMessage(Component.literal(inspect
                ? "Observatory inspect ON: left-click a villager; I to leave inspect mode."
                : "Observatory inspect OFF"), true);
    }
    public static void setInspect(boolean value) {
        if (value && !enabled) setEnabled(true);
        inspect = value;
        releaseAttack();
    }
    public static void releaseAttack() {
        Minecraft game = Minecraft.getInstance();
        game.options.keyAttack.setDown(false);
        while (game.options.keyAttack.consumeClick()) { /* discard queued attacks on inspection entry */ }
    }
    public static void tick() {
        Minecraft game = Minecraft.getInstance();
        if (game.level == null || game.player == null) {
            if (!dimension.isEmpty()) reset();
            return;
        }
        String current = game.level.dimension().location().toString();
        if (!dimension.equals(current)) {
            dimension = current;
            selected = null;
            pinned.clear();
            snapshot = Snapshot.message("waiting", "Waiting for a server snapshot.");
            receivedNanos = 0;
            scanPending = false;
            if (enabled) request(false);
        }
        ticks++;
        if (enabled && ticks % 80 == 0) request(false);
        flushQuery();
    }
    public static void reset() {
        enabled = false;
        inspect = false;
        selected = null;
        pinned.clear();
        snapshot = Snapshot.message("waiting", "Not connected to a world.");
        receivedNanos = 0;
        dimension = "";
        ticks = 0;
        lastSentTick = -80;
        queryPending = false;
        scanPending = false;
    }
}
