package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Status;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.BellBlock;

/**
 * Client side of the village check: the picked bell or villager, the request waiting to be sent,
 * and which map layers to draw. The server owns the check; this class only asks for it and
 * filters out answers to older requests. See docs/VILLAGE_CHECK.md.
 */
public final class VillageClient {
    private static final long STALE_AFTER_NANOS = 15_000_000_000L;

    /** Parts of the world overlay the player can hide one by one. */
    public enum Layer {
        /** Standing spots the villagers' walking rules connect, within the checked box. */
        AREA,
        /** Beds, workstations and bells, outlined red where no route arrives. */
        PLACES,
        /** Routes from where each villager stands now to its places. */
        NOW,
        /** Routes between a villager's places in schedule order through a day. */
        DAY,
        /** Where routes fall short and where walkable ground leaves the box. */
        MARKS
    }

    private static final Set<Layer> shown = EnumSet.allOf(Layer.class);
    private static Scope scope = Scope.VILLAGE;
    private static BlockPos bell;
    private static UUID villager;
    private static VillageData.Request pending;
    private static int requestId;
    private static long requestedNanos;

    private VillageClient() {}

    /** True when a bell or villager has been picked and its check is held or asked for. */
    public static boolean hasTarget() { return scope == Scope.VILLAGE ? bell != null : villager != null; }
    public static Scope scope() { return scope; }
    public static BlockPos bell() { return bell; }
    public static UUID villager() { return villager; }
    public static boolean shown(Layer layer) { return shown.contains(layer); }

    public static void setShown(Layer layer, boolean value) {
        if (value) shown.add(layer);
        else shown.remove(layer);
    }

    /** True from asking until the server's first answer, or until the answer is overdue. */
    public static boolean pending() {
        return requestedNanos != 0 && System.nanoTime() - requestedNanos < STALE_AFTER_NANOS;
    }

    /** The held result for the picked bell or villager, or null. */
    public static VillageData.View view() { return hasTarget() ? ClientState.snapshot().village() : null; }

    /** True while the server is still mapping ground or planning routes. */
    public static boolean running() {
        VillageData.View view = view();
        return view != null && (view.status() == Status.SCANNING || view.status() == Status.ROUTING);
    }

    /** A click on a bell in the world: check the village around it and open the Village tab. */
    static void inspect(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.level == null) return;
        if (!ClientState.serverToolsAvailable()) {
            game.player.displayClientMessage(Component.literal(ClientState.serverToolsRestriction()), true);
            return;
        }
        if (pickBell(position)) game.setScreen(new ObservatoryScreen(Tab.VILLAGE));
    }

    /** True for a loaded bell block, the only block that starts a village check. */
    static boolean isBell(BlockPos position) {
        Minecraft game = Minecraft.getInstance();
        return game.level != null && !game.level.isOutsideBuildHeight(position)
                && game.level.hasChunk(position.getX() >> 4, position.getZ() >> 4)
                && game.level.getBlockState(position).getBlock() instanceof BellBlock;
    }

    /** Picks a loaded bell and asks for a whole-village check. Returns false if it cannot be picked now. */
    static boolean pickBell(BlockPos position) {
        if (!ClientState.serverToolsAvailable() || !isBell(position)) return false;
        bell = position.immutable();
        scope = Scope.VILLAGE;
        refresh();
        return true;
    }

    /** The villager selected in Observatory, or null when the selection is not an observed villager. */
    public static UUID selectedVillager() {
        MobView mob = ClientState.selectedView();
        return mob != null && "villager".equals(mob.category()) ? mob.id() : null;
    }

    /** Checks the villager selected in Observatory on its own. Returns false if none is selected. */
    public static boolean checkSelected() {
        UUID id = selectedVillager();
        if (id == null || !ClientState.serverToolsAvailable()) return false;
        villager = id;
        scope = Scope.VILLAGER;
        refresh();
        return true;
    }

    /** Checks the whole village around the picked bell again. Returns false if no bell is picked. */
    public static boolean checkVillage() {
        if (bell == null || !ClientState.serverToolsAvailable()) return false;
        scope = Scope.VILLAGE;
        refresh();
        return true;
    }

    /** Asks for the picked bell or villager to be checked again. */
    public static void refresh() {
        if (!hasTarget() || !ClientState.serverToolsAvailable()) return;
        if (!ClientState.enabled) ClientState.setEnabled(true);
        int id = nextRequestId();
        pending = scope == Scope.VILLAGE
                ? VillageData.Request.bell(bell.getX(), bell.getY(), bell.getZ(), id)
                : VillageData.Request.villager(villager, id);
        requestedNanos = System.nanoTime();
        ClientState.dropVillage();
        ClientState.request();
    }

    /** Forgets the bell, villager and overlay, and tells the server to drop the check. */
    public static void clear() {
        boolean server = ClientState.serverToolsAvailable();
        reset();
        if (server) {
            pending = VillageData.Request.clearing(nextRequestId());
            ClientState.request();
        }
    }

    /** Hands the request waiting to be sent to the next query, once. */
    static VillageData.Request takePending() {
        VillageData.Request request = pending;
        pending = null;
        return request;
    }

    /**
     * Keeps only the answer to the latest request. {@code authorized} is false for a refusal or a
     * waiting message, which ends the wait for an answer.
     */
    static Snapshot accept(Snapshot snapshot, boolean authorized) {
        if (!authorized) requestedNanos = 0;
        VillageData.View view = snapshot.village();
        if (view == null) return snapshot;
        if (!hasTarget() || view.requestId() != requestId) return snapshot.withVillage(null);
        requestedNanos = 0;
        return snapshot;
    }

    /** Forgets the target and any waiting request without telling the server; used on disconnect and denial. */
    static void reset() {
        bell = null;
        villager = null;
        scope = Scope.VILLAGE;
        pending = null;
        requestedNanos = 0;
        ClientState.dropVillage();
        VillageOverlay.reset();
    }

    private static int nextRequestId() {
        requestId = requestId == Integer.MAX_VALUE ? 1 : requestId + 1;
        return requestId;
    }
}
