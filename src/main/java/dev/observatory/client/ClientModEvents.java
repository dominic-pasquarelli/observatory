package dev.observatory.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.BlockTiles;
import dev.observatory.map.MapMaterials;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.network.QueryPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientModEvents {
    private static final boolean FUEL_AND_WATER_LOADED = ModList.get().isLoaded("cfwinfo");
    static final KeyMapping OPEN = shortcut("key.observatory_debug.open", GLFW.GLFW_KEY_O,
            FUEL_AND_WATER_LOADED || ModList.get().isLoaded("iris"));
    static final KeyMapping INSPECT = shortcut("key.observatory_debug.inspect", GLFW.GLFW_KEY_I, FUEL_AND_WATER_LOADED);
    static final KeyMapping NAVIGATION = shortcut("key.observatory_debug.navigation", GLFW.GLFW_KEY_UNKNOWN, false);
    static final KeyMapping NEXT_GATE = shortcut("key.observatory_debug.next_gate", GLFW.GLFW_KEY_UNKNOWN, false);
    static final KeyMapping PICK_COLOR = shortcut("key.observatory_debug.pick_color", GLFW.GLFW_KEY_UNKNOWN, false);
    static final KeyMapping TOGGLE_BUILD = shortcut("key.observatory_debug.toggle_build", GLFW.GLFW_KEY_UNKNOWN, false);
    static final KeyMapping TOGGLE_REPLACE = shortcut("key.observatory_debug.toggle_replace", GLFW.GLFW_KEY_UNKNOWN, false);

    private ClientModEvents() {}

    private static KeyMapping shortcut(String name, int key, boolean useAlt) {
        return new KeyMapping(name, KeyConflictContext.UNIVERSAL, useAlt ? KeyModifier.ALT : KeyModifier.NONE,
                InputConstants.Type.KEYSYM, key, "key.categories.observatory_debug");
    }

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
        event.register(INSPECT);
        event.register(NAVIGATION);
        event.register(NEXT_GATE);
        event.register(PICK_COLOR);
        event.register(TOGGLE_BUILD);
        event.register(TOGGLE_REPLACE);
    }

    @SubscribeEvent
    public static void mapTextures(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) MapMaterials::setClientResources);
        // Block colors come from the atlas the reload replaces; read them again from the new one.
        event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            BlockColorCatalog.invalidate();
            BlockTiles.invalidate();
        });
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientPreferences.load();
            ObservatoryNetwork.configureClientTransport(() -> Minecraft.getInstance().getConnection() != null
                            && Minecraft.getInstance().getConnection().hasChannel(QueryPayload.TYPE),
                    payload -> PacketDistributor.sendToServer(payload));
            ObservatoryNetwork.setSnapshotReceiver(ClientState::accept);
            ObservatoryNetwork.setNavigationReceiver(NavigationClient::accept);
        });
    }
}
