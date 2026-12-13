package dev.observatory.map;

import com.mojang.brigadier.context.CommandContext;
import dev.observatory.Observatory;
import dev.observatory.ObservatoryConfig;
import dev.observatory.api.ObservatoryNavigation;
import dev.observatory.control.ShipControlService;
import dev.observatory.control.survey.SurveyManager;
import dev.observatory.control.survey.SurveyService;
import dev.observatory.seedmap.SeedMapService;
import java.io.IOException;
import java.net.BindException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;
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
    private static final ConcurrentHashMap<MinecraftServer, SavedNavigation> NAVIGATION = new ConcurrentHashMap<>();

    private WorldMapService() {}

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory_map")
                .requires(WorldMapService::canManage)
                .executes(context -> openFromCommand(context, false))
                .then(Commands.literal("start").executes(context -> openFromCommand(context, false)))
                .then(Commands.literal("link").executes(WorldMapService::linkFromCommand))
                .then(Commands.literal("manage").executes(context -> openFromCommand(context, true)))
                .then(Commands.literal("reload").executes(context -> updateBrowser(context, false)))
                .then(Commands.literal("rollback").executes(context -> updateBrowser(context, true)))
                .then(Commands.literal("stop").executes(WorldMapService::stopFromCommand)));
    }

    public static void onStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        try {
            NAVIGATION.put(server, new SavedNavigation(server.getWorldPath(LevelResource.ROOT), server));
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Observatory could not open the save's navigation data", failure);
        }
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

    public static void onStopping(ServerStoppingEvent event) {
        MinecraftServer server = event.getServer();
        try {
            close(server);
        } finally {
            var navigation = NAVIGATION.remove(server);
            if (navigation != null) navigation.close();
        }
    }

    public static Optional<ObservatoryNavigation> navigation(MinecraftServer server) {
        return Optional.ofNullable(NAVIGATION.get(server));
    }

    public static void tick(MinecraftServer server) {
        Session session = SESSIONS.get(server);
        if (session != null) {
            session.snapshots().tick(server);
            session.diagnostics().tick(server);
            if (session.seed() != null) session.seed().tick(server);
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
        SeedMapService seed = null;
        try {
            snapshots = new MapSnapshots(atlas, detailStore);
            var diagnostics = new MapDiagnostics();
            var savedNavigation = NAVIGATION.get(server);
            var relay = ShipControlService.relay(server).orElse(null);
            var telemetry = new AirshipHttpApi(server, savedNavigation != null, relay != null);
            var navigation = savedNavigation == null ? null
                    : new NavigationHttp(savedNavigation, System.getenv("OBSERVATORY_MARKER_PUBLISHERS"));
            var controls = relay == null ? null : new ControlHttp(relay, SurveyService.surveys(server).orElse(null),
                    System.getenv("OBSERVATORY_CONTROLLERS"));
            String hostVersion = ModList.get().getModContainerById(Observatory.MOD_ID)
                    .map(mod -> mod.getModInfo().getVersion().toString()).orElse("development");
            var browserAssets = new WebMapAssets(FMLPaths.CONFIGDIR.get().resolve("observatory-map"), hostVersion);
            var seedAccess = ObservatoryConfig.seedExplorer.get();
            if (seedAccess != ObservatoryConfig.SeedExplorerAccess.OFF) {
                seed = new SeedMapService(ObservatoryConfig.seedExplorerThreads.get());
            }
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
                    .navigation(navigation)
                    .controls(controls)
                    .browserAssets(browserAssets)
                    .seed(seed, seedAccess == ObservatoryConfig.SeedExplorerAccess.VIEWERS)
                    .start(port);
            if (!resume || http.port() != stored.port() || stored.manageKey() == null) {
                access.enable(http.port(), key, manageKey);
            }
            var session = new Session(snapshots, atlas, detailStore, diagnostics, seed, http);
            SESSIONS.put(server, session);
            SurveyService.link(server, surveyLink(server, detailStore));
            return session;
        } catch (IOException | RuntimeException | Error failure) {
            if (http != null) http.close();
            if (seed != null) seed.close();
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
        boolean player = source.getPlayer() != null;
        for (MapLinkMessage.Line line : MapLinkMessage.lines(session.http().url(), session.http().managementUrl(),
                MapLinkMessage.editing(player, manage), player, source.getServer().isDedicatedServer(), session.http().port())) {
            Component component = line.component();
            source.sendSuccess(() -> component, false);
        }
    }

    private static int updateBrowser(CommandContext<CommandSourceStack> context, boolean rollback) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        Session session = SESSIONS.get(server);
        if (session == null) {
            source.sendFailure(Component.literal("Start the browser map with /observatory_map start."));
            return 0;
        }
        try {
            session.http().updateBrowser(rollback).whenComplete((status, error) -> server.execute(() -> {
                if (SESSIONS.get(server) != session) return;
                if (error == null) {
                    source.sendSuccess(() -> Component.literal("Observatory browser " + status.version()
                            + " is active. Refresh the map tab to load it."), false);
                } else if (error.getCause() instanceof WebMapAssets.UpdateFailure rejected) {
                    source.sendFailure(Component.literal(rejected.getMessage()));
                } else {
                    LOGGER.warn("Observatory could not install its browser bundle", error);
                    source.sendFailure(Component.literal("The browser bundle could not be installed. Check the server log."));
                }
            }));
            return 1;
        } catch (RejectedExecutionException busy) {
            source.sendFailure(Component.literal("The browser map is busy. Try again shortly."));
            return 0;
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
        SurveyService.link(server, null);
        try {
            session.http().close();
        } finally {
            if (session.seed() != null) session.seed().close();
            // Relayed control state lives only as long as the listener that served it.
            ShipControlService.clear(server);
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

    /** Lets area surveys see which chunks have saved detail, and how far around a player it is captured. */
    private static SurveyService.MapLink surveyLink(MinecraftServer server, MapDetailStore detailStore) {
        var coverage = new SurveyManager.ChunkCoverage() {
            @Override public boolean mapped(String dimension, int chunkX, int chunkZ) {
                return detailStore.ready() && detailStore.hasObservation(dimension, chunkX, chunkZ);
            }

            @Override public int capacity() { return ObservatoryConfig.detailCacheChunks.get(); }
        };
        return new SurveyService.MapLink() {
            @Override public SurveyManager.ChunkCoverage coverage() { return detailStore.ready() ? coverage : null; }

            @Override public int captureChunks(ServerPlayer player) { return MapSnapshots.detailDistance(player, server); }
        };
    }

    private record Session(MapSnapshots snapshots, MapAtlas atlas, MapDetailStore detailStore,
            MapDiagnostics diagnostics, SeedMapService seed, MapHttp http) {}
}
