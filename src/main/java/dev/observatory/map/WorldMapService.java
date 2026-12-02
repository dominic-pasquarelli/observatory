package dev.observatory.map;

import com.mojang.brigadier.context.CommandContext;
import dev.observatory.ObservatoryConfig;
import java.io.IOException;
import java.net.BindException;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;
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
                .executes(context -> openFromCommand(context, false))
                .then(Commands.literal("start").executes(context -> openFromCommand(context, false)))
                .then(Commands.literal("link").executes(WorldMapService::linkFromCommand))
                .then(Commands.literal("manage").executes(context -> openFromCommand(context, true)))
                .then(Commands.literal("stop").executes(WorldMapService::stopFromCommand)));
    }

    public static void onStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        try {
            var access = access(server);
            var stored = access.load();
            boolean enabled = stored == null ? server.isDedicatedServer() && ObservatoryConfig.autoStartDedicatedMap.get()
                    : stored.enabled();
            if (!enabled) return;
            Session session = start(server, access, stored);
            LOGGER.info("Observatory World Map is listening on loopback port {}. Use observatory_map link to get the link.",
                    session.http().port());
        } catch (IOException | RuntimeException | LinkageError failure) {
            LOGGER.warn("Observatory could not start the browser map", failure);
        }
    }

    public static void onStopping(ServerStoppingEvent event) { close(event.getServer()); }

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

    private static int openFromCommand(CommandContext<CommandSourceStack> context, boolean manage) {
        CommandSourceStack source = context.getSource();
        try {
            var server = source.getServer();
            Session session = SESSIONS.get(server);
            if (session == null) {
                var access = access(server);
                session = start(server, access, access.load());
            }
            showLink(source, session, manage);
            return 1;
        } catch (IOException | RuntimeException | LinkageError failure) {
            LOGGER.warn("Observatory could not start the browser map", failure);
            source.sendFailure(Component.literal("Could not start the Observatory browser map. Check the server log."));
            return 0;
        }
    }

    private static MapAccess access(MinecraftServer server) {
        return new MapAccess(server.getWorldPath(LevelResource.ROOT), FMLPaths.GAMEDIR.get().resolve(".observatory/map-access"));
    }

    private static Session start(MinecraftServer server, MapAccess access, MapAccess.State stored) throws IOException {
        boolean resume = stored != null && stored.enabled();
        int port = ObservatoryConfig.mapPort.get();
        if (port == 0 && stored != null) port = stored.port();
        String key = resume ? stored.key() : MapHttp.newKey();
        String manageKey = resume && stored.manageKey() != null ? stored.manageKey() : MapHttp.newKey();
        var world = server.getWorldPath(LevelResource.ROOT);
        var atlas = new MapAtlas(world);
        var detailStore = new MapDetailStore(world, ObservatoryConfig.detailCacheChunks.get(),
                ObservatoryConfig.detailCacheMiB.get() * 1024L * 1024L);
        MapHttp http = null;
        MapSnapshots snapshots = null;
        try {
            snapshots = new MapSnapshots(atlas, detailStore);
            var diagnostics = new MapDiagnostics();
            var telemetry = new AirshipHttpApi(server);
            http = MapHttp.builder(snapshots::frame)
                    .parts(snapshots::part)
                    .materials(snapshots::materials)
                    .atlas(atlas::snapshot)
                    .archive(new MapHttp.SavedAtlas(atlas::index, scope -> atlas.region(scope.dimension(), scope.x(), scope.z())))
                    .detail(new MapHttp.SavedDetail(snapshots::savedDetail, snapshots::materials, snapshots::savedDetailIndex))
                    .diagnostics(diagnostics::payload)
                    .telemetry(telemetry, System.getenv("OBSERVATORY_TELEMETRY_TOKEN"))
                    .key(key)
                    .editing(new MapHttp.AirshipEditing(manageKey, telemetry::rename))
                    .start(port);
            if (!resume || http.port() != stored.port() || stored.manageKey() == null) {
                access.enable(http.port(), key, manageKey);
            }
            var session = new Session(snapshots, atlas, detailStore, diagnostics, http);
            SESSIONS.put(server, session);
            return session;
        } catch (IOException | RuntimeException | Error failure) {
            if (http != null) http.close();
            if (snapshots != null) snapshots.close();
            detailStore.close();
            atlas.close();
            if (failure instanceof BindException) {
                throw new IOException("Observatory could not bind to loopback port " + port + ".", failure);
            }
            throw failure;
        }
    }

    private static int linkFromCommand(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        Session session = SESSIONS.get(source.getServer());
        if (session == null) {
            source.sendFailure(Component.literal("Start the browser map with /observatory_map start."));
            return 0;
        }
        showLink(source, session, false);
        return 1;
    }

    private static void showLink(CommandSourceStack source, Session session, boolean manage) {
        String url = manage ? session.http().managementUrl() : session.http().url();
        Component link = Component.literal(url).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withUnderlined(true).withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Open browser map"))));
        source.sendSuccess(() -> Component.literal("Observatory World Map ").append(link), false);
        if (manage) {
            source.sendSuccess(() -> Component.literal("This private management link grants permission to rename airships."), false);
        } else {
            source.sendSuccess(() -> Component.literal("To rename airships, use /observatory_map manage."), false);
        }
        if (source.getServer().isDedicatedServer()) {
            source.sendSuccess(() -> Component.literal("For access from another computer, forward server loopback port "
                    + session.http().port() + " to the same local port."), false);
        }
    }

    private static int stopFromCommand(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        var server = source.getServer();
        try {
            var access = access(server);
            var session = SESSIONS.get(server);
            if (session == null) {
                var stored = access.load();
                if (stored != null ? !stored.enabled()
                        : !server.isDedicatedServer() || !ObservatoryConfig.autoStartDedicatedMap.get()) {
                    source.sendFailure(Component.literal("The Observatory browser map is already stopped."));
                    return 0;
                }
                access.disable(stored == null ? 0 : stored.port());
            } else {
                access.disable(session.http().port());
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Observatory could not disable the browser map", failure);
            source.sendFailure(Component.literal("Could not save the map stop setting. Check the server log."));
            return 0;
        }
        close(server);
        source.sendSuccess(() -> Component.literal("Observatory browser map stopped. Start it again for a new link."), false);
        return 1;
    }

    private static void close(MinecraftServer server) {
        Session session = SESSIONS.remove(server);
        if (session == null) return;
        try {
            session.http().close();
        } finally {
            try {
                session.snapshots().close();
            } finally {
                try {
                    session.detailStore().close();
                } finally {
                    session.atlas().close();
                }
            }
        }
    }

    private record Session(MapSnapshots snapshots, MapAtlas atlas, MapDetailStore detailStore,
            MapDiagnostics diagnostics, MapHttp http) {}
}
