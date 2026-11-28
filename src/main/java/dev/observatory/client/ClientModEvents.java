package dev.observatory.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.observatory.network.ObservatoryNetwork;
import dev.observatory.network.QueryPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientModEvents {
    static final KeyMapping OPEN = new KeyMapping("key.observatory_debug.open", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_O, "key.categories.observatory_debug");
    static final KeyMapping INSPECT = new KeyMapping("key.observatory_debug.inspect", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_I, "key.categories.observatory_debug");

    private ClientModEvents() {}

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
        event.register(INSPECT);
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientPreferences.load();
            ObservatoryNetwork.configureClientTransport(() -> Minecraft.getInstance().getConnection() != null
                            && Minecraft.getInstance().getConnection().hasChannel(QueryPayload.TYPE),
                    payload -> PacketDistributor.sendToServer(payload));
            ObservatoryNetwork.setSnapshotReceiver(ClientState::accept);
        });
    }
}
