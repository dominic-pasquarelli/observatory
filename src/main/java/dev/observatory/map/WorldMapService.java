package dev.observatory.map;

import com.mojang.brigadier.context.CommandContext;
import dev.observatory.ObservatoryConfig;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns each logical server's map session and the server-side command. */
public final class WorldMapService {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldMapService.class);
    private static final ConcurrentHashMap<MinecraftServer, Session> SESSIONS = new ConcurrentHashMap<>();

    private WorldMapService() {}

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory_map")
                .requires(WorldMapService::canManage)
                .executes(WorldMapService::startFromCommand)
                .then(Commands.literal("start").executes(WorldMapService::startFromCommand))
                .then(Commands.literal("link").executes(WorldMapService::linkFromCommand))
                .then(Commands.literal("stop").executes(WorldMapService::stopFromCommand)));
    }

    public static void onStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        if (!server.isDedicatedServer() || !ObservatoryConfig.autoStartDedicatedMap.get()) return;
        try {
            Session session = start(server);
            LOGGER.info("Observatory World Map is listening on loopback port {}. Use observatory_map link to get the link.",
                    session.http().port());
        } catch (IOException | RuntimeException | LinkageError failure) {
            LOGGER.warn("Observatory could not start the browser map", failure);
        }
    }

    public static void onStopping(ServerStoppingEvent event) { stop(event.getServer()); }

    public static void tick(MinecraftServer server) {
        Session session = SESSIONS.get(server);
        if (session != null) {
            session.snapshots().tick(server);
            session.diagnostics().tick(server);
        }
    }

    private static boolean canManage(CommandSourceStack source) {
        var player = source.getPlayer();
        return source.hasPermission(4) || (player != null && !source.getServer().isDedicatedServer()
                && source.getServer().isSingleplayerOwner(player.getGameProfile()));
    }

    private static int startFromCommand(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        try {
            showLink(source, start(source.getServer()));
            return 1;
        } catch (IOException | RuntimeException | LinkageError failure) {
            LOGGER.warn("Observatory could not start the browser map", failure);
            source.sendFailure(Component.literal("Could not start the Observatory browser map. Check the server log."));
            return 0;
        }
    }

    private static Session start(MinecraftServer server) throws IOException {
        Session session = SESSIONS.get(server);
        if (session != null) return session;
        var atlas = new MapAtlas(server.getWorldPath(LevelResource.ROOT));
        try {
            var snapshots = new MapSnapshots(atlas);
            var diagnostics = new MapDiagnostics();
            var http = MapHttp.start(ObservatoryConfig.mapPort.get(), snapshots::json, snapshots::materialsJson,
                    atlas::snapshot, diagnostics::json, new AirshipHttpApi(server), System.getenv("OBSERVATORY_TELEMETRY_TOKEN"));
            session = new Session(snapshots, atlas, diagnostics, http);
        } catch (IOException | RuntimeException | Error failure) {
            atlas.close();
            throw failure;
        }
        SESSIONS.put(server, session);
        return session;
    }

    private static int linkFromCommand(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        Session session = SESSIONS.get(source.getServer());
        if (session == null) {
            source.sendFailure(Component.literal("Start the browser map with /observatory_map start."));
            return 0;
        }
        showLink(source, session);
        return 1;
    }

    private static void showLink(CommandSourceStack source, Session session) {
        String url = session.http().url();
        Component link = Component.literal(url).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withUnderlined(true).withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Open browser map"))));
        source.sendSuccess(() -> Component.literal("Observatory World Map ").append(link), false);
        if (source.getServer().isDedicatedServer()) {
            source.sendSuccess(() -> Component.literal("For access from another computer, forward server loopback port "
                    + session.http().port() + " to the same local port."), false);
        }
    }

    private static int stopFromCommand(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        if (!stop(source.getServer())) {
            source.sendFailure(Component.literal("The Observatory browser map is already stopped."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Observatory browser map stopped."), false);
        return 1;
    }

    private static boolean stop(MinecraftServer server) {
        Session session = SESSIONS.remove(server);
        if (session == null) return false;
        try {
            session.http().close();
        } finally {
            session.atlas().close();
        }
        return true;
    }

    private record Session(MapSnapshots snapshots, MapAtlas atlas, MapDiagnostics diagnostics, MapHttp http) {}
}
