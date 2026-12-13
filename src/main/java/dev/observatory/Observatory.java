package dev.observatory;

import dev.observatory.control.ShipControlService;
import dev.observatory.control.survey.SurveyService;
import dev.observatory.integration.ComputerCraftWinch;
import dev.observatory.map.WorldMapService;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.server.SubscriptionService;
import dev.observatory.telemetry.AirshipTelemetryService;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod(Observatory.MOD_ID)
public final class Observatory {
    public static final String MOD_ID = "observatory_debug";
    public Observatory(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, ObservatoryConfig.SPEC);
        modBus.addListener(ObservatoryNetwork::register);
        modBus.addListener(ComputerCraftWinch::onSetup);
        NeoForge.EVENT_BUS.addListener(Observatory::onTick);
        NeoForge.EVENT_BUS.addListener(Observatory::onLogout);
        NeoForge.EVENT_BUS.addListener(Observatory::onDimensionChange);
        NeoForge.EVENT_BUS.addListener(Observatory::onStop);
        NeoForge.EVENT_BUS.addListener(WorldMapService::register);
        NeoForge.EVENT_BUS.addListener(ShipControlService::onStarting);
        NeoForge.EVENT_BUS.addListener(SurveyService::onStarting);
        NeoForge.EVENT_BUS.addListener(WorldMapService::onStarted);
        NeoForge.EVENT_BUS.addListener(WorldMapService::onStopping);
    }
    private static void onTick(ServerTickEvent.Post event) {
        SubscriptionService.tick(event.getServer());
        AirshipTelemetryService.tick(event.getServer());
        WorldMapService.tick(event.getServer());
        SurveyService.tick(event.getServer());
    }
    private static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) { SubscriptionService.remove(event.getEntity().getUUID()); }
    private static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) SubscriptionService.removeScanJobs(player.getUUID());
    }
    private static void onStop(ServerStoppedEvent event) {
        AirshipTelemetryService.stop(event.getServer());
        SurveyService.stop(event.getServer());
        ShipControlService.stop(event.getServer());
        SubscriptionService.clear();
    }
}
