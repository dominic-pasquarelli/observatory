package dev.observatory.client;

import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.network.ObservatoryNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.world.level.GameType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Checks the real network transport, permission replies, and panel state on a remote connection. */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class MultiplayerSmoke {
    private static final String SESSION = System.getProperty("observatory.multiplayerSmoke", "");
    private static final String HORSE = "NetworkStable";
    private static final String ENDERMAN = "NetworkEnder";
    private static final Logger LOGGER = LoggerFactory.getLogger(MultiplayerSmoke.class);
    private static Stage stage = Stage.CONNECTING;
    private static dev.observatory.model.InspectionData.WorldOverlay rendered;
    private static long renderedTick;

    private MultiplayerSmoke() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (SESSION.isEmpty() || stage != Stage.CONNECTING) return;
        Minecraft game = Minecraft.getInstance();
        if (game.screen instanceof DisconnectedScreen) {
            throw new AssertionError("The Observatory smoke client was disconnected during login");
        }
        if (game.screen != null || game.player == null || game.gameMode == null || game.getConnection() == null) return;
        if (game.getSingleplayerServer() != null || game.getConnection().getConnection().isMemoryConnection()
                || game.gameMode.getPlayerMode() != GameType.SURVIVAL) {
            throw new AssertionError("Expected a remote TCP connection in Survival");
        }
        if (ObservatoryNetwork.canQuery() != SESSION.equals("companion")) {
            throw new AssertionError("Unexpected Observatory channel on the " + SESSION + " connection");
        }
        stage = Stage.LOCAL_ROSTER;
        LOGGER.info("Observatory smoke REMOTE_CONNECTED");
    }

    @SubscribeEvent
    public static void render(ScreenEvent.Render.Post event) {
        if (SESSION.isEmpty() || !(event.getScreen() instanceof ObservatoryScreen screen) || !ClientState.isFresh()) return;
        var snapshot = ClientState.snapshot();
        boolean clientRoster = ClientState.clientOnly() && "Client view".equals(ClientState.sessionLabel())
                && snapshot.world() == null && snapshot.enclosure() == null
                && snapshot.mobs().stream().anyMatch(mob -> mob.name().equals(HORSE) && mob.horse() == null);
        switch (stage) {
            case LOCAL_ROSTER -> {
                if (clientRoster && ClientSmoke.locate(screen, "World", "REMOTE_WORLD_TAB")) stage = Stage.LOCAL_WORLD;
            }
            case LOCAL_WORLD -> {
                if (clientRoster && ClientSmoke.hasInactiveWidget(screen, "Scan area")) {
                    verifyWorldRestriction(screen);
                    stage = SESSION.equals("companion") ? Stage.AUTHORIZED : Stage.COMPLETE;
                    LOGGER.info("Observatory smoke REMOTE_WORLD_LOCKED");
                }
            }
            case AUTHORIZED -> {
                boolean serverRoster = ClientState.serverToolsAvailable() && "Server data".equals(ClientState.sessionLabel())
                        && snapshot.mobs().stream().anyMatch(mob -> mob.name().equals(HORSE) && mob.horse() != null);
                if (serverRoster && ClientSmoke.locate(screen, "Scan area", "REMOTE_SCAN_BUTTON")) stage = Stage.SCAN;
            }
            case SCAN -> {
                var overlay = snapshot.world();
                if (overlay != null && overlay.layer() == WorldLayer.HOSTILE_SPAWN
                        && overlay.complete() && !overlay.tiles().isEmpty()) {
                    rendered = overlay;
                    renderedTick = snapshot.gameTick();
                    stage = Stage.RETAIN;
                    LOGGER.info("Observatory smoke REMOTE_SCAN_RENDERED");
                }
            }
            case RETAIN -> {
                // Protocol 9 references a finished overlay instead of resending it. Two refresh
                // intervals later the client must still hold the identical result.
                if (snapshot.gameTick() < renderedTick + 40) break;
                if (!rendered.equals(snapshot.world())) {
                    throw new AssertionError("The finished World layer was not retained across later snapshots");
                }
                stage = Stage.TELEPORT;
                LOGGER.info("Observatory smoke REMOTE_SCAN_RETAINED");
            }
            case TELEPORT -> {
                // The script summons a still enderman now; select it and ask for its teleport odds.
                var enderman = snapshot.mobs().stream().filter(mob -> mob.name().equals(ENDERMAN)).findFirst();
                if (enderman.isEmpty()) break;
                if (!enderman.get().id().equals(ClientState.selected())) {
                    ClientState.select(enderman.get().id());
                    break;
                }
                var selected = ClientState.selectedView();
                if (selected == null || selected.enderman() == null) break;
                if (!TeleportClient.forSelected()) {
                    if (!TeleportClient.checkSelected()) throw new AssertionError("The teleport check could not be asked for");
                    break;
                }
                var view = TeleportClient.view();
                if (view == null || view.status() != dev.observatory.model.TeleportData.Status.READY || view.random() == null) break;
                stage = Stage.COMPLETE;
                LOGGER.info("Observatory smoke REMOTE_TELEPORT_READY lands {} of random tries, chase {}", view.random().landed(),
                        view.chase() == null ? "none" : view.chase().landed());
            }
            default -> { }
        }
    }

    private static void verifyWorldRestriction(ObservatoryScreen screen) {
        var widget = screen.children().stream()
                .filter(child -> child instanceof AbstractWidget button && button.getMessage().getString().equals("Scan area"))
                .map(AbstractWidget.class::cast).findFirst().orElseThrow();
        var text = new StringBuilder();
        var tooltip = widget.getTooltip();
        if (tooltip != null) {
            for (var line : tooltip.toCharSequence(Minecraft.getInstance())) {
                if (!text.isEmpty()) text.append(' ');
                line.accept((index, style, codePoint) -> {
                    text.appendCodePoint(codePoint);
                    return true;
                });
            }
        }
        String expected = SESSION.equals("companion")
                ? "Ask a server operator for Observatory access."
                : "Install a compatible Observatory version on the server.";
        if (!expected.contentEquals(text)) throw new AssertionError("Unexpected disabled scan tooltip: " + text);
    }

    private enum Stage { CONNECTING, LOCAL_ROSTER, LOCAL_WORLD, AUTHORIZED, SCAN, RETAIN, TELEPORT, COMPLETE }
}
